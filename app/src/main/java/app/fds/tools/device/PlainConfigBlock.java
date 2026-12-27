package app.fds.tools.device;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** One bounded, unencrypted configuration block. No codec guessing or dictionaries. */
final class PlainConfigBlock {
    private static final int CAP = 512 * 1024;
    private PlainConfigBlock() {}

    static byte[] decode(int codec, byte[] input, int outputSize) throws IOException {
        if (input == null || input.length > CAP + 8192 || outputSize < 0 || outputSize > CAP)
            throw new IOException("Invalid configuration size");
        switch (codec) {
            case 0:
                if (input.length != outputSize) throw new IOException("Stored size mismatch");
                return input;
            case 1: return zlib(input, new byte[outputSize]);
            case 2: return lz4(ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN), new byte[outputSize]);
            default: throw new IOException("Unsupported configuration codec");
        }
    }

    private static byte[] zlib(byte[] input, byte[] out) throws IOException {
        Inflater z = new Inflater();
        try {
            z.setInput(input);
            int pos = 0;
            while (!z.finished()) {
                // A stream can still have a trailer after exactly filling the buffer.
                int n = pos < out.length ? z.inflate(out, pos, out.length - pos) : z.inflate(new byte[1]);
                if (n > out.length - pos || (n == 0 && !z.finished()))
                    throw new IOException("Invalid zlib stream or size");
                pos += n;
            }
            if (pos != out.length || z.getRemaining() != 0) throw new IOException("Zlib length mismatch");
            return out;
        } catch (DataFormatException e) {
            throw new IOException("Invalid zlib data", e);
        } finally {
            z.end();
        }
    }

    private static int length(ByteBuffer src, int n, int available) throws IOException {
        if (n > available) throw new IOException("LZ4 length exceeds output");
        if (n == 15) {
            int extra;
            do {
                if (!src.hasRemaining()) throw new IOException("Missing LZ4 length");
                extra = src.get() & 255;
                if (extra > available - n) throw new IOException("LZ4 run too long");
                n += extra;
            } while (extra == 255);
        }
        return n;
    }

    private static byte[] lz4(ByteBuffer src, byte[] out) throws IOException {
        int pos = 0;
        while (src.hasRemaining()) {
            int token = src.get() & 255;
            int literals = length(src, token >>> 4, out.length - pos);
            if (literals > src.remaining()) throw new IOException("Truncated LZ4 literals");
            src.get(out, pos, literals);
            pos += literals;
            if (!src.hasRemaining()) {
                if (pos != out.length || (pos != literals && literals < 5))
                    throw new IOException("Invalid LZ4 final literals");
                return out;
            }
            if (src.remaining() < 2 || out.length - pos < 12)
                throw new IOException("Missing or late LZ4 match");
            int distance = src.getShort() & 65535;
            if (distance == 0 || distance > pos) throw new IOException("Invalid LZ4 distance");
            int n = 4 + length(src, token & 15, out.length - pos - 4);
            // Copy forwards so a match can reuse its own output.
            for (int j = 0; j < n; j++, pos++) out[pos] = out[pos - distance];
        }
        throw new IOException("Missing LZ4 final sequence");
    }
}
