package app.fds.core.isolation

/**
 * B2 launcher lifecycle only. Not a permission store, provider, or tool.
 * Trusted UI owns begin/cancel/forget; trusted transport owns evidence callbacks.
 * No credential, system setting, endpoint or arbitrary command is accepted here.
 * No callbacks are registered with AI/Relay; no production provider is wired.
 */
internal class EmbeddedShellStartup(private val elapsedMs: () -> Long) {
    enum class Phase { IDLE, AWAITING_USER, PAIRING, PAIRED, STARTING, AUTHENTICATING,
        PROBE_READY, STOPPING, STOPPED, FAILED, EXPIRED, REVOKED }
    enum class Failure { SYSTEM_DENIED, NETWORK_UNAVAILABLE, PAIRING_FAILED, SERVICE_FAILED,
        AUTHENTICATION_FAILED, LOST_CONNECTION, STOP_UNCONFIRMED }
    // Opaque identity: cannot be constructed from a model-supplied generation number.
    class Attempt internal constructor()
    data class Snapshot(val phase: Phase, val failure: Failure?, val awaitingExit: Boolean)

    private var attempt: Attempt? = null
    private var retiring: Attempt? = null
    private var phase = Phase.IDLE
    private var failure: Failure? = null
    private var deadline = 0L
    private var lastTime = 0L

    @Synchronized fun beginFromUser(): Attempt? {
        expire()
        if (retiring != null || phase !in setOf(Phase.IDLE, Phase.STOPPED, Phase.FAILED, Phase.EXPIRED, Phase.REVOKED)) return null
        // A new user action must never resume an old callback or auto-reconnect.
        val next = Attempt()
        attempt = next
        val now = elapsedMs()
        if (now < 0 || now > Long.MAX_VALUE - START_LIMIT_MS) {
            finish(Phase.EXPIRED)
            return null
        }
        lastTime = now
        deadline = now + START_LIMIT_MS
        phase = Phase.AWAITING_USER
        failure = null
        return next
    }

    @Synchronized fun userConfirmedPairing(a: Attempt): Boolean = move(a, Phase.AWAITING_USER, Phase.PAIRING)
    @Synchronized fun pairingSucceeded(a: Attempt): Boolean = move(a, Phase.PAIRING, Phase.PAIRED)
    @Synchronized fun userRequestedStart(a: Attempt): Boolean = move(a, Phase.PAIRED, Phase.STARTING)
    @Synchronized fun serviceConnected(a: Attempt): Boolean = move(a, Phase.STARTING, Phase.AUTHENTICATING)

    // Called only after the trusted transport has actually verified service identity.
    // The test probe alone must not be used for production identity authentication.
    @Synchronized fun probeAuthenticated(a: Attempt): Boolean {
        if (!move(a, Phase.AUTHENTICATING, Phase.PROBE_READY)) return false
        if (lastTime > Long.MAX_VALUE - PROBE_LIMIT_MS) {
            finish(Phase.EXPIRED)
            return false
        }
        deadline = minOf(deadline, lastTime + PROBE_LIMIT_MS)
        return true
    }

    @Synchronized fun userRequestedStop(a: Attempt): Boolean {
        expire()
        if (attempt !== a || phase !in setOf(Phase.STARTING, Phase.AUTHENTICATING, Phase.PROBE_READY)) return false
        phase = Phase.STOPPING
        if (lastTime > Long.MAX_VALUE - STOP_LIMIT_MS) {
            finish(Phase.EXPIRED)
            return false
        }
        deadline = minOf(deadline, lastTime + STOP_LIMIT_MS)
        return true
    }

    // Trusted proof that the entire attempt ended: no owned service or pairing transport remains.
    // Merely losing the socket or receiving a STOP reply is not proof.
    @Synchronized fun attemptTerminationConfirmed(a: Attempt): Boolean {
        expire()
        if (retiring === a) {
            retiring = null
            return true
        }
        if (attempt !== a || phase !in setOf(Phase.PAIRING, Phase.PAIRED, Phase.STARTING, Phase.AUTHENTICATING, Phase.PROBE_READY, Phase.STOPPING)) return false
        if (phase == Phase.STOPPING) finish(Phase.STOPPED, exitConfirmed = true)
        else finish(Phase.FAILED, Failure.LOST_CONNECTION, exitConfirmed = true)
        return true
    }

    @Synchronized fun transportFailed(a: Attempt, reason: Failure): Boolean {
        expire()
        if (attempt !== a) return false
        finish(Phase.FAILED, reason)
        return true
    }

    // Revocation removes local readiness immediately; transport still must close and confirm exit.
    @Synchronized fun revokeFromUser() { finish(Phase.REVOKED) }

    @Synchronized fun snapshot(): Snapshot {
        expire()
        return Snapshot(phase, failure, retiring != null)
    }

    private fun move(a: Attempt, expected: Phase, next: Phase): Boolean {
        expire()
        if (attempt !== a || phase != expected) return false
        phase = next
        return true
    }

    private fun expire() {
        if (attempt == null) return
        val now = elapsedMs()
        if (now < lastTime || now >= deadline) {
            if (phase == Phase.STOPPING) finish(Phase.FAILED, Failure.STOP_UNCONFIRMED)
            else finish(Phase.EXPIRED)
        } else {
            lastTime = now
        }
    }

    private fun finish(next: Phase, reason: Failure? = null, exitConfirmed: Boolean = false) {
        if (!exitConfirmed && phase in setOf(Phase.PAIRING, Phase.PAIRED, Phase.STARTING, Phase.AUTHENTICATING, Phase.PROBE_READY, Phase.STOPPING)) {
            retiring = attempt
        }
        attempt = null
        deadline = 0
        phase = next
        failure = reason
    }

    private companion object {
        const val START_LIMIT_MS = 120_000L
        const val PROBE_LIMIT_MS = 30_000L
        const val STOP_LIMIT_MS = 5_000L
    }
}
