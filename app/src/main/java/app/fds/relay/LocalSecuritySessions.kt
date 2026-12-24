package app.fds.relay

import android.util.Base64
import java.security.MessageDigest

/**
 * Main-process owner of an experimental, memory-only authorization domain.
 * No external entry point and no grant issuance in this owner. An authenticated
 * local UI may create an EMPTY domain; it cannot restore a previous domain.
 * This is not a security boundary against malicious same-UID code.
 */
internal object LocalSecuritySessions {
    internal data class Session(val fingerprint: String, val state: LocalAuthorizationState)
    internal class StartTicket
    private var active: Session? = null
    private var pending: StartTicket? = null

    /** Single-use in-process ticket; this does not authenticate the user by itself. */
    @Synchronized
    fun beginLocally(): StartTicket? {
        if (active != null || pending != null) return null
        return StartTicket().also { pending = it }
    }

    @Synchronized
    fun cancelLocally(ticket: StartTicket) {
        if (pending === ticket) pending = null
    }

    @Synchronized
    fun current(): Session? = active

    @Synchronized
    fun startEmptyLocally(ticket: StartTicket): Session? {
        if (pending !== ticket || active != null) return null
        pending = null
        val publicDer = Base64.decode(DeviceTrustKey.publicKey(),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(publicDer)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return Session(fingerprint, LocalAuthorizationState.create("fds-device:" + fingerprint))
            .also { active = it }
    }

    @Synchronized
    fun stopLocally() {
        pending = null
        active?.state?.close()
        active = null
    }
}
