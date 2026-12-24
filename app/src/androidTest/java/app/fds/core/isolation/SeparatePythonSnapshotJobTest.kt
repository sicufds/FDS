package app.fds.core.isolation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalSnapshotBroker
import app.fds.relay.ResourceScope
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeparatePythonSnapshotJobTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val audience = "python-snapshot-test"
    private val grants = LocalGrantGate({ 1000L }, audience)
    private val broker = LocalSnapshotBroker(grants)
    private val keys = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun grant(id: String): String = requireNotNull(grants.approveLocally(
        LocalGrantGate.Grant(keys.public as ECPublicKey, setOf(LocalSnapshotBroker.PYTHON_DIGEST_TOOL), 1300,
            requireNotNull(ResourceScope.create(emptySet(), pythonDigestIds = setOf(id))))))

    private fun proof(grantId: String, id: String, seq: Long = 1): LocalGrantGate.Request {
        val p = LocalGrantGate.Request(grantId, seq, 1030, LocalSnapshotBroker.PYTHON_DIGEST_TOOL,
            LocalSnapshotBroker.arguments(id, 1, 2), byteArrayOf())
        return p.copy(signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(LocalGrantGate.signingBytes(audience, p))
            sign()
        })
    }

    @Test fun signedRangeIsProcessedBySeparatePythonApplication() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        try {
            val a = requireNotNull(broker.importLocally(byteArrayOf(11,22,33,44)))
            val b = requireNotNull(broker.importLocally(byteArrayOf(55,66,77,88)))
            val g = grant(a)
            val p = proof(g, a)
            val expected = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(22,33))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(expected, SeparatePythonSnapshotJob.digest(context, broker, p))
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, p))
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, proof(g,b,2)))
            val invalid = proof(g,a,2).also { it.signature[0] = 0 }
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, invalid))
            assertEquals(expected, SeparatePythonSnapshotJob.digest(context, broker, proof(g,a,2)))
        } finally { grants.closeLocally(); broker.close() }
    }

    @Test fun ordinaryReadPermissionDoesNotAuthorizeSeparatePythonRecipient() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        try {
            val a = requireNotNull(broker.importLocally(byteArrayOf(11,22,33)))
            val g = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
                keys.public as ECPublicKey, setOf(LocalSnapshotBroker.TOOL), 1300,
                requireNotNull(ResourceScope.create(emptySet(), setOf(a))))))
            val unsigned = LocalGrantGate.Request(g, 1, 1030, LocalSnapshotBroker.TOOL,
                LocalSnapshotBroker.arguments(a, 1, 2), byteArrayOf())
            val read = unsigned.copy(signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(LocalGrantGate.signingBytes(audience, unsigned))
                sign()
            })
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, read))
            assertNull(SeparatePythonSnapshotJob.digest(context, broker,
                read.copy(tool = LocalSnapshotBroker.PYTHON_DIGEST_TOOL)))
            assertArrayEquals(byteArrayOf(22,33), broker.read(read))
        } finally { grants.closeLocally(); broker.close() }
    }

    @Test fun revokedRemovedAndClosedResourcesNeverStartAuthorizedDataJob() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        try {
            val a = requireNotNull(broker.importLocally(byteArrayOf(1,2,3)))
            val b = requireNotNull(broker.importLocally(byteArrayOf(4,5,6)))
            val g = grant(a)
            val revoked = proof(g,a)
            assertTrue(grants.revokeLocally(g))
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, revoked))
            val other = grant(b)
            val removed = proof(other,b)
            assertTrue(broker.removeLocally(b))
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, removed))
            val c = requireNotNull(broker.importLocally(byteArrayOf(7,8,9)))
            val last = proof(grant(c),c)
            broker.close()
            assertNull(SeparatePythonSnapshotJob.digest(context, broker, last))
        } finally { grants.closeLocally(); broker.close() }
    }
}
