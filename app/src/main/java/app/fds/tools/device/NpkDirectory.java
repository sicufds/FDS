package app.fds.tools.device;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Read-only subset of NXPK: 24 byte header, little-endian 28 byte records,
 * optional 16 byte NXFN header and NUL-terminated UTF-8 paths in record order.
 * IDs are opaque. No data search, ID lookup, protection handling or raw byte API.
 */
final class NpkDirectory {
    private static final int HEADER = 24, RECORD = 28, MAX_TEXT = 512 * 1024;
    private static final int MAX_ROWS = 524288, MAX_DIRECTORY = 22 << 20;
    private NpkDirectory() {}

    static String read(File apk, String archive, String query, String entry, int offset, int limit)
            throws IOException {
        return read(apk, archive, query, entry, offset, limit, false);
    }

    static String read(File apk, String archive, String query, String entry, int offset, int limit,
                       boolean configsOnly) throws IOException {
        if ((configsOnly && !entry.isEmpty()) || offset < 0 || offset > MAX_ROWS || limit < 1 || limit > 60 || query.length() > 256 ||
                !entry.isEmpty() && (!query.isEmpty() || !ApkResourceReader.isInnerConfig(entry)))
            throw new IllegalArgumentException("Invalid NPK request");
        try (ApkAssetSlice a = ApkAssetSlice.open(apk, archive)) {
            return inspect(a, query.replace('\\', '/').toLowerCase(Locale.ROOT), entry, offset, limit, configsOnly);
        } catch (ApkAssetSlice.LimitException e) {
            return stop("budget_exceeded", "");
        }
    }

    private static long u32(byte[] b, int i) {
        return (b[i] & 255L) | ((b[i+1] & 255L) << 8) | ((b[i+2] & 255L) << 16) | ((b[i+3] & 255L) << 24);
    }

    // Only constants and numbers are inserted. An unreadable directory never mimics a query with zero matches.
    private static String stop(String status, String info) {
        return "{\"status\":\"" + status + "\"" + info + ",\"next_offset\":null}";
    }

    private static String inspect(ApkAssetSlice a, String query, String entry, int offset, int limit, boolean configsOnly)
            throws IOException {
        String outer = ",\"outer\":\"" + (a.stored() ? "stored" : "deflated") + "\",\"archive_size\":" + a.size();
        if (a.size() < HEADER) return stop("truncated", outer);
        byte[] h = a.read(0, HEADER);
        if (h[0] != 'N' || h[1] != 'X' || h[2] != 'P' || h[3] != 'K') return stop("unsupported_format", outer);
        long total = u32(h, 4), start = u32(h, 20);
        long tableBytes = total * RECORD, tail = a.size() - start - tableBytes;
        String info = outer + ",\"format\":\"NXPK\",\"count\":" + total;
        if (start < HEADER || tail < 0) return stop("unsupported_directory", info);
        if (total > MAX_ROWS || tableBytes + tail > MAX_DIRECTORY) return stop("directory_limit", info);
        if (total == 0) return stop(tail == 0 ? "empty_directory" : "unsupported_directory", info);
        int n = (int)total;
        // The fixed-size rows have independent bounds. A bad row never shifts another name.
        byte[] rows = new byte[(int)tableBytes];
        try {
            for (int i = 0; i < rows.length; i += 262144) {
                a.readFully(start+i, rows, i, Math.min(262144, rows.length-i));
            }
        } catch (ApkAssetSlice.LimitException e) {
            return stop("budget_exceeded", info);
        }
        int[] stats = new int[4];
        int badRows = 0, firstBadRow = -1;
        for (int i = 0; i < rows.length; i += RECORD) {
            if (!validRow(rows, i, start)) {
                if (badRows++ == 0) firstBadRow = i / RECORD;
            }
            stats[(int)Math.min(u32(rows,i+24),3L)]++;
        }
        info += ",\"stored\":" + stats[0] + ",\"zlib\":" + stats[1] + ",\"lz4\":" + stats[2] +
                ",\"other\":" + stats[3] + ",\"tail_size\":" + tail + ",\"invalid_records\":" + badRows;
        if (badRows > 0) info += ",\"first_bad_record\":" + firstBadRow;
        if (tail == 0) return stop("index_only", info);
        if (tail < 16) return nameError("short_name_header", info);
        byte[] tag = a.read(start + tableBytes, 16);
        if (tag[0] != 'N' || tag[1] != 'X' || tag[2] != 'F' || tag[3] != 'N')
            return nameError("missing_nxfn", info);
        if (u32(tag,4) != 0) return nameError("unsupported_name_flags", info);
        long declared = u32(tag,8);
        if (declared != u32(tag,12)) return nameError("name_lengths_differ", info);
        if (declared == 0) return nameError("empty_name_block", info);

        // Only a supported plaintext NXFN block is eligible. Never search arbitrary payload bytes.
        long begin = start + tableBytes + 16;
        Names names = new Names(a, begin, Math.min(begin + declared, a.size()));
        Page page = new Page(query, offset, limit, configsOnly);
        int selected = -1;
        boolean duplicate = false;
        try {
            for (int row = 0; row < n; row++) {
                String path = names.next(row);
                if (path == null) {
                    if (names.missing > 0) break;
                    continue;
                }
                if (entry.isEmpty()) {
                    page.add(path, row * RECORD, rows, start);
                } else if (entry.equals(path)) {
                    // Both a/b and a\b may exist. Never pick an arbitrary source row.
                    if (selected >= 0) duplicate = true;
                    selected = row * RECORD;
                }
            }
        } catch (ApkAssetSlice.LimitException e) {
            return stop("budget_exceeded", info + ",\"reason\":\"name_scan\"");
        }
        String fault = names.alignmentFault(begin + declared);
        boolean mapped = fault == null;
        info += names.summary(n, mapped);
        if (!mapped) info += ",\"reason\":\"" + fault + "\"";
        if (names.valid == 0) return nameError(mapped ? "no_safe_names" : null, info);
        if (entry.isEmpty())
            return page.finish(info, rows, start, mapped, !mapped || badRows > 0 || names.valid < n);
        if (!mapped) return stop("unverified_mapping", info);
        if (duplicate) return stop("ambiguous_path", info);
        if (selected < 0) return stop("not_found", info);
        if (!validRow(rows, selected, start)) return stop("invalid_record", info);
        long stored = u32(rows,selected+8), size = u32(rows,selected+12), codec = u32(rows,selected+24);
        if (codec > 2) return stop("unsupported_flags", info);
        if (stored > MAX_TEXT + 8192 || size > MAX_TEXT) return stop("config_limit", info);
        long from = u32(rows,selected+4);
        // A text label must not alias bytes from another entry, even under a different codec.
        for (int i = 0; stored != 0 && i < rows.length; i += RECORD) {
            if (i == selected) continue;
            long other = u32(rows,i+4), len = u32(rows,i+8);
            if (len != 0 && other < from + stored && from < other + len)
                return stop("ambiguous_data", info);
        }
        byte[] raw = a.read(from, (int)stored);
        try {
            byte[] data = PlainConfigBlock.decode((int)codec, raw, (int)size);
            return ApkResourceReader.configPage(data, offset);
        } catch (IOException e) {
            return stop("not_plain_config", info);
        }
    }

    private static String nameError(String reason, String info) {
        return stop("unrecognized_names", info + (reason == null ? "" : ",\"reason\":\"" + reason + "\""));
    }

    private static boolean validRow(byte[] rows, int i, long start) {
        long pos = u32(rows,i+4), stored = u32(rows,i+8), size = u32(rows,i+12), codec = u32(rows,i+24);
        return (pos >= HEADER || (stored == 0 && size == 0)) && pos <= start && stored <= start-pos &&
                (stored != 0 || size == 0) && (codec != 0 || stored == size);
    }

    /** Consume exactly one name slot at a time, including malformed and empty slots.
     * A too-long name is drained to the next NUL without growing the buffer. */
    private static final class Names {
        private final ApkAssetSlice source;
        private final byte[] block = new byte[65536], path = new byte[1536];
        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        private final long end;
        private int i, buffered;
        private long at;
        int valid, empty, overlong, invalidUtf8, unsafe, missing, firstBad = -1;
        int backslash, control, normalized;
        Names(ApkAssetSlice a, long at, long end) {
            this.source = a; this.at = at; this.end = end;
        }
        private int nextByte() throws IOException {
            if (i == buffered) {
                if (at == end) return -1;
                buffered = (int)Math.min(block.length, end-at);
                source.readFully(at, block, 0, buffered);
                at += buffered;
                i = 0;
            }
            return block[i++] & 255;
        }
        String next(int row) throws IOException {
            int length = 0, b;
            while ((b = nextByte()) > 0) {
                if (length < path.length) path[length] = (byte)b;
                length++;
            }
            if (b < 0) {
                missing = 1;
            } else if (length == 0) {
                empty++;
            } else if (length > path.length) {
                overlong++;
            } else {
                try {
                    // Only normalize separators in the inner NXFN name. No file-system
                    // resolution or dot-segment cleanup. Validate the entire result first.
                    String raw = decoder.decode(ByteBuffer.wrap(path,0,length)).toString();
                    boolean windows = raw.indexOf('\\') >= 0;
                    String value = windows ? raw.replace('\\', '/') : raw;
                    if (value.length() > 512) overlong++;
                    else if (!ApkResourceReader.safeName(value)) {
                        unsafe++;
                        if (windows) backslash++;
                        for (int k = 0; k < value.length(); k++) {
                            if (Character.isISOControl(value.charAt(k))) { control++; break; }
                        }
                    } else {
                        if (windows) normalized++;
                        valid++;
                        return value;
                    }
                } catch (CharacterCodingException e) {
                    invalidUtf8++;
                }
            }
            if (firstBad < 0) firstBad = row;
            return null;
        }
        String alignmentFault(long declaredEnd) throws IOException {
            if (declaredEnd > source.size()) return "truncated_name_block";
            if (missing > 0) return "too_few_terminators";
            // Bytes inside the declared name block must have exactly the declared slot count.
            if (end-at + buffered-i != 0) return "extra_name_bytes";
            long padding = source.size()-end;
            if (padding > 15) return "unexpected_trailer";
            if (padding > 0) {
                for (byte b : source.read(end, (int)padding)) if (b != 0) return "nonzero_padding";
            }
            return null;
        }
        String summary(int count, boolean mapped) {
            int skipped = count - valid;
            String value = ",\"valid_names\":" + valid + ",\"skipped_names\":" + skipped +
                    ",\"normalized_names\":" + normalized + ",\"mapping_verified\":" + mapped;
            if (skipped == 0) return value;
            return value + ",\"first_bad_name\":" + firstBad + ",\"skipped_by_reason\":{\"empty\":" + empty +
                    ",\"overlong\":" + overlong + ",\"invalid_utf8\":" + invalidUtf8 +
                    ",\"unsafe\":" + unsafe + ",\"missing\":" + (skipped-empty-overlong-invalidUtf8-unsafe) +
                    "},\"with_backslash\":" + backslash + ",\"with_control\":" + control;
        }
    }

    private static final class Page {
        final String[] terms;
        final int offset, limit;
        final boolean configsOnly;
        final String[] paths;
        final int[] indices;
        int matched, kept, candidates;
        Page(String query, int offset, int limit, boolean configsOnly) {
            this.configsOnly = configsOnly;
            terms = query.isEmpty() ? new String[0] : query.split("\\|", -1);
            if (terms.length > 12) throw new IllegalArgumentException("Too many filters");
            for (String term : terms) if (term.isEmpty()) throw new IllegalArgumentException("Empty filter");
            this.offset = offset;
            this.limit = limit;
            paths = new String[limit];
            indices = new int[limit];
        }
        boolean matches(String path) {
            if (terms.length == 0) return true;
            String name = path.toLowerCase(Locale.ROOT);
            for (String term : terms) if (name.contains(term)) return true;
            return false;
        }
        static boolean candidate(String path, byte[] rows, int i, long start) {
            return u32(rows,i+24) <= 2 && u32(rows,i+12) <= MAX_TEXT &&
                    u32(rows,i+8) <= MAX_TEXT+8192 && validRow(rows,i,start) && ApkResourceReader.isInnerConfig(path);
        }
        void add(String path, int i, byte[] rows, long start) {
            boolean config = candidate(path, rows, i, start);
            if (config) candidates++;
            if ((configsOnly && !config) || !matches(path)) return;
            if (matched++ < offset || kept == limit) return;
            paths[kept] = path;
            indices[kept++] = i;
        }
        String finish(String info, byte[] rows, long start, boolean mapped, boolean partial) {
            if (!mapped && configsOnly) return stop("unverified_mapping", info);
            if (matched < offset) throw new IllegalArgumentException("Invalid NPK offset");
            StringBuilder out = new StringBuilder("{\"status\":\"");
            out.append(partial ? "partial" : "ok").append('"').append(info);
            out.append(",\"config_candidates\":").append(mapped ? candidates : 0);
            out.append(",\"matched_names\":").append(matched).append(",\"entries\":[");
            int returned = 0;
            for (; returned < kept; returned++) {
                int mark = out.length();
                if (returned > 0) out.append(',');
                String path = paths[returned];
                int i = indices[returned];
                out.append("{\"path\":\"");
                for (int j = 0; j < path.length(); j++) ApkResourceReader.escape(out, path.charAt(j));
                out.append('"');
                boolean linked = mapped && validRow(rows,i,start);
                boolean candidate = mapped && candidate(path, rows, i, start);
                if (linked) out.append(",\"size\":").append(u32(rows,i+12));
                out.append(",\"config_candidate\":").append(candidate).append('}');
                if (out.length() > 3760) { out.setLength(mark); break; }
            }
            out.append("],\"next_offset\":");
            if (offset+returned < matched) out.append(offset+returned);
            else out.append("null");
            return out.append('}').toString();
        }
    }
}
