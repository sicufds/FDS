package app.fds.qqarchive;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** No Android dependencies. Callers retain the keys and own the output stream. */
final class ArchiveCore {
    enum Result { STORE, DUPLICATE, PRIOR, MUTED, PREVIEW_OFF, PAUSED }

    static Result decide(boolean enabled, long since, long posted, long when, boolean muted,
                         boolean includeMuted, boolean preview, boolean includePreview,
                         boolean seen) {
        if (!enabled) return Result.PAUSED;
        if (posted < since || (when > 0 && when < since)) return Result.PRIOR;
        if (muted && !includeMuted) return Result.MUTED;
        if (preview && !includePreview) return Result.PREVIEW_OFF;
        if (seen) return Result.DUPLICATE;
        return Result.STORE;
    }

    static String token(SecretKey secret, String domain, String part) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(secret);
        byte[] raw = mac.doFinal((domain + "\0" + part).getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(64);
        String digits = "0123456789abcdef";
        for (byte b : raw) out.append(digits.charAt((b & 255) >>> 4)).append(digits.charAt(b & 15));
        return out.toString();
    }

    static byte[] seal(SecretKey key, String aad, String message) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = c.getIV();
        if (iv == null || iv.length != 12) throw new GeneralSecurityException("unexpected IV length");
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = c.doFinal(message.getBytes(StandardCharsets.UTF_8));
        byte[] buf = Arrays.copyOf(iv, 12 + encrypted.length);
        System.arraycopy(encrypted, 0, buf, 12, encrypted.length);
        return buf;
    }

    static String open(SecretKey key, String aad, byte[] packed) throws GeneralSecurityException {
        if (packed == null || packed.length < 28) throw new GeneralSecurityException("short record");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOf(packed, 12)));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(packed, 12, packed.length-12), StandardCharsets.UTF_8);
    }

    // Only canonical record JSON generated locally may enter this writer.
    static final class Batch {
        private final Writer out;
        private int n;
        private boolean done;
        Batch(Writer out) throws IOException {
            this.out = out;
            out.write("{\"format\":\"fds.qq.v1\",\"coverage\":\"observed_only\",\"records\":[\n");
        }
        void add(String json) throws IOException {
            if (done) throw new IllegalStateException();
            if (n != 0) out.write(",\n");
            out.write(json);
            n = Math.addExact(n,1);
        }
        int finish() throws IOException {
            if (done) throw new IllegalStateException();
            done = true;
            out.write("\n],\"count\":" + n + "}\n");
            out.flush();
            return n;
        }
    }

    /** These thresholds only split exports. No storage limit is enforced by this class. */
    static final class ZipParts implements Closeable {
        static final int MAX_PART_BYTES = 12 * 1024 * 1024;
        static final int MAX_PART_ROWS = 50000;
        static final int MAX_SESSIONS = 3000;
        private final ZipOutputStream zip;
        private final Set<String> sessions = new HashSet<>();
        private Batch part;
        private int index, bytes, n;
        private boolean done;

        ZipParts(OutputStream destination) {
            // Release Deflater resources on failure but never close a caller-owned descriptor.
            zip=new ZipOutputStream(new FilterOutputStream(destination) {
                @Override public void close() throws IOException { flush(); }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b,off,len);
                }
            });
        }
        private void start() throws IOException {
            zip.putNextEntry(new ZipEntry(String.format(Locale.ROOT,"QQ-%07d.json",++index)));
            // 256 bytes reserved for the object wrapper and the final record count.
            bytes=256;
            sessions.clear();
            part=new Batch(new BufferedWriter(new OutputStreamWriter(zip,StandardCharsets.UTF_8)));
        }
        private void end() throws IOException {
            part.finish();
            zip.closeEntry();
            part=null;
        }
        void add(String sid, String json) throws IOException {
            if (done) throw new IllegalStateException();
            int cost=json.getBytes(StandardCharsets.UTF_8).length+2;
            if (cost > MAX_PART_BYTES-256) throw new IOException("record too large for export");
            if (part!=null && (bytes+cost>MAX_PART_BYTES || part.n==MAX_PART_ROWS ||
                    (sessions.size()==MAX_SESSIONS && !sessions.contains(sid)))) end();
            if (part==null) start();
            part.add(json);
            sessions.add(sid);
            bytes+=cost;
            n=Math.addExact(n,1);
        }
        int finish() throws IOException {
            if (done) throw new IllegalStateException();
            done=true;
            if (part==null) start();
            end();
            zip.finish();
            zip.flush();
            return n;
        }
        @Override public void close() throws IOException { done=true; zip.close(); }
    }

    static boolean matches(String needle, String sender, String session, String text) {
        if (needle.isEmpty()) return true;
        String folded=needle.toLowerCase(Locale.ROOT);
        return sender.toLowerCase(Locale.ROOT).contains(folded)
            || session.toLowerCase(Locale.ROOT).contains(folded)
            || text.toLowerCase(Locale.ROOT).contains(folded);
    }

    static String manualLabel(String session, String text) {
        String name=session==null?"":session.trim();
        if (name.isEmpty() || name.length()>160 || text==null || text.trim().isEmpty()
            || text.length()>128*1024) throw new IllegalArgumentException("invalid manual entry");
        return name;
    }

    static String manualRecord(String id,String label,String text,long observed,boolean self) {
        String name=manualLabel(label,text);
        return record(id,name,self?"我":"",text,self?"outgoing":"unknown","manual","manual",
            0,observed,false);
    }

    static String quote(String text) {
        if (text == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (int i=0; i<text.length(); i++) {
            char c = text.charAt(i);
            if (c=='"' || c=='\\') out.append('\\').append(c);
            else if (c<32 || Character.isSurrogate(c) || c=='<' || c=='>' || c=='&' || c==0x2028 || c==0x2029) {
                String hex = "000" + Integer.toHexString(c);
                out.append("\\u").append(hex,hex.length()-4,hex.length());
            } else out.append(c);
        }
        return out.append('"').toString();
    }
    static String record(String id, String label, String sender, String text, String direction,
                         String source, String quality, long when, long captured, boolean stable) {
        return "{\"sessionId\":"+quote(id)+",\"session\":"+quote(label)+",\"sender\":"+quote(sender)
             +",\"text\":"+quote(text)+",\"direction\":"+quote(direction)+",\"source\":"+quote(source)
             +",\"quality\":"+quote(quality)+",\"time\":"+(when>0?Long.toString(when):"null")
             +",\"capturedAt\":"+captured+",\"reliableSession\":"+stable+"}";
    }
    private ArchiveCore(){}
}
