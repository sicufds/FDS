package app.fds.relay

import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * Ephemeral, exact-object, read-only resource broker. Never resolves a path or URI.
 * The trusted local owner must obtain the bytes through explicit user selection.
 * No Agent/Relay entry point, persistent cache, write access or arbitrary file access.
 * A snapshot is an immutable copy, not a live view of a file.
 */
internal class LocalSnapshotBroker(private val grants: LocalGrantGate) : AutoCloseable {
    private val random = SecureRandom()
    private val snapshots = mutableMapOf<String, ByteArray>()
    private var total = 0
    private var closed = false

    @Synchronized
    fun importLocally(bytes: ByteArray): String? {
        if (closed || snapshots.size >= 16 || bytes.size !in 1..MAX_SNAPSHOT ||
            total + bytes.size > MAX_TOTAL) return null
        val id = ByteArray(32).also { random.nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (id in snapshots) return null
        snapshots[id] = bytes.copyOf()
        total += bytes.size
        return id
    }

    /** Local management only. Never return bytes, names or paths through inventory. */
    @Synchronized
    fun inventoryLocally(): Map<String, Int> =
        if (closed) emptyMap() else snapshots.mapValues { it.value.size }

    @Synchronized
    fun removeLocally(id: String): Boolean {
        val bytes = snapshots.remove(id) ?: return false
        total -= bytes.size
        bytes.fill(0)
        return true
    }

    /**
     * Fixed binary signed argument format: 64 ASCII lowercase hex characters,
     * 32-bit big-endian offset, 32-bit big-endian length. Exactly 72 bytes.
     * Each read requires a fresh proof and current exact resource authorization.
     * Returned bytes cannot be recalled after delivery.
     */
    @Synchronized
    fun read(request: LocalGrantGate.Request): ByteArray? = readForPurpose(request, TOOL)

    @Synchronized
    internal fun readForPythonDigest(request: LocalGrantGate.Request): ByteArray? =
        readForPurpose(request, PYTHON_DIGEST_TOOL)

    private fun allows(request: LocalGrantGate.Request, id: String, purpose: String): Boolean =
        when (purpose) {
            TOOL -> grants.allowsSnapshot(request.grantId, request.expiresAt, id)
            PYTHON_DIGEST_TOOL -> grants.allowsPythonDigest(request.grantId, request.expiresAt, id)
            else -> false
        }

    private fun readForPurpose(request: LocalGrantGate.Request, purpose: String): ByteArray? {
        if (closed || request.tool != purpose || request.argumentBytes.size != 72) return null
        val verified = grants.verifyAndConsume(request) ?: return null
        val id = String(verified, 0, 64, Charsets.US_ASCII)
        if (!ID.matches(id)) return null
        val fields = ByteBuffer.wrap(verified, 64, 8)
        val offset = fields.int
        val count = fields.int
        if (offset < 0 || count !in 1..MAX_READ) return null
        if (!allows(request, id, purpose)) return null
        val source = snapshots[id] ?: return null
        if (offset >= source.size || count > source.size - offset) return null
        val result = source.copyOfRange(offset, offset + count)
        // Recheck immediately before returning to the trusted caller.
        if (!allows(request, id, purpose)) {
            result.fill(0)
            return null
        }
        return result
    }

    /** Trusted delivery boundary only; this does not verify a new request or return bytes. */
    @Synchronized
    internal fun deliveryAllowed(request: LocalGrantGate.Request): Boolean =
        deliveryForPurpose(request, TOOL)

    @Synchronized
    internal fun pythonDigestDeliveryAllowed(request: LocalGrantGate.Request): Boolean =
        deliveryForPurpose(request, PYTHON_DIGEST_TOOL)

    private fun deliveryForPurpose(request: LocalGrantGate.Request, purpose: String): Boolean {
        if (closed || request.tool != purpose || request.argumentBytes.size != 72) return false
        val id = String(request.argumentBytes, 0, 64, Charsets.US_ASCII)
        return ID.matches(id) && id in snapshots && allows(request, id, purpose)
    }

    @Synchronized
    override fun close() {
        closed = true
        snapshots.values.forEach { it.fill(0) }
        snapshots.clear()
        total = 0
    }

    companion object {
        const val TOOL = "snapshot.read"
        // Binds the operation AND the specific experimental recipient application.
        const val PYTHON_DIGEST_TOOL = "snapshot.digest.python-test"
        private val ID = Regex("[a-f0-9]{64}")
        private const val MAX_SNAPSHOT = 262144
        private const val MAX_TOTAL = 1048576
        private const val MAX_READ = 16384

        internal fun arguments(id: String, offset: Int, count: Int): ByteArray {
            require(ID.matches(id) && offset >= 0 && count in 1..MAX_READ)
            return ByteBuffer.allocate(72).put(id.toByteArray(Charsets.US_ASCII))
                .putInt(offset).putInt(count).array()
        }
    }
}
