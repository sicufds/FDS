package app.fds.relay

import javax.net.ssl.KeyManager
import javax.net.ssl.SSLEngine

/**
 * Trusted transport owner only. Binds a server-side TLS probe to one locally
 * selected grant, never a grant or pin supplied by the remote peer.
 * No actual tool dispatcher. The owner must serialize engine access and stop
 * forwarding on denial; closing the engine alone cannot close a future socket.
 */
internal class AuthorizedTlsProbe private constructor(
    private val grants: LocalGrantGate,
    private val grantId: String,
    private val peerPin: String,
    private val channel: PinnedTlsProbe.Channel
) : AutoCloseable {
    val engine: SSLEngine get() = channel.engine
    private var closed = false

    /** Check even during handshake; a revoked grant must not keep negotiating. */
    @Synchronized
    fun grantLive(): Boolean {
        if (closed) return false
        val allowed = try {
            !engine.useClientMode && engine.needClientAuth &&
                grants.tlsProbePeerPin(grantId) == peerPin
        } catch (_: Exception) { false }
        if (!allowed) close()
        return allowed
    }

    /** Call after completed handshake and again before each synthetic probe. */
    @Synchronized
    fun permitsProbe(): Boolean {
        if (closed) return false
        val allowed = try {
            !engine.useClientMode && engine.needClientAuth &&
                grants.tlsProbePeerPin(grantId) == peerPin && channel.verifyEstablished()
        } catch (_: Exception) { false }
        if (!allowed) close()
        return allowed
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { engine.session.invalidate() } catch (_: Exception) { }
        try { engine.closeOutbound() } catch (_: Exception) { }
    }

    companion object {
        internal fun create(grants: LocalGrantGate, locallySelectedGrantId: String,
                            identity: Array<out KeyManager>): AuthorizedTlsProbe? {
            val pin = grants.tlsProbePeerPin(locallySelectedGrantId) ?: return null
            return AuthorizedTlsProbe(grants, locallySelectedGrantId, pin,
                PinnedTlsProbe.create(false, identity, pin))
        }
    }
}
