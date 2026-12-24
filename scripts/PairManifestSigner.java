import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.interfaces.*;
import java.util.Arrays;
import java.util.HexFormat;

/** Trusted final signing stage only; never run inside the application or Gradle. */
class PairManifestSigner {
    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) throw new IllegalStateException("Missing " + name);
        return value;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected private staging directory");
        Path dir = Path.of(args[0]);
        Path repo = Path.of("").toRealPath();
        Path store = Path.of(env("FDS_PRODUCTION_KEYSTORE")).toRealPath();
        if (store.startsWith(repo)) throw new SecurityException("Keystore inside checkout");
        String expected = env("FDS_PRODUCTION_CERT_SHA256");
        if (!expected.matches("[0-9a-f]{64}")) throw new SecurityException("Invalid trusted pin");
        char[] storePass = env("FDS_PRODUCTION_STORE_PASSWORD").toCharArray();
        char[] keyPass = env("FDS_PRODUCTION_KEY_PASSWORD").toCharArray();
        try {
            KeyStore ks = KeyStore.getInstance(store.toFile(), storePass);
            String alias = env("FDS_PRODUCTION_KEY_ALIAS");
            X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
            if (cert == null) throw new SecurityException("Certificate absent");
            byte[] der = cert.getEncoded();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(der));
            if (!expected.equals(digest)) throw new SecurityException("Signing certificate mismatch");
            // Refuse the repository's public test key even if wrapped in a different certificate.
            KeyStore debug = KeyStore.getInstance(repo.resolve("app/debug.keystore").toFile(), "android".toCharArray());
            if (Arrays.equals(debug.getCertificate("androiddebugkey").getPublicKey().getEncoded(),
                cert.getPublicKey().getEncoded())) throw new SecurityException("Public test key forbidden");
            byte[] body = Files.readAllBytes(dir.resolve("pair.manifest"));
            if (body.length == 0 || body.length > 4096 ||
                !new String(body, java.nio.charset.StandardCharsets.US_ASCII).startsWith("FDS-PAIR-1\n"))
                throw new SecurityException("Invalid pair manifest");
            PublicKey pub = cert.getPublicKey();
            String alg;
            if (pub instanceof RSAPublicKey rsa && rsa.getModulus().bitLength() >= 2048) alg = "SHA256withRSA";
            else if (pub instanceof ECPublicKey ec && ec.getParams().getCurve().getField().getFieldSize() >= 256)
                alg = "SHA256withECDSA";
            else throw new SecurityException("Unsupported signing key");
            Signature signer = Signature.getInstance(alg);
            signer.initSign((PrivateKey) ks.getKey(alias, keyPass));
            signer.update(body);
            byte[] signature = signer.sign();
            Signature verifier = Signature.getInstance(alg);
            verifier.initVerify(pub);
            verifier.update(body);
            if (!verifier.verify(signature)) throw new SecurityException("Self verification failed");
            Files.write(dir.resolve("pair.cer"), der, StandardOpenOption.CREATE_NEW);
            Files.write(dir.resolve("pair.sig"), signature, StandardOpenOption.CREATE_NEW);
        } finally {
            Arrays.fill(storePass, '\0');
            Arrays.fill(keyPass, '\0');
        }
    }
}
