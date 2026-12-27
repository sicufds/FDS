package app.fds.tools.device;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;
import org.junit.Test;

public final class PlainConfigBlockTest {
    private static void ok(int codec, byte[] input, byte[] expected) throws IOException {
        if (!Arrays.equals(expected, PlainConfigBlock.decode(codec, input, expected.length)))
            throw new AssertionError("Wrong block contents");
    }
    private static void reject(int codec, byte[] input, int size) {
        try {
            PlainConfigBlock.decode(codec, input, size);
            throw new AssertionError("Malformed block accepted");
        } catch (IOException expected) { }
    }
    private static byte[] compress(byte[] src) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(buf)) { z.write(src); }
        return buf.toByteArray();
    }

    @Test public void limitsAndZlib() throws IOException {
        int cap = 512 * 1024;
        byte[] empty = {}, full = new byte[cap];
        ok(0, full, full);
        reject(0, empty, 1);
        reject(0, null, 0);
        reject(0, empty, -1);
        reject(1, empty, cap + 1);
        reject(1, new byte[cap + 8193], cap);
        reject(3, empty, 0);
        reject(257, empty, 0);
        ok(1, compress(empty), empty);
        byte[] z = compress(full);
        ok(1, z, full);
        reject(1, z, cap - 1);
        reject(1, compress(empty), 1);
        reject(1, Arrays.copyOf(z, z.length - 1), cap);
        reject(1, Arrays.copyOf(z, z.length + 1), cap);
        z[z.length - 1] ^= 1;
        reject(1, z, cap);
    }

    @Test public void lz4Sequences() throws IOException {
        ok(2, new byte[]{0}, new byte[0]);
        ok(2, new byte[]{32, 65, 66}, new byte[]{65, 66});
        byte[] run = {47, 65, 66, 2, 0, (byte)255, 1, 80, 1, 2, 3, 4, 5};
        byte[] want = new byte[282];
        for (int i = 0; i < 277; i++) want[i] = (byte)(65 + (i & 1));
        System.arraycopy(run, 8, want, 277, 5);
        ok(2, run, want);
        byte[] longLiteral = new byte[273];
        longLiteral[0] = (byte)240;
        longLiteral[1] = (byte)255;
        ok(2, longLiteral, new byte[270]);
        for (int i = 0; i < run.length; i++) reject(2, Arrays.copyOf(run, i), want.length);
        reject(2, run, want.length - 1);
        reject(2, run, want.length + 1);
        reject(2, Arrays.copyOf(run, run.length + 1), want.length);
        reject(2, new byte[]{(byte)240, (byte)255}, 270);
        reject(2, new byte[]{(byte)240, 1}, 15);
        reject(2, new byte[]{16, 1, 1}, 20);
        reject(2, new byte[]{16, 1, 1, 0, 80, 1, 2, 3, 4, 5}, 10);
        reject(2, new byte[]{24, 1, 1, 0, 64, 1, 2, 3, 4}, 17);
        run[3] = 0;
        reject(2, run, want.length);
        run[3] = 3;
        reject(2, run, want.length);
    }
}
