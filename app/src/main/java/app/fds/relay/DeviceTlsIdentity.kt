package app.fds.relay

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * Separate device TLS identity, not the pairing trust-root key or API-key vault.
 * Only the trusted local owner may provision it. Never recreate a missing key
 * implicitly while opening a channel. Pin rotation needs independent pairing.
 * No signing tool, raw key export, network listener or production call site.
 */
internal object DeviceTlsIdentity {
    private const val ALIAS = "fds_probe_tls_server_v1"
    private const val STORE = "AndroidKeyStore"

    private fun store() = KeyStore.getInstance(STORE).apply { load(null) }

    private fun read(ks: KeyStore): KeyStore.PrivateKeyEntry? {
        if (!ks.containsAlias(ALIAS)) return null
        val e = ks.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry
            ?: error("invalid TLS identity entry")
        val cert = e.certificate as? X509Certificate ?: error("invalid TLS certificate")
        check(e.certificateChain.size == 1 && cert.publicKey.algorithm == "EC" &&
            e.privateKey.algorithm == "EC" && e.privateKey.encoded == null)
        cert.checkValidity()
        return e
    }

    /** Explicit local provisioning only; never overwrite existing material. */
    @Synchronized
    fun provisionLocally(): String {
        val ks = store()
        val existing = read(ks)
        if (existing != null)
            return PinnedTlsProbe.fingerprint(existing.certificate as X509Certificate)
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
        generator.initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // Android TLS providers may sign a precomputed digest.
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .build())
        generator.generateKeyPair()
        return PinnedTlsProbe.fingerprint(requireNotNull(read(store())).certificate as X509Certificate)
    }

    @Synchronized
    fun existingFingerprintLocally(): String? =
        read(store())?.let { PinnedTlsProbe.fingerprint(it.certificate as X509Certificate) }

    /** A single-alias server-only JSSE key manager; no access to other keys. */
    private class ServerIdentity(private val entry: KeyStore.PrivateKeyEntry) : X509ExtendedKeyManager() {
        private fun supports(keyType: String?): Boolean = keyType == "EC"
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?,
                                       socket: Socket?): String? = null
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?,
                                             engine: SSLEngine?): String? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            if (supports(keyType)) arrayOf(ALIAS) else null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?,
                                       socket: Socket?): String? =
            if (supports(keyType)) ALIAS else null
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?,
                                             engine: SSLEngine?): String? =
            if (supports(keyType)) ALIAS else null
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == ALIAS) arrayOf(entry.certificate as X509Certificate) else null
        override fun getPrivateKey(alias: String?): PrivateKey? =
            if (alias == ALIAS) entry.privateKey else null
    }

    /** Open only with a locally selected probe grant and previously confirmed local pin. */
    @Synchronized
    fun openServerLocally(grants: LocalGrantGate, grantId: String,
                          expectedDevicePin: String): AuthorizedTlsProbe? = try {
        if (grants.tlsProbePeerPin(grantId) == null) null
        else {
            val e = read(store())
            if (e == null || PinnedTlsProbe.fingerprint(e.certificate as X509Certificate) != expectedDevicePin)
                null
            else AuthorizedTlsProbe.create(grants, grantId, arrayOf<KeyManager>(ServerIdentity(e)))
        }
    } catch (_: Exception) { null }
}
