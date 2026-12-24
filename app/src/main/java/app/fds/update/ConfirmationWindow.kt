package app.fds.update

/** One request, one attached screen and one prompt attempt. An activity token
 * alone never gives access to the action. No Android callbacks run under lock. */
internal class ConfirmationWindow<T : Any>(
    private val token: String,
    private val payload: T,
    private val clock: () -> Long
) {
    companion object { const val TTL = 120_000L }
    private enum class Phase { WAITING, ATTACHED, PROMPT, CANCELLED, TAKEN, CLOSED }
    private val created = clock()
    private var phase = Phase.WAITING
    private var attempt: Any? = null

    private fun fresh(): Boolean {
        val n = clock()
        if (created >= 0 && n >= created && n - created < TTL) return true
        cancel()
        return false
    }

    @Synchronized fun attach(id: String): Boolean {
        if (id != token || phase != Phase.WAITING || !fresh()) return false
        phase = Phase.ATTACHED
        return true
    }

    @Synchronized fun begin(): Any? {
        if (phase != Phase.ATTACHED || !fresh()) return null
        phase = Phase.PROMPT
        return Any().also { attempt = it }
    }

    @Synchronized fun claim(proof: Any): T? {
        if (phase != Phase.PROMPT || proof !== attempt || !fresh()) return null
        attempt = null
        phase = Phase.TAKEN
        return payload
    }

    @Synchronized fun cancel() {
        if (phase != Phase.TAKEN && phase != Phase.CLOSED) {
            attempt = null
            phase = Phase.CANCELLED
        }
    }

    /** Return the payload for a cancellation notification at most once.
     * Successful requests send their own result from the worker. */
    @Synchronized fun close(): T? {
        val notify = phase != Phase.CLOSED && phase != Phase.TAKEN
        phase = Phase.CLOSED
        attempt = null
        return if (notify) payload else null
    }
}
