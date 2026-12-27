package app.fds.tools.device;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** One public NPK from the APK already selected by the package manager. No extraction. */
final class ApkAssetSlice implements Closeable {
    static final class LimitException extends IOException {
        LimitException(String message) { super(message); }
    }

    private static final int MIB = 1 << 20;
    private static final long MAX_SIZE = 4096L * MIB;
    private static final long TIME_NS = 6_000_000_000L;
    private final long started;
    private final ZipFile zip;
    private final ZipEntry entry;
    private InputStream stream;
    private long position;
    private long readLeft = 24L * MIB;
    private long inflateLeft = 128L * MIB;
    private boolean closed;

    private ApkAssetSlice(ZipFile zip, ZipEntry entry, long started) {
        this.zip = zip;
        this.entry = entry;
        this.started = started;
        // Already-compressed games may still be wrapped in low-ratio ZIP deflate.
        // Permit one full pass for those, within the same wall-time and heap limits.
        if (entry.getCompressedSize() * 5 >= entry.getSize() * 4)
            inflateLeft = 1152L * MIB;
    }

    private static void checkTime(long start) throws LimitException {
        if (System.nanoTime() - start >= TIME_NS || Thread.currentThread().isInterrupted())
            throw new LimitException("资源包读取超时或被中断");
    }

    static ApkAssetSlice open(File apk, String asset) throws IOException {
        if (asset == null || !ApkResourceReader.isArchive(asset))
            throw new IllegalArgumentException("只允许公开资源中的 NPK");
        long start = System.nanoTime();
        ZipFile zip = new ZipFile(apk);
        boolean keep = false;
        try {
            if (zip.size() > 150000) throw new LimitException("APK 目录超出扫描上限");
            ZipEntry found = null;
            String directory = asset + "/";
            Enumeration<? extends ZipEntry> it = zip.entries();
            while (it.hasMoreElements()) {
                checkTime(start);
                ZipEntry item = it.nextElement();
                if (directory.equals(item.getName())) throw new IOException("同名资源目录");
                if (!asset.equals(item.getName())) continue;
                if (found != null || item.isDirectory()) throw new IOException("资源包名称不唯一");
                found = item;
            }
            if (found == null) throw new IllegalArgumentException("未找到指定资源包");
            long size = found.getSize(), packed = found.getCompressedSize();
            if (size < 0 || packed < 0 || packed > apk.length())
                throw new IOException("资源包长度异常");
            if (size > MAX_SIZE || packed > MAX_SIZE) throw new LimitException("资源包超过 4 GiB");
            if (found.getMethod() == ZipEntry.STORED) {
                if (size != packed) throw new IOException("未压缩资源包长度不一致");
            } else if (found.getMethod() != ZipEntry.DEFLATED) {
                throw new IOException("不支持此 APK 条目的压缩格式");
            }
            checkTime(start);
            ApkAssetSlice result = new ApkAssetSlice(zip, found, start);
            keep = true;
            return result;
        } finally {
            if (!keep) zip.close();
        }
    }

    long size() { return entry.getSize(); }
    boolean stored() { return entry.getMethod() == ZipEntry.STORED; }

    private void checkRange(long offset, int count) throws IOException {
        if (closed) throw new IOException("资源包已关闭");
        checkTime(started);
        if (count < 0 || offset < 0 || offset > size() - count)
            throw new EOFException("资源包读取越界");
        if (count > MIB || count > readLeft)
            throw new LimitException("单次读取上限 1 MiB，累计上限 24 MiB");
        if (count != 0 && !stored()) {
            long skip = offset < position ? offset : offset - position;
            if (skip + count > inflateLeft) throw new LimitException("超出累计解压上限");
        }
    }

    synchronized byte[] read(long offset, int count) throws IOException {
        checkRange(offset, count);
        byte[] bytes = new byte[count];
        readFully(offset, bytes, 0, count);
        return bytes;
    }

    synchronized void readFully(long offset, byte[] buf, int off, int len) throws IOException {
        if (len < 0 || off < 0 || off > buf.length - len) throw new IndexOutOfBoundsException();
        checkRange(offset, len);
        if (len == 0) return;
        readLeft -= len;
        // Charge all output, including skipped bytes and any replay after a backward seek.
        if (!stored()) inflateLeft -= (offset < position ? offset : offset - position) + len;
        try {
            if (stream == null || offset < position) {
                if (stream != null) stream.close();
                stream = zip.getInputStream(entry);
                if (stream == null) throw new IOException("资源包不可读");
                position = 0;
            }
            byte[] discard = null;
            while (position < offset) {
                checkTime(started);
                int step = (int) Math.min(MIB, offset - position);
                long n = stored() ? stream.skip(step) : 0;
                if (n == 0) {
                    if (discard == null) discard = new byte[65536];
                    n = stream.read(discard, 0, Math.min(step, discard.length));
                }
                if (n <= 0 || n > step) throw new EOFException("资源包定位失败");
                position += n;
            }
            while (len > 0) {
                checkTime(started);
                int n = stream.read(buf, off, len);
                if (n <= 0 || n > len) throw new EOFException("资源包内容截断");
                position += n;
                off += n;
                len -= n;
            }
            checkTime(started);
        } catch (IOException failure) {
            try { close(); } catch (IOException ignored) { }
            throw failure;
        }
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        try { if (stream != null) stream.close(); }
        finally { zip.close(); }
    }
}
