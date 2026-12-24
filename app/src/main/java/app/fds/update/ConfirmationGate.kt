package app.fds.update

/** Never hold a monitor across an Android call. Accepted gestures keep their
 * own ticket until the platform callback, even if the caller stops waiting. */
internal class ConfirmationGate {
    private val inputs = HashSet<Any>()
    private var owner: String? = null

    // A queued request must not outlive a confirmation, even after its UI closes.
    private var generation = Any()
    @Synchronized fun snapshot(): Any? = if (owner == null) generation else null
    @Synchronized fun current(expected: Any): Boolean = owner == null && expected === generation
    @Synchronized fun beginCurrent(expected: Any): Any? =
        if (current(expected)) beginInput() else null

    @Synchronized fun beginInput(): Any? {
        if (owner != null) return null
        return Any().also { inputs.add(it) }
    }
    @Synchronized fun endInput(ticket: Any) { inputs.remove(ticket) }

    @Synchronized fun reserve(token: String): Boolean {
        if (token.isEmpty() || owner != null || inputs.isNotEmpty()) return false
        generation = Any()
        owner = token
        return true
    }
    @Synchronized fun release(token: String) {
        if (owner == token) owner = null
    }
    @Synchronized fun blocked(): Boolean = owner != null

    fun <T> input(denied: T, perform: () -> T): T {
        val ticket = beginInput() ?: return denied
        return try { perform() } finally { endInput(ticket) }
    }
}

internal val confirmationGate = ConfirmationGate()
