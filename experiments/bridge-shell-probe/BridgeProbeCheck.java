package app.fds.core.isolation;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

// CI only. No user-specified service, host or device.
public final class BridgeProbeCheck {
    private static void request(Socket socket, String service) throws IOException {
        byte[] bytes = service.getBytes(StandardCharsets.US_ASCII);
        OutputStream out = socket.getOutputStream();
        out.write(String.format(Locale.ROOT, "%04x", bytes.length).getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
        if (!"OKAY".equals(new String(socket.getInputStream().readNBytes(4), StandardCharsets.US_ASCII)))
            throw new IOException("ADB service unavailable");
    }

    private static int synthetic(byte[] response) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BridgeProbeStream client = new BridgeProbeStream(new ByteArrayInputStream(response), out);
        client.start();
        int status = client.stopAndReadExit();
        if (out.size() != 26) throw new AssertionError();
        try { client.stopAndReadExit(); throw new AssertionError(); }
        catch (IllegalStateException expected) { }
        return status;
    }

    public static void main(String[] args) throws Exception {
        byte[] frames = ("\1\3\0\0\0FDS\1\5\0\0\0READY" +
            "\1\10\0\0\0FDSBYE!!\3\1\0\0\0\0").getBytes(StandardCharsets.US_ASCII);
        if (synthetic(frames) != 0) throw new AssertionError();
        for (int i = 0; i < frames.length; i++) {
            try { synthetic(java.util.Arrays.copyOf(frames, i)); throw new AssertionError(); }
            catch (IOException expected) { }
            byte[] bad = frames.clone();
            bad[i] ^= 0x40;
            if (i == frames.length - 1) {
                if (synthetic(bad) != 64) throw new AssertionError();
            } else {
                try { synthetic(bad); throw new AssertionError(); }
                catch (IOException expected) { }
            }
        }
        if (args.length == 0) return;
        if (args.length != 1 || !args[0].matches("/data/local/tmp/fds-b21-[0-9a-f]{32}"))
            throw new IllegalArgumentException();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 5037), 3000);
            socket.setSoTimeout(5000);
            request(socket, "host:transport:emulator-5554");
            request(socket, "shell,v2,raw:exec " + args[0]);
            BridgeProbeStream client = new BridgeProbeStream(socket.getInputStream(), socket.getOutputStream());
            client.start();
            if (client.stopAndReadExit() != 0) throw new AssertionError("Probe failed");
        }
    }
}
