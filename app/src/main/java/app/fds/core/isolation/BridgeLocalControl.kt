package app.fds.core.isolation

import android.os.SystemClock

/** Local UI only. Never register as a tool. Pairing IO consumes a submission once. */
internal object BridgeLocalControl {
    private val lifecycle = EmbeddedShellStartup { SystemClock.elapsedRealtime() }
    private var current: EmbeddedShellStartup.Attempt? = null
    private var queued: Submission? = null
    private var running: Submission? = null

    class Submission internal constructor(
        internal val attempt: EmbeddedShellStartup.Attempt,
        internal val keyRequest: BridgePairingKeys.Request,
        internal val port: Int,
        internal val digits: CharArray
    )

    @Synchronized fun snapshot(): EmbeddedShellStartup.Snapshot {
        val state = lifecycle.snapshot()
        if (state.phase == EmbeddedShellStartup.Phase.EXPIRED) {
            discardQueued()
            if (running == null) current?.let { lifecycle.attemptTerminationConfirmed(it) }
        }
        return lifecycle.snapshot()
    }

    @Synchronized fun beginFromUser(): Boolean {
        snapshot()
        val attempt = lifecycle.beginFromUser() ?: return false
        current = attempt
        return true
    }

    /** Takes ownership even on rejection. No host, URL, command or model input. */
    @Synchronized fun submitFromUser(port: Int, code: CharArray): Submission? {
        var retained = false
        try {
            if (port !in 1024..65535 || code.size != 6 || code.any { it !in '0'..'9' }) return null
            val attempt = current ?: return null
            if (snapshot().phase != EmbeddedShellStartup.Phase.AWAITING_USER) return null
            val request = BridgePairingKeys.beginFromUser()
            if (!lifecycle.userConfirmedPairing(attempt)) {
                BridgePairingKeys.cancel(request)
                return null
            }
            return Submission(attempt, request, port, code).also {
                queued = it
                retained = true
            }
        } finally {
            if (!retained) code.fill('\u0000')
        }
    }

    /** IO worker. A successful exchange must have closed its pairing channel
     * before returning. A cancelled or expired exchange cannot publish success.
     */
    internal fun exchange(item: Submission, pairAndClose: (Int, CharArray, java.security.KeyStore.PrivateKeyEntry) -> Boolean): Boolean {
        synchronized(this) {
            if (snapshot().phase != EmbeddedShellStartup.Phase.PAIRING || queued !== item) return false
            queued = null
            running = item
        }
        var accepted = false
        try {
            val identity = BridgePairingKeys.forPairing(item.keyRequest)
            synchronized(this) {
                if (current !== item.attempt || snapshot().phase != EmbeddedShellStartup.Phase.PAIRING) return false
            }
            if (!pairAndClose(item.port, item.digits, identity)) return false
            synchronized(this) {
                accepted = lifecycle.pairingSucceeded(item.attempt)
                return accepted
            }
        } finally {
            item.digits.fill('\u0000')
            synchronized(this) {
                running = null
                if (!accepted || current !== item.attempt || lifecycle.snapshot().awaitingExit) {
                    lifecycle.transportFailed(item.attempt, EmbeddedShellStartup.Failure.PAIRING_FAILED)
                    lifecycle.attemptTerminationConfirmed(item.attempt)
                }
            }
        }
    }

    private fun discardQueued() {
        val item = queued ?: return
        queued = null
        item.digits.fill('\u0000')
        BridgePairingKeys.cancel(item.keyRequest)
        // This item never left the queue. No socket or service was created.
        lifecycle.attemptTerminationConfirmed(item.attempt)
    }

    @Synchronized fun cancelFromUser() {
        val old = current
        lifecycle.revokeFromUser()
        running?.let { BridgePairingKeys.cancel(it.keyRequest) }
        if (old != null && queued == null && running == null) lifecycle.attemptTerminationConfirmed(old)
        current = null
        discardQueued()
    }

    /** IO thread. A successful return only confirms deletion on this device. */
    @Synchronized fun forgetFromUser() {
        cancelFromUser()
        BridgePairingKeys.clearLocal()
    }
}
