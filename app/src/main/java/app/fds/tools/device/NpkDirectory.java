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
        if (offset < 0 || offset > MAX_ROWS || limit < 1 || limit > 60 || query.length() > 256 ||
                !entry.isEmpty() && (!query.isEmpty() || !ApkResourceReader.isInnerConfig(entry)))
            throw new IllegalArgumentException("Invalid NPK request");
        try (ApkAssetSlice a = ApkAssetSlice.open(apk, archive)) {
            return inspect(a, query.toLowerCase(Locale.ROOT), entry, offset, limit);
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

    private static String inspect(ApkAssetSlice a, String query, String entry, int offset, int limit)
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
        // The entire table is validated before disclosing even the first path.
        byte[] rows = new byte[(int)tableBytes];
        try {
            for (int i = 0; i < rows.length; i += 262144) {
                a.readFully(start+i, rows, i, Math.min(262144, rows.length-i));
            }
        } catch (ApkAssetSlice.LimitException e) {
            return stop("budget_exceeded", info);
        }
        int[] stats = new int[4];
        for (int i = 0; i < rows.length; i += RECORD) {
            long pos = u32(rows,i+4), stored = u32(rows,i+8), size = u32(rows,i+12), codec = u32(rows,i+24);
            if ((pos < HEADER && (stored != 0 || size != 0)) || pos > start || stored > start-pos ||
                    (stored == 0 && size != 0) || (codec == 0 && stored != size))
                return stop("unsupported_directory", info);
            stats[(int)Math.min(codec,3L)]++;
        }
        info += ",\"stored\":" + stats[0] + ",\"zlib\":" + stats[1] + ",\"lz4\":" + stats[2] +
                ",\"other\":" + stats[3] + ",\"tail_size\":" + tail;
        if (tail == 0) return stop("index_only", info);
        if (tail < 16L + 2L*n) return stop("unrecognized_names", info);
        byte[] tag = a.read(start + tableBytes, 16);
        if (tag[0] != 'N' || tag[1] != 'X' || tag[2] != 'F' || tag[3] != 'N' ||
                u32(tag,4) != 0 || u32(tag,8) != u32(tag,12))
            return stop("unrecognized_names", info);
        Names names = new Names(a, start + tableBytes + 16);
        Page page = new Page(query, offset, limit);
        int selected = -1;
        try {
            for (int i = 0; i < rows.length; i += RECORD) {
                String path = names.next();
                if (path == null || !ApkResourceReader.safeName(path))
                    return stop("unrecognized_names", info);
                if (entry.isEmpty()) {
                    page.add(path, rows, i);
                } else if (entry.equals(path)) {
                    if (selected >= 0) return stop("ambiguous_path", info);
                    selected = i;
                }
            }
        } catch (CharacterCodingException e) {
            return stop("unrecognized_names", info);
        }
        if (!names.finished()) return stop("unrecognized_names", info);
        if (entry.isEmpty()) return page.finish(info);
        if (selected < 0) return stop("not_found", info);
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

    /** At most 64 KiB of path data is buffered, including for large archives. */
    private static final class Names {
        private final ApkAssetSlice source;
        private final byte[] block = new byte[65536], path = new byte[1536];
        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        private int i, end;
        private long at;
        Names(ApkAssetSlice source, long at) { this.source = source; this.at = at; }
        private int nextByte() throws IOException {
            if (i == end) {
                if (at == source.size()) return -1;
                end = (int)Math.min(block.length, source.size()-at);
                source.readFully(at, block, 0, end);
                at += end;
                i = 0;
            }
            return block[i++] & 255;
        }
        String next() throws IOException {
            for (int j = 0; j <= path.length; j++) {
                int b = nextByte();
                if (b == 0) return decoder.decode(ByteBuffer.wrap(path,0,j)).toString();
                if (b < 0 || j == path.length) return null;
                path[j] = (byte)b;
            }
            return null;
        }
        boolean finished() throws IOException {
            if (source.size()-at+end-i > 15) return false;
            int b;
            while ((b = nextByte()) >= 0) if (b != 0) return false;
            return true;
        }
    }

    private static final class Page {
        final String[] terms;
        final int offset, limit;
        int matched, returned;
        boolean more;
        final StringBuilder paths = new StringBuilder();
        Page(String query, int offset, int limit) {
            terms = query.isEmpty() ? new String[0] : query.split("\\|", -1);
            if (terms.length > 12) throw new IllegalArgumentException("Too many filters");
            for (String term : terms) if (term.isEmpty()) throw new IllegalArgumentException("Empty filter");
            this.offset = offset;
            this.limit = limit;
        }
        boolean matches(String path) {
            if (terms.length == 0) return true;
            String name = path.toLowerCase(Locale.ROOT);
            for (String term : terms) if (name.contains(term)) return true;
            return false;
        }
        void add(String path, byte[] rows, int i) {
            if (more || !matches(path)) return;
            if (matched++ < offset) return;
            if (returned == limit) { more = true; return; }
            int mark = paths.length();
            if (returned > 0) paths.append(',');
            paths.append("{\"path\":\"");
            for (int j = 0; j < path.length(); j++) ApkResourceReader.escape(paths, path.charAt(j));
            long len = u32(rows,i+12);
            boolean config = ApkResourceReader.isInnerConfig(path) && len <= MAX_TEXT &&
                    u32(rows,i+8) <= MAX_TEXT+8192 && u32(rows,i+24) <= 2;
            paths.append("\",\"size\":").append(len).append(",\"config_candidate\":").append(config).append('}');
            if (paths.length() > 3550) { paths.setLength(mark); more = true; }
            else returned++;
        }
        String finish(String info) {
            if (matched < offset) throw new IllegalArgumentException("Invalid NPK offset");
            return "{\"status\":\"ok\"" + info + ",\"entries\":[" + paths +
                    "],\"next_offset\":" + (more ? Integer.toString(offset+returned) : "null") + "}";
        }
    }
}
