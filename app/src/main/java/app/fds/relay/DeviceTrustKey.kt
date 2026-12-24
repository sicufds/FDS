package app.fds.relay

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Local trust-root primitive. Not exposed as a tool and not an arbitrary signing API.
 * Pairing protocol and trusted local UI must be implemented before enabling issuance.
 */
internal object DeviceTrustKey {
    private const val ALIAS = "fds_relay_device_trust_v1"
    private const val STORE = "AndroidKeyStore"
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    @Synchronized
    private fun entry(): KeyStore.PrivateKeyEntry {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry)?.let { return it }
        check(!store.containsAlias(ALIAS)) { "Invalid device trust key" }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
        generator.initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build())
        generator.generateKeyPair()
        return store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
    }

    /** DER SubjectPublicKeyInfo, base64url. Safe to publish, not a credential. */
    fun publicKey(): String = Base64.encodeToString(entry().certificate.publicKey.encoded, FLAGS)

    // No general signing endpoint. Only fixed, domain-separated protocols may use the key.

    /**
     * Relay v3 handshake only (Claude, agreed with the security lead): signs exactly
     * RelayV3.helloInput(deviceId, origin, nonce) = "FDS-RELAY-v3\n" + deviceId + "\n" + origin + "\n" + nonce.
     * deviceId must be this key's own id, so the signature cannot be reused for another device or domain.
     */
    fun signRelayHello(origin: String, nonce: String): String {
        require(origin.startsWith("https://") && origin.length <= 200) { "origin" }
        require(Regex("[A-Za-z0-9_-]{43}").matches(nonce)) { "nonce" }
        val e = entry()
        val id = RelayV3.deviceId(e.certificate.publicKey.encoded)
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(e.privateKey)
        s.update(RelayV3.helloInput(id, origin, nonce))
        return Base64.encodeToString(s.sign(), FLAGS)
    }

    fun deviceId(): String = RelayV3.deviceId(entry().certificate.publicKey.encoded)
}
