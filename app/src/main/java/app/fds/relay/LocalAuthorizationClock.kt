package app.fds.relay

/**
 * Session-local epoch clock anchored once to elapsed realtime. Wall-clock changes
 * after construction cannot extend a grant. Recreate only with a fresh empty
 * grant/pairing store. Not a trusted external time source.
 */
internal class LocalAuthorizationClock(epochSeconds: Long, private val elapsed: () -> Long) {
    private val anchor = elapsed()
    private var last = anchor
    private var failed = false
    init { require(epochSeconds in 1..Long.MAX_VALUE / 2 && anchor >= 0) }
    private val epoch = epochSeconds

    @Synchronized
    fun seconds(): Long {
        check(!failed) { "authorization clock closed" }
        val now = try { elapsed() } catch (e: Exception) {
            failed = true
            throw IllegalStateException("authorization clock unavailable", e)
        }
        if (now < last || now < anchor) {
            failed = true
            error("authorization clock moved backwards")
        }
        last = now
        return epoch + (now - anchor) / 1000
    }
}
