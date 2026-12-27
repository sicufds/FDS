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
            return NpkDirectory.read(apk, ARCHIVE, query, entry, at, limit);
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
