package app.fds.core.isolation;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single IO worker on an already authenticated, deadline-bounded shell-v2
 * raw channel. The owner closes the channel on cancellation. No commands.
 * A protocol response alone proves neither service identity nor termination.
 */
final class BridgeProbeStream {
    private final DataInputStream input;
    private final OutputStream output;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean ready = new AtomicBoolean();

    BridgeProbeStream(InputStream in, OutputStream out) {
        input = new DataInputStream(in);
        output = out;
    }

    void start() throws IOException {
        if (!started.compareAndSet(false, true)) throw new IllegalStateException();
        exchange("FDSHELLO", "FDSREADY");
        ready.set(true);
    }

    /** Returns the unsigned exit status. Missing exit evidence always throws. */
    int stopAndReadExit() throws IOException {
        if (!ready.compareAndSet(true, false)) throw new IllegalStateException();
        exchange("FDSSTOP!", "FDSBYE!!");
        if (input.readUnsignedByte() != 3 || Integer.reverseBytes(input.readInt()) != 1)
            throw new IOException("Missing probe exit status");
        return input.readUnsignedByte();
    }

    private void exchange(String request, String reply) throws IOException {
        output.write(new byte[]{0, 8, 0, 0, 0});
        output.write(request.getBytes(StandardCharsets.US_ASCII));
        output.flush();
        int received = 0;
        while (received < reply.length()) {
            int channel = input.readUnsignedByte();
            int size = Integer.reverseBytes(input.readInt());
            if (channel != 1 || size <= 0 || size > reply.length() - received)
                throw new IOException("Invalid probe frame");
            for (int i = 0; i < size; i++)
                if (input.readUnsignedByte() != reply.charAt(received++))
                    throw new IOException("Invalid probe reply");
        }
    }
}
