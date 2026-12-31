package app.fds.qqarchive;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.security.KeyStore;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** The archive is per installation. Do not copy its files to another device. */
final class Vault {
    final SecretKey data, index;
    private static final String PREFIX = "fds.qqarchive.v1.";
    Vault(boolean mayCreate, String slot) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        data = key(ks, true, mayCreate, slot);
        index = key(ks, false, mayCreate, slot);
    }
    static void wipeKeys(String slot) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        for (String suffix : new String[]{"data","index"}) ks.deleteEntry(PREFIX+slot+suffix);
    }
    private static SecretKey key(KeyStore store, boolean cipher, boolean mayCreate, String slot) throws Exception {
        String alias = PREFIX+slot+(cipher ? "data" : "index");
        if (store.containsAlias(alias)) {
            SecretKey existing = (SecretKey)store.getKey(alias,null);
            if (existing == null) throw new IllegalStateException("key unavailable");
            return existing;
        }
        if (!mayCreate) throw new IllegalStateException("missing key");
        String alg = cipher ? KeyProperties.KEY_ALGORITHM_AES : KeyProperties.KEY_ALGORITHM_HMAC_SHA256;
        KeyGenerator kg = KeyGenerator.getInstance(alg, "AndroidKeyStore");
        int purpose = cipher ? (KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                             : (KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY);
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(alias,purpose).setKeySize(256);
        if (cipher) spec.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE);
        else spec.setDigests(KeyProperties.DIGEST_SHA256);
        kg.init(spec.build());
        return kg.generateKey();
    }
}
