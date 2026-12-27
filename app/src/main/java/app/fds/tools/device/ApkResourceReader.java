package app.fds.tools.device;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The caller resolves the installed APK. Never accept a file path from the command. */
public final class ApkResourceReader {
    private static final int MAX_BYTES = 512 * 1024;
    private static final int PAGE = 3960; // Reserve space for the JSON suffix.
    private static final Pattern TEXT = Pattern.compile(
            "(?i)\\.(json|xml|txt|ini|csv|yaml|yml|tsv|cfg|conf|properties|jsonl|toml)\\z");
    private static final Pattern RAW = Pattern.compile("res/raw-[a-zA-Z0-9][a-zA-Z0-9+_-]*/.+");

    private ApkResourceReader() {}

    public static String read(File apk, String query, String entry, int offset, int limit) throws IOException {
        if (offset < 0 || query.length() > 256 || !query.isEmpty() && !entry.isEmpty())
            throw new IllegalArgumentException("offset、query 或 entry 无效，query 与 entry 不能同时使用");
        if (entry.isEmpty()) {
            if (limit < 1 || limit > 60) throw new IllegalArgumentException("limit 应为 1 到 60");
        } else if (!isConfig(entry)) {
            throw new IllegalArgumentException("只允许读取 assets 或 res/raw 下的文本配置");
        }
        try (ZipFile zip = new ZipFile(apk)) {
            return entry.isEmpty() ? list(zip, query.toLowerCase(Locale.ROOT), offset, limit)
                                   : text(zip, entry, offset);
        }
    }

    public static boolean isConfig(String name) {
        return allowed(name) && TEXT.matcher(name).find();
    }

    static boolean isArchive(String name) {
        return allowed(name) && name.toLowerCase(Locale.ROOT).endsWith(".npk");
    }

    static boolean isInnerConfig(String name) {
        return safeName(name) && TEXT.matcher(name).find();
    }

    private static boolean allowed(String name) {
        return (name.startsWith("assets/") || name.startsWith("res/raw/") ||
                name.startsWith("res/raw-") && RAW.matcher(name).matches()) && safeName(name);
    }

    static boolean safeName(String name) {
        if (name.isEmpty() || name.startsWith("/") || name.startsWith("./") ||
                name.startsWith("../") || name.equals(".") || name.equals("..")) return false;
        if (name.length() > 512 || name.endsWith("/") || name.contains("//") ||
                name.contains("\\") || name.contains(":") || name.contains("/./") ||
                name.contains("/../") || name.endsWith("/.") || name.endsWith("/..")) return false;
        for (int i = 0; i < name.length();) {
            int cp = name.codePointAt(i);
            if (Character.isISOControl(cp) || cp >= 0x2028 && cp <= 0x202e || cp >= 0x2066 && cp <= 0x2069 || cp >= 0xd800 && cp <= 0xdfff) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    private static String list(ZipFile zip, String q, int offset, int limit) throws IOException {
        StringBuilder out = new StringBuilder("{\"entries\":[");
        long start = System.nanoTime();
        int scanned = 0, matched = 0, count = 0;
        boolean more = false;
        Enumeration<? extends ZipEntry> files = zip.entries();
        while (files.hasMoreElements()) {
            if (++scanned > 150000 || System.nanoTime() - start > 1500000000L)
                throw new IOException("APK 目录扫描超出限制");
            ZipEntry item = files.nextElement();
            String path = item.getName();
            if (!allowed(path) || !q.isEmpty() && !path.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (matched++ < offset) continue;
            if (count == limit) { more = true; break; }
            int mark = out.length();
            if (count != 0) out.append(',');
            out.append("{\"path\":\"");
            for (int i = 0; i < path.length(); i++) escape(out, path.charAt(i));
            out.append("\",\"size\":").append(item.getSize()).append('}');
            if (out.length() > PAGE) { out.setLength(mark); more = true; break; }
            count++;
        }
        if (offset > matched) throw new IllegalArgumentException("offset 超出列表范围");
        return out.append("],\"next_offset\":").append(more ? Integer.toString(offset + count) : "null")
                .append('}').toString();
    }

    private static String text(ZipFile zip, String name, int offset) throws IOException {
        ZipEntry item = zip.getEntry(name);
        if (item == null || !name.equals(item.getName()) || item.isDirectory())
            throw new IllegalArgumentException("未找到指定配置文件");
        if (item.getSize() < 0 || item.getSize() > MAX_BYTES || item.getCompressedSize() < 0 ||
                item.getCompressedSize() > MAX_BYTES + 8192)
            throw new IOException("配置文件过大或长度异常");
        byte[] bytes = new byte[(int) item.getSize()];
        try (InputStream in = zip.getInputStream(item)) {
            int n = 0;
            while (n < bytes.length) {
                int got = in.read(bytes, n, bytes.length - n);
                if (got <= 0) throw new IOException("配置文件截断");
                n += got;
            }
            if (in.read() != -1) throw new IOException("配置文件长度异常");
        }
        CRC32 crc = new CRC32();
        crc.update(bytes);
        if (crc.getValue() != item.getCrc()) throw new IOException("配置文件校验失败");
        return configPage(bytes, offset);
    }

    // Only explicit UTF-16 BOMs may select an alternate encoding. Never guess from arbitrary binary.
    static String configPage(byte[] bytes, int offset) throws IOException {
        if (bytes.length > MAX_BYTES || offset < 0) throw new IllegalArgumentException();
        boolean bom16 = bytes.length >= 2 && ((bytes[0] == -1 && bytes[1] == -2)
                || (bytes[0] == -2 && bytes[1] == -1));
        String value = (bom16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8)
                .newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        int chars = 0, pos = -1;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            if (Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t')
                throw new IOException("配置含二进制控制字符");
            if (chars++ == offset) pos = i;
            i += Character.charCount(cp);
        }
        if (offset > chars) throw new IllegalArgumentException("offset 超出文本范围");
        StringBuilder out = new StringBuilder("{\"text\":\"");
        int next = offset;
        while (next < chars && out.length() < PAGE) {
            int cp = value.codePointAt(pos);
            if (cp > 0xffff) out.appendCodePoint(cp);
            else escape(out, (char) cp);
            pos += Character.charCount(cp);
            next++;
        }
        return out.append("\",\"next_offset\":").append(next < chars ? Integer.toString(next) : "null")
                .append('}').toString();
    }

    // Only the three allowed control characters can reach here.
    static void escape(StringBuilder out, char c) {
        switch (c) {
            case '"': case '\\': out.append('\\').append(c); break;
            case '\n': out.append("\\n"); break;
            case '\r': out.append("\\r"); break;
            case '\t': out.append("\\t"); break;
            case '\u2028': out.append("\\u2028"); break;
            case '\u2029': out.append("\\u2029"); break;
            default: out.append(c);
        }
    }
}
