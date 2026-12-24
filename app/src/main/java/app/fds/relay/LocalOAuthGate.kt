package app.fds.relay

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Device-owned, memory-only OAuth authorization-code prototype.
 * No HTTP endpoints, client registration, refresh tokens or device-tool scope.
 * Only a trusted local owner may approve a reviewed request or revoke clients.
 * A bearer token is replayable by anyone who possesses it; NOT proof of possession.
 */
internal class LocalOAuthGate(
    private val resource: String,
    registered: Map<String, String>,
    private val elapsed: () -> Long
) : AutoCloseable {
    private val clients = registered.toMap()
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private var lastTime = 0L
    private var closed = false
    private val disabled = mutableSetOf<String>()

    data class Request(val clientId: String, val redirectUri: String, val resource: String,
                       val scope: String, val codeChallenge: String, val method: String,
                       val state: String) {
        override fun toString() = "OAuthRequest(redacted)"
    }
    data class Review(val id: String, val request: Request) {
        override fun toString() = "OAuthReview(redacted)"
    }
    data class Authorization(val code: String, val redirectUri: String, val state: String) {
        override fun toString() = "OAuthAuthorization(redacted)"
    }
    data class Token(val accessToken: String, val expiresIn: Long, val scope: String) {
        override fun toString() = "OAuthToken(redacted)"
    }
    /** In-process delivery capability; never expose this object in the review UI. */
    internal class DeliveryTicket
    private data class Pending(val request: Request, val expires: Long,
                               val delivery: DeliveryTicket? = null, val approved: Boolean = false)
    private data class Access(val clientId: String, val expires: Long)
    private val pending = mutableMapOf<String, Pending>()
    internal class ReviewTicket
    private data class ActiveReview(val ticket: ReviewTicket, val id: String, val expires: Long)
    private var activeReview: ActiveReview? = null
    private val codes = mutableMapOf<String, Pending>()
    private val tokens = mutableMapOf<String, Access>()

    init {
        require(https(resource, false) && clients.size in 1..16)
        require(clients.all { (id, uri) -> CLIENT.matches(id) && https(uri, false) })
    }

    private fun https(value: String, allowQuery: Boolean): Boolean = try {
        val u = URI(value)
        value.length <= 2048 && value.all { it.code in 33..126 } &&
            u.scheme == "https" && !u.host.isNullOrBlank() &&
            u.rawUserInfo == null && u.rawFragment == null &&
            (allowQuery || u.rawQuery == null)
    } catch (_: Exception) { false }

    private fun now(): Long? {
        if (closed) return null
        val t = try { elapsed() } catch (_: Exception) { -1L }
        if (t < lastTime || t < 0 || t > Long.MAX_VALUE / 2) {
            close()
            return null
        }
        lastTime = t
        val review = activeReview
        if (review != null && review.expires <= t) {
            pending.remove(review.id)
            activeReview = null
        }
        pending.entries.removeAll { it.value.expires <= t }
        codes.entries.removeAll { it.value.expires <= t }
        tokens.entries.removeAll { it.value.expires <= t }
        return t
    }

    private fun secret() = encoder.encodeToString(ByteArray(32).also { random.nextBytes(it) })
    private fun hash(value: String) = encoder.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII)))

    private fun matches(a: String, b: String) =
        MessageDigest.isEqual(a.toByteArray(Charsets.US_ASCII), b.toByteArray(Charsets.US_ASCII))

    @Synchronized
    fun begin(request: Request): Review? {
        val t = now() ?: return null
        if (pending.size >= 16 || request.clientId in disabled ||
            clients[request.clientId] != request.redirectUri ||
            request.resource != resource || request.scope != PROBE_SCOPE ||
            request.method != "S256" || !SECRET.matches(request.codeChallenge) ||
            request.state.length !in 16..256 ||
            !request.state.all { it.code in 33..126 }) return null
        val id = secret()
        if (id in pending) return null
        pending[id] = Pending(request, t + 120_000L)
        return Review(id, request)
    }

    /** Future trusted transport adapter holds this capability, never the UI. */
    @Synchronized
    fun beginForDelivery(request: Request): DeliveryTicket? {
        val review = begin(request) ?: return null
        val p = pending[review.id] ?: return null
        return DeliveryTicket().also { pending[review.id] = p.copy(delivery = it) }
    }

    /** Only unapproved delivery-backed requests appear in the local UI. */
    @Synchronized
    fun reviewsLocally(): List<Review> {
        now() ?: return emptyList()
        return pending.entries.filter { it.value.delivery != null && !it.value.approved }
            .map { (id, p) -> Review(id, p.request) }
    }

    /** Local review only. No authority is created until the separate OS callback.
     * Tickets are in-process correlation handles, not cryptographic OS proofs. */
    @Synchronized
    fun prepareReviewLocally(displayed: Review): ReviewTicket? {
        val t = now() ?: return null
        if (activeReview != null) return null
        val p = pending[displayed.id] ?: return null
        if (p.approved) return null
        if (p.request != displayed.request || p.request.clientId in disabled) {
            pending.remove(displayed.id)
            return null
        }
        return ReviewTicket().also {
            activeReview = ActiveReview(it, displayed.id, minOf(p.expires, t + 60_000L))
        }
    }

    /** Only the successful, matching system authentication callback may call this.
     * This direct result path is for the disconnected protocol tests, not the UI. */
    @Synchronized
    fun completeAfterSystemAuthenticationLocally(ticket: ReviewTicket): Authorization? {
        val t = now() ?: return null
        val review = activeReview ?: return null
        if (review.ticket !== ticket) return null
        activeReview = null
        val p = pending[review.id] ?: return null
        if (p.delivery != null) return null
        pending.remove(review.id)
        return issue(p, t)
    }

    /** Called only by the matching system authentication callback. No code returned to UI. */
    @Synchronized
    fun approveForDeliveryLocally(ticket: ReviewTicket): Boolean {
        val t = now() ?: return false
        val review = activeReview ?: return false
        if (review.ticket !== ticket) return false
        activeReview = null
        val p = pending[review.id] ?: return false
        if (p.delivery == null || p.approved || p.request.clientId in disabled) {
            pending.remove(review.id)
            return false
        }
        pending[review.id] = p.copy(approved = true, expires = minOf(p.expires, t + 60_000L))
        return true
    }

    /** Retrieve once using the original in-process capability, never a UI review ID. */
    @Synchronized
    fun takeAuthorization(ticket: DeliveryTicket): Authorization? {
        val t = now() ?: return null
        val entry = pending.entries.firstOrNull { it.value.delivery === ticket } ?: return null
        val p = entry.value
        if (!p.approved) return null
        pending.remove(entry.key)
        return issue(p, t)
    }

    /** Trusted transport owner cancels its own unfinished request on disconnect. */
    @Synchronized
    fun cancelDelivery(ticket: DeliveryTicket): Boolean {
        now() ?: return false
        val id = pending.entries.firstOrNull { it.value.delivery === ticket }?.key ?: return false
        return denyLocally(id)
    }

    private fun issue(p: Pending, t: Long): Authorization? {
        if (p.request.clientId in disabled || codes.size >= 32) return null
        val raw = secret()
        val key = hash(raw)
        if (key in codes) return null
        codes[key] = Pending(p.request, minOf(p.expires, t + 60_000L))
        return Authorization(raw, p.request.redirectUri, p.request.state)
    }

    @Synchronized
    fun denyLocally(id: String): Boolean {
        if (activeReview?.id == id) activeReview = null
        return pending.remove(id) != null
    }

    @Synchronized
    fun cancelReviewLocally(ticket: ReviewTicket) {
        val review = activeReview ?: return
        if (review.ticket !== ticket) return
        activeReview = null
        pending.remove(review.id)
    }

    @Synchronized
    fun cancelPendingLocally() {
        activeReview = null
        pending.clear()
    }

    /** A redemption attempt consumes the code, including wrong binding/verifier. */
    @Synchronized
    fun exchange(code: String, clientId: String, redirectUri: String,
                 targetResource: String, verifier: String): Token? {
        val t = now() ?: return null
        if (!SECRET.matches(code)) return null
        val p = codes.remove(hash(code)) ?: return null
        val r = p.request
        if (r.clientId in disabled || r.clientId != clientId || r.redirectUri != redirectUri ||
            r.resource != targetResource || targetResource != resource ||
            !VERIFIER.matches(verifier) || !matches(hash(verifier), r.codeChallenge) ||
            tokens.size >= 64) return null
        val raw = secret()
        val key = hash(raw)
        if (key in tokens) return null
        tokens[key] = Access(clientId, t + 60_000L)
        return Token(raw, 60, PROBE_SCOPE)
    }

    /** Validates only the synthetic probe scope, never any real tool. */
    @Synchronized
    fun permitsProbe(token: String, targetResource: String): Boolean {
        now() ?: return false
        if (targetResource != resource || !SECRET.matches(token)) return false
        val a = tokens[hash(token)] ?: return false
        return a.clientId !in disabled
    }

    @Synchronized
    fun revokeClientLocally(clientId: String): Boolean {
        if (clientId !in clients) return false
        disabled.add(clientId)
        val review = activeReview
        if (review != null && pending[review.id]?.request?.clientId == clientId) activeReview = null
        pending.entries.removeAll { it.value.request.clientId == clientId }
        codes.entries.removeAll { it.value.request.clientId == clientId }
        tokens.entries.removeAll { it.value.clientId == clientId }
        return true
    }

    @Synchronized
    override fun close() {
        closed = true
        activeReview = null
        pending.clear()
        codes.clear()
        tokens.clear()
    }

    companion object {
        const val PROBE_SCOPE = "fds:probe"
        private val CLIENT = Regex("[A-Za-z0-9._-]{1,128}")
        private val SECRET = Regex("[A-Za-z0-9_-]{43}")
        private val VERIFIER = Regex("[A-Za-z0-9._~-]{43,128}")
    }
}
