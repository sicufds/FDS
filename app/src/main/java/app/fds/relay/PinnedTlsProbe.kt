package app.fds.relay

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509TrustManager

/**
 * Disconnected TLS 1.3 probe for FDS-aware peers, not standard MCP OAuth.
 * The caller must provision its own identity key and independently verify the
 * peer's exact SPKI SHA-256 pin. Never obtain a trusted pin from Relay alone.
 *
 * One fresh SSLContext per engine. No CA fallback, shared context, listener,
 * transport, device tool dispatch, or production key access.
 */
internal object PinnedTlsProbe {
    const val ALPN = "fds-probe/1"
    private const val TLS = "TLSv1.3"
    private val HEX = Regex("[a-f0-9]{64}")

    fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private class PeerTrust(private val pin: String, private val clientMode: Boolean) : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        private fun verify(chain: Array<out X509Certificate>?, authType: String?, server: Boolean) {
            if (server != clientMode || authType.isNullOrBlank() || chain?.size != 1)
                throw CertificateException("unexpected TLS identity or role")
            val cert = chain[0]
            cert.checkValidity()
            if (cert.basicConstraints >= 0 || cert.hasUnsupportedCriticalExtension())
                throw CertificateException("unsupported endpoint certificate")
            val usage = cert.keyUsage
            if (usage != null && (usage.isEmpty() || !usage[0]))
                throw CertificateException("TLS signing not permitted")
            val eku = cert.extendedKeyUsage
            val role = if (server) "1.3.6.1.5.5.7.3.1" else "1.3.6.1.5.5.7.3.2"
            if (eku != null && role !in eku)
                throw CertificateException("TLS endpoint role not permitted")
            if (!MessageDigest.isEqual(fingerprint(cert).toByteArray(Charsets.US_ASCII),
                    pin.toByteArray(Charsets.US_ASCII)))
                throw CertificateException("TLS peer pin mismatch")
            // TLS CertificateVerify proves possession. A pin is the trust anchor;
            // this profile intentionally does not use CA or DNS identity validation.
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            verify(chain, authType, false)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            verify(chain, authType, true)
    }

    class Channel internal constructor(val engine: SSLEngine, private val pin: String) {
        /**
         * Transport must call only after the handshake has completed, and must
         * never deliver application bytes before this check succeeds. This
         * check is not a grant; later dispatch needs local authorization.
         */
        fun verifyEstablished(): Boolean = try {
            val session = engine.session
            val cert = session.peerCertificates.singleOrNull() as? X509Certificate
            cert?.checkValidity()
            engine.handshakeStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
                !engine.isInboundDone && !engine.isOutboundDone && session.isValid &&
                session.protocol == TLS && engine.applicationProtocol == ALPN &&
                cert != null && fingerprint(cert) == pin
        } catch (_: Exception) { false }
    }

    fun create(clientMode: Boolean, identity: Array<out KeyManager>, peerPin: String): Channel {
        require(HEX.matches(peerPin) && identity.isNotEmpty())
        val context = SSLContext.getInstance(TLS)
        context.init(identity.copyOf(), arrayOf(PeerTrust(peerPin, clientMode)), null)
        val engine = context.createSSLEngine()
        engine.useClientMode = clientMode
        engine.enabledProtocols = arrayOf(TLS)
        if (!clientMode) engine.needClientAuth = true
        val params = engine.sslParameters
        params.applicationProtocols = arrayOf(ALPN)
        engine.sslParameters = params
        return Channel(engine, peerPin)
    }
}
