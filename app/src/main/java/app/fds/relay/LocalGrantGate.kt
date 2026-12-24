package app.fds.relay

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.security.AlgorithmParameters
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec

/**
 * Device-local proof policy, independent of transport. No execution or UI entry points.
 * Callers must supply the actual tool and exact argument bytes used for execution.
 * All grant mutations must originate in trusted local UI, never in an agent tool.
 */
internal class LocalGrantGate(
    private val nowSeconds: () -> Long,
    private val audience: String,
    private val maxGrants: Int = 128
) {
    internal data class Grant(
        val clientKey: ECPublicKey,
        val tools: Set<String>,
        val expiresAt: Long,
        val resources: ResourceScope = ResourceScope.none()
    )
    internal data class Request(
        val grantId: String,
        val sequence: Long,
        val expiresAt: Long,
        val tool: String,
        val argumentBytes: ByteArray,
        val signature: ByteArray
    )
    private data class State(val grant: Grant, val parentId: String? = null, val depth: Int = 0, var lastSequence: Long = 0)
    private val grants = mutableMapOf<String, State>()
    private val random = SecureRandom()
    private var lastTime = 0L
    private var clockFailed = false
    private fun checkedNow(): Long? {
        if (clockFailed) return null
        val now = try { nowSeconds() } catch (_: Exception) { -1L }
        if (now < lastTime || now < 0 || now > Long.MAX_VALUE / 2) {
            clockFailed = true
            grants.clear()
            return null
        }
        lastTime = now
        return now
    }

    /** Local management view only; never expose through Agent or Relay tools. */
    internal data class GrantView(
        val id: String, val parentId: String?, val fingerprint: String,
        val tools: Set<String>, val packages: Set<String>, val expiresAt: Long,
        val snapshotIds: Set<String>, val pythonDigestIds: Set<String>
    )
    @Synchronized
    internal fun listLocally(): List<GrantView> {
        val now = checkedNow() ?: return emptyList()
        return grants.entries.filter { chainLive(it.key, now) }.map { (id, state) ->
            val g = state.grant
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(g.clientKey.encoded)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            GrantView(id, state.parentId, fingerprint, g.tools.toSet(),
                g.resources.screenPackages(), g.expiresAt, g.resources.snapshotIds(),
                g.resources.pythonDigestIds())
        }
    }

    @Synchronized
    internal fun revokeAllLocally() { grants.clear() }

    /** Emergency stop: this instance can never mint or accept another grant. */
    @Synchronized
    internal fun closeLocally() {
        clockFailed = true
        grants.clear()
    }
    private val p256 = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1"))
        getParameterSpec(ECParameterSpec::class.java)
    }
    private fun isP256(key: ECPublicKey): Boolean = key.params.let {
        it.curve == p256.curve && it.generator == p256.generator &&
            it.order == p256.order && it.cofactor == p256.cofactor
    }

    // Volatile prototype: process restart revokes all grants. No automatic restore.
    @Synchronized
    internal fun approveLocally(grant: Grant): String? = mint(grant, null, 0)

    /**
     * Trusted local UI only. This is explicit delegation, not an Agent API.
     * The UI must independently authenticate the child's public key.
     */
    @Synchronized
    internal fun approveChildLocally(parentId: String, grant: Grant): String? {
        val parent = grants[parentId] ?: return null
        val now = checkedNow() ?: return null
        if (!chainLive(parentId, now) || parent.depth >= MAX_DEPTH) return null
        val tools = grant.tools.toSet()
        if (!parent.grant.tools.containsAll(tools) ||
            grant.expiresAt > parent.grant.expiresAt ||
            parent.grant.resources.narrow(grant.resources.screenPackages(),
                grant.resources.snapshotIds(), grant.resources.pythonDigestIds()) == null) return null
        return mint(grant.copy(tools = tools), parentId, parent.depth + 1)
    }

    private fun chainLive(id: String, now: Long): Boolean {
        var next: String? = id
        var hops = 0
        while (next != null) {
            if (++hops > MAX_DEPTH + 1) return false
            val state = grants[next] ?: return false
            if (state.grant.expiresAt <= now) return false
            next = state.parentId
        }
        return true
    }

    private fun mint(grant: Grant, parentId: String?, depth: Int): String? {
        val now = checkedNow() ?: return null
        val stale = grants.keys.filter { !chainLive(it, now) }
        stale.forEach { grants.remove(it) }
        if (parentId != null && !chainLive(parentId, now)) return null
        if (grants.size >= maxGrants || grant.expiresAt <= now ||
            grant.expiresAt - now > MAX_GRANT_SECONDS || grant.tools.isEmpty() ||
            grant.tools.size > 256 || grant.tools.any { !TOOL.matches(it) } ||
            !isP256(grant.clientKey) ||
            (grant.resources.snapshotIds().isNotEmpty() && LocalSnapshotBroker.TOOL !in grant.tools) ||
            (grant.resources.pythonDigestIds().isNotEmpty() && LocalSnapshotBroker.PYTHON_DIGEST_TOOL !in grant.tools) ||
            (grant.resources.screenPackages().isNotEmpty() && "screen.read" !in grant.tools)) return null
        // IDs are minted here, not accepted from Relay or restored after restart.
        val id = ByteArray(32).also { random.nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (grants.containsKey(id)) return null
        grants[id] = State(grant.copy(tools = grant.tools.toSet()), parentId, depth)
        return id
    }

    @Synchronized
    internal fun revokeLocally(id: String): Boolean {
        if (grants.remove(id) == null) return false
        // Determine the entire invalid subtree before removing any remaining entries.
        val now = checkedNow() ?: return true
        val invalid = grants.keys.filter { !chainLive(it, now) }
        invalid.forEach { grants.remove(it) }
        return true
    }

    /** Must be called at execution boundary, not when a request enters a queue. */
    @Synchronized
    internal fun verifyAndConsume(request: Request): ByteArray? {
        if (!ID.matches(request.grantId) || request.argumentBytes.size > MAX_ARGS ||
            request.signature.size !in 8..80) return null
        val snapshot = request.copy(argumentBytes = request.argumentBytes.copyOf(),
            signature = request.signature.copyOf())
        val state = grants[snapshot.grantId] ?: return null
        val now = checkedNow() ?: return null
        if (!chainLive(snapshot.grantId, now) || request.expiresAt <= now ||
            request.expiresAt - now > MAX_REQUEST_SECONDS ||
            request.expiresAt > state.grant.expiresAt ||
            request.sequence <= state.lastSequence ||
            request.tool !in state.grant.tools) return null
        val valid = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(state.grant.clientKey)
                update(signingBytes(audience, snapshot))
                verify(snapshot.signature)
            }
        } catch (_: Exception) { false }
        if (!valid) return null
        state.lastSequence = snapshot.sequence
        // Execute only the verified snapshot; never re-read caller-owned bytes.
        return snapshot.argumentBytes
    }

    /** Recheck a consumed proof before approval and actual execution; never restores a grant. */
    @Synchronized
    internal fun isLive(grantId: String, tool: String, requestExpiresAt: Long): Boolean {
        val state = grants[grantId] ?: return false
        val now = checkedNow() ?: return false
        return chainLive(grantId, now) && requestExpiresAt > now &&
            requestExpiresAt <= state.grant.expiresAt && tool in state.grant.tools
    }

    /** Local provisioning only: an explicit probe grant supplies the peer pin. */
    @Synchronized
    internal fun tlsProbePeerPin(grantId: String): String? {
        val now = checkedNow() ?: return null
        val g = grants[grantId]?.grant ?: return null
        if (!chainLive(grantId, now) || "fds.probe" !in g.tools) return null
        return MessageDigest.getInstance("SHA-256").digest(g.clientKey.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    @Synchronized
    internal fun allowsSnapshot(grantId: String, requestExpiresAt: Long, id: String): Boolean {
        val state = grants[grantId] ?: return false
        return isLive(grantId, "snapshot.read", requestExpiresAt) &&
            state.grant.resources.allowsSnapshot(id)
    }

    @Synchronized
    internal fun allowsPythonDigest(grantId: String, requestExpiresAt: Long, id: String): Boolean {
        val state = grants[grantId] ?: return false
        return isLive(grantId, LocalSnapshotBroker.PYTHON_DIGEST_TOOL, requestExpiresAt) &&
            state.grant.resources.allowsPythonDigest(id)
    }

    @Synchronized
    internal fun allowsScreen(grantId: String, requestExpiresAt: Long, packageName: String): Boolean {
        val state = grants[grantId] ?: return false
        return isLive(grantId, "screen.read", requestExpiresAt) &&
            state.grant.resources.allowsScreen(packageName)
    }

    companion object {
        private const val MAX_DEPTH = 4
        private val ID = Regex("[A-Za-z0-9_-]{22,128}")
        private val TOOL = Regex("[A-Za-z0-9_.-]{1,128}")
        private const val MAX_GRANT_SECONDS = 86400L
        private const val MAX_REQUEST_SECONDS = 60L
        private const val MAX_ARGS = 262144

        // Fixed order, length-prefixed UTF-8 fields; no JSON canonicalization ambiguity.
        // ECDSA signatures are ASN.1 DER, not JOSE raw R||S.
        internal fun signingBytes(audience: String, request: Request): ByteArray {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                fun field(value: ByteArray) { out.writeInt(value.size); out.write(value) }
                fun text(value: String) = field(value.toByteArray(Charsets.UTF_8))
                text("FDS-CLIENT-REQUEST-v1")
                text(audience)
                text(request.grantId)
                out.writeLong(request.sequence)
                out.writeLong(request.expiresAt)
                text(request.tool)
                field(MessageDigest.getInstance("SHA-256").digest(request.argumentBytes))
            }
            return buffer.toByteArray()
        }
    }
}
