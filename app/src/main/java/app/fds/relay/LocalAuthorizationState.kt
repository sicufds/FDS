package app.fds.relay

import android.os.SystemClock

/**
 * One ephemeral local authorization domain. Not registered in Relay or Agent UI.
 * Explicit trusted UI must create a fresh instance after emergency stop;
 * neither pending pairings nor old grants are carried forward.
 */
internal class LocalAuthorizationState private constructor(
    audience: String,
    clock: LocalAuthorizationClock,
    private val elapsed: () -> Long
) : AutoCloseable {
    val grants = LocalGrantGate(clock::seconds, audience)
    val pairing = LocalPairingGate(clock::seconds, audience, grants)
    val snapshots = LocalSnapshotBroker(grants)
    val snapshotImport = LocalSnapshotImportReview(snapshots, elapsed)

    private var closed = false
    private var oauth: LocalOAuthGate? = null
    private var mailbox: CipherMailboxPump? = null

    /**
     * Trusted local owner only. Existing device identity and a selected live
     * probe grant are required. No UI, external request or legacy relay entry
     * calls this method yet. Transport ownership transfers only on success.
     */
    @Synchronized
    fun openMailboxProbeLocally(grantId: String, expectedDevicePin: String,
                               transport: CipherMailboxTransport): CipherMailboxPump? {
        if (closed || mailbox != null) return null
        val channel = DeviceTlsIdentity.openServerLocally(grants, grantId, expectedDevicePin)
            ?: return null
        return try {
            CipherMailboxPump(BoundedTlsMailboxProbe.server(channel, elapsed), transport)
                .also { mailbox = it }
        } catch (_: Exception) { channel.close(); null }
    }

    @Synchronized
    fun stopMailboxProbeLocally() {
        mailbox?.close()
        mailbox = null
    }

    /**
     * Trusted local configuration only. At most one immutable client/resource
     * configuration per domain. No registration or remote entry is exposed.
     */
    @Synchronized
    fun configureOAuthProbeLocally(resource: String, clients: Map<String, String>): LocalOAuthGate? {
        if (closed || oauth != null) return null
        return try {
            LocalOAuthGate(resource, clients, elapsed).also { oauth = it }
        } catch (_: IllegalArgumentException) { null }
    }

    @Synchronized
    fun oauthProbeLocally(): LocalOAuthGate? = if (closed) null else oauth

    @Synchronized
    override fun close() {
        closed = true
        // Stop new OAuth exchanges before the rest of the domain is closed.
        oauth?.close()
        oauth = null
        // Close grants first: even an in-flight pairing cannot mint a new grant.
        grants.closeLocally()
        stopMailboxProbeLocally()
        pairing.closeLocally()
        snapshotImport.close()
        snapshots.close()
    }

    companion object {
        fun create(audience: String): LocalAuthorizationState {
            require(audience.isNotBlank() && audience.length <= 256)
            return LocalAuthorizationState(audience,
                LocalAuthorizationClock(System.currentTimeMillis() / 1000, SystemClock::elapsedRealtime),
                SystemClock::elapsedRealtime)
        }
    }
}
