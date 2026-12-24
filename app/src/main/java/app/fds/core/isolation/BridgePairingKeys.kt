package app.fds.core.isolation

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.interfaces.RSAPublicKey

/** Local B2 client identity only. Presence never means paired or authorized.
 * Call on an IO thread. The transport must close existing sessions separately.
 * No global SSLContext or private key cache. Never used by Relay.
 */
internal object BridgePairingKeys {
    private const val ALIAS = "app.fds.bridge.local.tls.v1"
    private const val PROVIDER = "AndroidKeyStore"
    private var blocked = false
    class Request internal constructor()
    private var pending: Request? = null

    /** Capture on local confirmation, before queuing any IO. */
    @Synchronized fun beginFromUser(): Request {
        check(!blocked && pending == null)
        return Request().also { pending = it }
    }

    @Synchronized fun cancel(request: Request) {
        if (pending === request) pending = null
    }

    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    @Synchronized fun current(): KeyStore.PrivateKeyEntry? {
        check(!blocked) { "Local key cleanup required" }
        val ks = store()
        if (!ks.containsAlias(ALIAS)) return null
        val entry = ks.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        check(entry.privateKey.algorithm == "RSA" && entry.privateKey.encoded == null)
        check((entry.certificate.publicKey as RSAPublicKey).modulus.bitLength() == 2048)
        return entry
    }

    /** Only an explicit local pairing action may allocate an identity. */
    @Synchronized fun forPairing(request: Request): KeyStore.PrivateKeyEntry {
        check(pending === request) { "Pairing request no longer active" }
        pending = null
        current()?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PSS,
                KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER).apply {
            initialize(spec)
            generateKeyPair()
        }
        return checkNotNull(current())
    }

    /** Idempotent. Propagate deletion/readback errors to UI. This does not
     * remove the paired-device record from Android wireless debugging.
     */
    @Synchronized fun clearLocal() {
        pending = null
        blocked = true
        val ks = store()
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        check(!store().containsAlias(ALIAS)) { "Local key deletion unconfirmed" }
        blocked = false
    }
}
