package app.fds.tools.device;

import org.junit.Test;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.*;

public final class NpkDirectoryTest {
    private static final String ARCHIVE = "assets/a.npk";
    private static final String NAME = "config/Stage06_铁雨.TXT";
    private static final String MARK = "fixture-only";
    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    private static byte[] utf(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static ByteBuffer le(byte[] b) { return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }

    private static final class Item {
        final String path;
        final byte[] data;
        final int length, codec;
        Item(String path, byte[] raw, int codec) throws IOException {
            this.path = path;
            this.codec = codec;
            length = raw.length;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            if (codec == 1) {
                try (DeflaterOutputStream z = new DeflaterOutputStream(buf)) { z.write(raw); }
            } else {
                if (codec == 2) { check(length < 15, "literal only"); buf.write(length << 4); }
                buf.write(raw);
            }
            data = buf.toByteArray();
        }
    }

    private static byte[] pack(Item... rows) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(new byte[24]);
        ByteBuffer table = le(new byte[28 * rows.length]);
        for (int i = 0; i < rows.length; i++) {
            Item r = rows[i];
            table.putInt(i+1).putInt(buf.size()).putInt(r.data.length).putInt(r.length).putLong(0).putInt(r.codec);
            buf.write(r.data);
        }
        int index = buf.size();
        buf.write(table.array());
        int names = 0;
        for (Item r : rows) names += utf(r.path).length + 1;
        buf.write(le(new byte[16]).put(utf("NXFN")).putInt(0).putInt(names).putInt(names).array());
        for (Item r : rows) { buf.write(utf(r.path)); buf.write(0); }
        return le(buf.toByteArray()).put(utf("NXPK")).putInt(rows.length).putInt(20, index).array();
    }
    private static String call(byte[] npk, int method, String query, String entry, int at, int limit) throws IOException {
        return call(npk,method,query,entry,at,limit,false);
    }
    private static String call(byte[] npk, int method, String query, String entry, int at, int limit,
                               boolean configsOnly) throws IOException {
        File apk = File.createTempFile("mock-nxpk", ".apk");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(apk))) {
                ZipEntry outer = new ZipEntry(ARCHIVE);
                outer.setMethod(method);
                CRC32 crc = new CRC32();
                crc.update(npk);
                outer.setCrc(crc.getValue());
                outer.setSize(npk.length);
                zip.putNextEntry(outer);
                zip.write(npk);
                zip.closeEntry();
            }
            return NpkDirectory.read(apk, ARCHIVE, query, entry, at, limit, configsOnly);
        } finally { apk.delete(); }
    }
    private static int next(String page) {
        Matcher m = Pattern.compile("\"next_offset\"\\s*:\\s*(null|[0-9]+)").matcher(page);
        check(m.find(), "missing cursor");
        return m.group(1).equals("null") ? -1 : Integer.parseInt(m.group(1));
    }
    @Test public void searchAndReadByCodePoint() throws Exception {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 3000; i++) text.append("铁🦊");
        byte[] data = pack(new Item("other.txt", utf("other"), 0), new Item(NAME, utf(text.toString()), 1),
                new Item("Stage06_b.txt", utf("第二项"), 0), new Item("mini.txt", utf("small"), 2));
        for (int method : new int[]{ZipEntry.STORED, ZipEntry.DEFLATED}) {
            String first = call(data, method, "sTage06", "", 0, 1);
            check(first.contains("\"status\":\"ok\"") && first.contains(NAME) && !first.contains("Stage06_b"), first);
            check(next(first) == 1, "cursor counts matches");
            String combined = call(data, method, "mini|铁雨", "", 0, 60);
            check(combined.contains("mini.txt") && combined.contains(NAME) && !combined.contains("other.txt"), combined);
            String last = call(data, method, "STAGE06", "", 1, 1);
            check(last.contains("Stage06_b.txt") && next(last) == -1, last);
            check(call(data, method, "铁雨", "", 0, 60).contains(NAME), "UTF-8 lookup");
            check(call(data, method, "", "Stage06_b.txt", 0, 1).contains("\"text\":\"第二项\""), "plain");
            check(call(data, method, "", "mini.txt", 0, 1).contains("\"text\":\"small\""), "lz4");
            int at = 0, pages = 0;
            StringBuilder result = new StringBuilder();
            do {
                String page = call(data, method, "", NAME, at, 1);
                Matcher m = Pattern.compile("\"text\":\"([^\"]*)\"").matcher(page);
                check(++pages < 16 && m.find(), "text response");
                result.append(m.group(1));
                int end = next(page);
                check(end == -1 || end > at && end == result.codePointCount(0, result.length()), "cursor");
                at = end;
            } while (at >= 0);
            check(pages > 1 && text.toString().contentEquals(result), "zlib pagination");
        }
    }
    private static void blocked(byte[] data, String path) throws IOException {
        try {
            String page = call(data, ZipEntry.STORED, "", path, 0, 10);
            check(!page.contains("\"text\":") && !page.contains(MARK), "leaked data");
            if (path.isEmpty()) check(!page.contains("\"path\":") && !page.contains(NAME), "invented paths");
            else check(!page.contains("\"status\":\"ok\""), "accepted " + path);
        } catch (IllegalArgumentException | IOException expected) { }
    }
    private static String partial(byte[] data, String filter, int cursor, int limit) throws IOException {
        String s = call(data, ZipEntry.STORED, filter, "", cursor, limit);
        check(s.contains("\"status\":\"partial\"") && Pattern.compile("\"valid_names\":2[,}]").matcher(s).find()
                && Pattern.compile("\"skipped_names\":4[,}]").matcher(s).find(), "global counts on partial page");
        check(!s.contains("hidden") && !s.contains("\ufffd") && !s.contains(MARK)
                && !s.contains("\"path\":\"\"") && !s.contains("xxxxxxxx"), "unsafe path disclosed");
        return s;
    }

    @Test public void keepRowAlignmentAcrossInvalidNames() throws Exception {
        String last = "config/stage06_final.txt";
        char[] pad = new char[65536 + 1700];
        Arrays.fill(pad, 'x');
        byte[] raw = pack(new Item(NAME, utf("first"), 0),
                new Item("hidden_bad.txt", utf(MARK), 0),
                new Item("hidden_" + new String(pad) + "hidden_tail.txt", utf(MARK), 0),
                new Item("", utf(MARK), 0),
                new Item("../hidden_rel.txt", utf(MARK), 0),
                new Item(last, utf("last"), 1));
        int table = le(raw).getInt(20), names = table + 6 * 28 + 16;
        raw[names + utf(NAME).length + 1 + 7] = (byte)0xff;
        String all = partial(raw, "", 0, 60);
        check(all.contains(NAME) && all.contains(last) && next(all) == -1, "full partial result");
        check(all.split("\"path\":", -1).length == 3, "unexpected names");
        for (String field : new String[]{"invalid_utf8","unsafe","empty","overlong","first_bad_name"})
            check(all.contains("\"" + field + "\":1"),all);
        String first = partial(raw, "StAgE06", 0, 1);
        String second = partial(raw, "StAgE06", 1, 1);
        check(first.contains(NAME) && !first.contains(last) && next(first) == 1, "first valid match");
        check(second.contains(last) && !second.contains(NAME) && next(second) == -1, "second valid match");
        String one = partial(raw, "hidden|FINAL", 0, 1);
        check(one.contains(last) && !one.contains(NAME) && next(one) == -1, "filtered match");
        check(partial(raw, "hidden", 0, 1).contains("\"entries\":[]"), "invalid name matched");
        for (int method : new int[]{ZipEntry.STORED, ZipEntry.DEFLATED}) {
            check(call(raw, method, "", NAME, 0, 1).contains("\"text\":\"first\""), "first text");
            check(call(raw, method, "", last, 0, 1).contains("\"text\":\"last\""), "last text");
        }
        blocked(raw, "hidden_tail.txt");
        blocked(raw, "../hidden_rel.txt");
        blocked(le(raw.clone()).putInt(table + 28 + 4, 25).array(), NAME);
        Item same = new Item(NAME, utf(MARK), 0);
        blocked(pack(same, new Item("", utf(MARK), 0), same), NAME);
    }

    @Test public void normalizeOnlySafeInnerNames() throws Exception {
        String first = "config/铁雨/Stage06/a.txt", last = "config/铁雨/Stage06/b.txt";
        String[] unsafe = {"..\\hidden.txt", "a\\..\\hidden.txt", "\\hidden.txt",
                "C:\\hidden.txt", "a\\\\hidden.txt", "a/\\hidden.txt", "\\\\server\\hidden.txt",
                "a\\hid\nden.txt", "/hidden.txt"};
        Item[] items = new Item[unsafe.length + 4];
        items[0] = new Item(first.replace('/', '\\'), utf("前"), 0);
        for (int i = 0; i < unsafe.length; i++) items[i + 1] = new Item(unsafe[i], utf(MARK), 0);
        items[items.length - 3] = new Item("config\\铁雨\\Stage06\\unknown.txt", utf(MARK), 99);
        items[items.length - 2] = new Item("plain.txt", utf("other"), 0);
        items[items.length - 1] = new Item("config/铁雨\\Stage06/b.txt", utf("后"), 1);
        byte[] raw = pack(items);
        String all = call(raw, ZipEntry.STORED, "", "", 0, 60);
        check(all.contains("\"status\":\"partial\"") && all.contains("\"valid_names\":4,")
                && all.contains("\"normalized_names\":3") && all.contains("\"with_backslash\":8"), all);
        check(all.split("\"path\":", -1).length == 5 && !all.contains("\\") && !all.contains("hidden")
                && all.contains("config/铁雨/Stage06/unknown.txt") && !all.contains(MARK), all);
        for (String q : new String[]{"铁雨/stage06/", "铁雨\\STAGE06\\"}) {
            String a = call(raw, ZipEntry.STORED, q, "", 0, 1, true);
            String b = call(raw, ZipEntry.STORED, q, "", 1, 1, true);
            check(a.contains(first) && !a.contains(last) && next(a) == 1, a);
            check(b.contains(last) && next(b) == -1 && b.contains("\"normalized_names\":3"), b);
        }
        check(call(raw, ZipEntry.STORED, "", first, 0, 1).contains("\"text\":\"前\""), first);
        check(call(raw, ZipEntry.DEFLATED, "", last, 0, 1).contains("\"text\":\"后\""), last);
        blocked(raw, items[0].path);
        blocked(raw, "config/铁雨/Stage06/unknown.txt");
        blocked(raw, "hidden.txt");
        for (String path : unsafe) blocked(raw, path.replace('\\', '/'));
        blocked(pack(items[0], new Item(first, utf(MARK), 0)), first);
    }

    @Test public void distinguishNamesAndTextCandidates() throws Exception {
        byte[] raw = pack(new Item("avatar.bin",utf("other"),0),
                new Item(NAME,utf("test"),0), new Item("bad.txt",utf("bad"),0),
                new Item("unknown.txt",utf(MARK),99), new Item("ok.json",utf("{}"),1));
        int index = le(raw).getInt(20);
        le(raw).putInt(index+2*28+4,0xfffffff0);
        String first = call(raw,ZipEntry.STORED,"","",0,1,true);
        check(first.contains(NAME) && next(first)==1 && first.contains("\"config_candidates\":2")
                && first.contains("\"invalid_records\":1") && first.contains("\"first_bad_record\":2"), first);
        String second = call(raw,ZipEntry.STORED,"","",1,60,true);
        check(second.contains("ok.json") && !second.contains("unknown.txt") && !second.contains("bad.txt")
                && !second.contains("avatar.bin") && next(second)==-1, second);
        check(call(raw,ZipEntry.STORED,"","ok.json",0,1).contains("\"text\":\"{}\""), "unrelated row");
        blocked(raw,"bad.txt");
        blocked(raw,"unknown.txt");
        int tag = index+5*28;
        String[] errors = {"missing_nxfn","unsupported_name_flags","name_lengths_differ"};
        for (int k=0; k<errors.length; k++) {
            byte[] wrong = le(raw.clone()).putInt(tag+4*k,0x7fff).array();
            String s = call(wrong,ZipEntry.STORED,"","",0,1);
            check(s.contains(errors[k]) && !s.contains("\"path\":"),s);
        }
    }

    @Test public void brokenNameCountPermitsListingOnly() throws Exception {
        String last = "config/unfinished.txt";
        byte[] data = pack(new Item(NAME, utf(MARK), 0), new Item(last, utf("other"), 0));
        int header = le(data).getInt(20) + 2 * 28;
        int names = header + 16;
        byte[] cut = Arrays.copyOf(data, data.length - 1);
        byte[] missing = Arrays.copyOf(data, names + utf(NAME).length + 1);
        byte[] extra = Arrays.copyOf(data, data.length + 2);
        extra[data.length] = 'x';
        for (byte[] b : new byte[][]{missing, extra}) {
            int len = b.length - names;
            le(b).putInt(header + 8, len).putInt(header + 12, len);
        }
        for (byte[] broken : new byte[][]{cut, missing, extra}) {
            String s = call(broken, ZipEntry.STORED, "", "", 0, 60);
            check(s.contains(NAME) && !s.contains(MARK), "lost safe first name");
            check(s.contains("\"mapping_verified\":false") && !s.contains("\"size\":")
                    && !s.contains("\"config_candidate\":true"),s);
            check(call(broken,ZipEntry.STORED,"","",0,60,true).contains("unverified_mapping"),s);
            if (broken != extra) check(!s.contains(last), "unterminated name disclosed");
            blocked(broken, NAME);
            blocked(broken, last);
        }
    }
    @Test public void rejectUnsafeAndAmbiguousEntries() throws Exception {
        for (String path : new String[]{"../a.txt", "/a.txt", "a/../x.txt", "a\\b.txt", "a//b.txt", "a.bin"})
            blocked(pack(new Item(path, utf(MARK), 0)), path);
        Item valid = new Item(NAME, utf(MARK), 0);
        blocked(pack(valid, valid), NAME);
        blocked(pack(new Item(NAME, utf(MARK), 0x10000)), NAME);
        blocked(pack(new Item(NAME, utf(MARK + "\u0000"), 0)), NAME);
        blocked(pack(new Item(NAME, new byte[]{(byte)0xff}, 0)), NAME);
        byte[] edge = new byte[512 * 1024];
        Arrays.fill(edge, (byte)'x');
        check(call(pack(new Item(NAME, edge, 1)), ZipEntry.STORED, "", NAME, 0, 1).contains("\"text\":\"xxx"), "512 KiB");
        edge = Arrays.copyOf(edge, edge.length + 1);
        edge[edge.length - 1] = (byte)'x';
        blocked(pack(new Item(NAME, edge, 1)), NAME);
        byte[] good = pack(valid);
        int index = le(good).getInt(20);
        for (int field : new int[]{index+28, index+32, index+40}) {
            byte[] wrong = le(good.clone()).putInt(field,-1).array();
            blocked(wrong,"");
            blocked(wrong,NAME);
        }
        byte[] alias = pack(valid, new Item("other.bin",utf("abc"),0));
        blocked(le(alias).putInt(le(alias).getInt(20)+28+4,25).array(),NAME);
        byte[] utf16 = "中文配置".getBytes(StandardCharsets.UTF_16);
        check(call(pack(new Item(NAME,utf16,0)), ZipEntry.STORED, "", NAME,0,1).contains("中文配置"),"UTF-16 BOM");
        for (int field : new int[]{4, 20, index + 4, index + 8, index + 12})
            blocked(le(good.clone()).putInt(field, -1).array(), NAME);
        blocked(le(good.clone()).putInt(index + 4, index).array(), NAME);
        for (byte[] unknown : new byte[][]{Arrays.copyOf(good, index + 28), le(good.clone()).putInt(0, 0).array()}) {
            blocked(unknown, "");
            blocked(unknown, NAME);
        }
    }
}
