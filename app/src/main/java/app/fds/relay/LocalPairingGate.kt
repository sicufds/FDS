package app.fds.relay

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * In-memory pairing prototype for clients that can sign FDS requests.
 * All approval/revocation calls must originate in trusted device UI.
 * The client fingerprint must be obtained independently of the untrusted Relay.
 */
internal class LocalPairingGate(
    private val nowSeconds: () -> Long,
    private val audience: String,
    private val grants: LocalGrantGate
) {
    internal data class Challenge(
        val id: String, val clientFingerprint: String, val tools: Set<String>,
        val expiresAt: Long, val grantExpiresAt: Long,
        val resources: ResourceScope,
        val parentGrantId: String? = null
    )
    private data class Pending(val challenge: Challenge, val key: ECPublicKey, var proved: Boolean = false)
    private val pending = mutableMapOf<String, Pending>()
    internal class ReviewTicket
    private data class Review(val ticket: ReviewTicket, val challengeId: String,
        val digest: ByteArray, val expiresAt: Long)
    private var review: Review? = null
    private val random = SecureRandom()
    private var lastTime = 0L
    private var clockFailed = false
    private fun checkedNow(): Long? {
        if (clockFailed) return null
        val now = try { nowSeconds() } catch (_: Exception) { -1L }
        if (now < lastTime || now < 0 || now > Long.MAX_VALUE / 2) {
            clockFailed = true
            pending.clear()
            review = null
            return null
        }
        lastTime = now
        return now
    }

    /** For a trusted local UI, not an Agent-facing endpoint. */
    @Synchronized
    fun provedLocally(): List<Challenge> {
        val now = checkedNow() ?: return emptyList()
        return pending.values.filter { it.proved && it.challenge.expiresAt > now &&
            it.challenge.grantExpiresAt > now }.map { it.challenge.copy(tools = it.challenge.tools.toSet()) }
    }

    @Synchronized
    fun cancelAllLocally() { pending.clear(); review = null }

    @Synchronized
    fun closeLocally() {
        clockFailed = true
        pending.clear()
        review = null
    }
    private val p256 = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1"))
        getParameterSpec(ECParameterSpec::class.java)
    }

    @Synchronized
    fun begin(publicKeyDer: ByteArray, tools: Set<String>, grantSeconds: Long,
              screenPackages: Set<String> = emptySet(), parentGrantId: String? = null,
              snapshotIds: Set<String> = emptySet(),
               pythonDigestIds: Set<String> = emptySet()): Challenge? {
        if (parentGrantId != null && !Regex("[a-f0-9]{64}").matches(parentGrantId)) return null
        val resources = ResourceScope.create(screenPackages, snapshotIds, pythonDigestIds) ?: return null
        if (resources.snapshotIds().isNotEmpty() && LocalSnapshotBroker.TOOL !in tools) return null
        if (resources.pythonDigestIds().isNotEmpty() && LocalSnapshotBroker.PYTHON_DIGEST_TOOL !in tools) return null
        if (resources.screenPackages().isNotEmpty() && "screen.read" !in tools) return null
        val now = checkedNow() ?: return null
        pending.entries.removeAll { it.value.challenge.expiresAt <= now }
        if (pending.size >= 16 || publicKeyDer.size !in 64..160 ||
            grantSeconds !in 1..86400 || tools.isEmpty() || tools.size > 256 ||
            tools.any { !Regex("[A-Za-z0-9_.-]{1,128}").matches(it) }) return null
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKeyDer.copyOf())) as ECPublicKey
        } catch (_: Exception) { return null }
        val params = key.params
        if (params.curve != p256.curve || params.generator != p256.generator ||
            params.order != p256.order || params.cofactor != p256.cofactor) return null
        val id = hex(ByteArray(32).also { random.nextBytes(it) })
        if (id in pending) return null
        val c = Challenge(id, hex(MessageDigest.getInstance("SHA-256").digest(key.encoded)),
            tools.toSet(), now + 120, now + grantSeconds, resources, parentGrantId)
        pending[id] = Pending(c, key)
        return c.copy(tools = c.tools.toSet())
    }

    @Synchronized
    fun prove(id: String, signature: ByteArray): Boolean {
        val p = pending[id] ?: return false
        val now = checkedNow() ?: return false
        if (p.proved || p.challenge.expiresAt <= now ||
            p.challenge.grantExpiresAt <= now || signature.size !in 8..80) return false
        val valid = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(p.key)
                update(signingBytes(audience, p.challenge))
                verify(signature.copyOf())
            }
        } catch (_: Exception) { false }
        if (valid) p.proved = true
        return valid
    }

    private fun digest(c: Challenge): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(signingBytes(audience, c))

    /**
     * Trusted local UI only. Bind the EXACT displayed review to a single-use ticket.
     * The fingerprint must come from an independent channel, not the Relay.
     * Creating a ticket does not authenticate the user or create any grant.
     */
    @Synchronized
    fun prepareReviewLocally(displayed: Challenge, independentlyVerifiedFingerprint: String,
                             expectedParentGrantId: String? = null): ReviewTicket? {
        val now = checkedNow() ?: return null
        val old = review
        if (old != null) {
            if (old.expiresAt > now) return null
            pending.remove(old.challengeId)
            review = null
        }
        val p = pending[displayed.id] ?: return null
        val c = p.challenge
        if (!p.proved || c.expiresAt <= now || c.grantExpiresAt <= now ||
            c.clientFingerprint != independentlyVerifiedFingerprint ||
            c.parentGrantId != expectedParentGrantId ||
            !MessageDigest.isEqual(digest(c), digest(displayed))) {
            pending.remove(displayed.id)
            return null
        }
        return ReviewTicket().also {
            review = Review(it, c.id, digest(c), minOf(now + 60, c.expiresAt, c.grantExpiresAt))
        }
    }

    /**
     * Must be invoked ONLY from a successful system-authentication callback for
     * this exact ticket. This is a state-machine primitive, not an OS auth proof.
     * LocalSecurityActivity binds it to a specific OS callback; no network entry exists.
     */
    @Synchronized
    fun completeAfterSystemAuthenticationLocally(ticket: ReviewTicket): String? {
        val r = review ?: return null
        if (r.ticket !== ticket) return null
        review = null
        val p = pending.remove(r.challengeId) ?: return null
        val now = checkedNow() ?: return null
        val c = p.challenge
        if (!p.proved || r.expiresAt <= now || c.expiresAt <= now ||
            c.grantExpiresAt <= now || !MessageDigest.isEqual(r.digest, digest(c))) return null
        val grant = LocalGrantGate.Grant(p.key, c.tools, c.grantExpiresAt, c.resources)
        val parent = c.parentGrantId
        return if (parent == null) grants.approveLocally(grant)
            else grants.approveChildLocally(parent, grant)
    }

    @Synchronized
    fun cancelReviewLocally(ticket: ReviewTicket) {
        val r = review ?: return
        if (r.ticket !== ticket) return
        review = null
        pending.remove(r.challengeId)
    }

    @Synchronized
    fun denyLocally(id: String): Boolean {
        if (review?.challengeId == id) review = null
        return pending.remove(id) != null
    }

    companion object {
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

        internal fun signingBytes(audience: String, challenge: Challenge): ByteArray {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                fun text(s: String) {
                    val bytes = s.toByteArray(Charsets.UTF_8)
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                text("FDS-PAIRING-v5")
                text(audience)
                text(challenge.id)
                text(challenge.clientFingerprint)
                out.writeLong(challenge.expiresAt)
                out.writeLong(challenge.grantExpiresAt)
                out.writeInt(challenge.tools.size)
                challenge.tools.sorted().forEach { text(it) }
                val packages = challenge.resources.screenPackages().sorted()
                out.writeInt(packages.size)
                packages.forEach { text(it) }
                text(challenge.parentGrantId ?: "")
                val snapshots = challenge.resources.snapshotIds().sorted()
                out.writeInt(snapshots.size)
                snapshots.forEach { text(it) }
                val pythonDigests = challenge.resources.pythonDigestIds().sorted()
                out.writeInt(pythonDigests.size)
                pythonDigests.forEach { text(it) }
            }
            return buffer.toByteArray()
        }
    }
}
