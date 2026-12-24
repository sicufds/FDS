package app.fds.core.isolation

import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ServiceTestRule
import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalSnapshotBroker
import app.fds.relay.ResourceScope
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotReadEndpointTest {
    @get:Rule val service = ServiceTestRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val audience = "snapshot-ipc-test"
    private val grants = LocalGrantGate({ 1000L }, audience)
    private val broker = LocalSnapshotBroker(grants)
    private val keys = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun worker(): IBinder {
        assertEquals("app.fds.android.securitytest", context.packageName)
        return service.bindService(Intent(context, IsolationProbeService::class.java))
    }

    private fun grant(id: String): String = requireNotNull(grants.approveLocally(
        LocalGrantGate.Grant(keys.public as ECPublicKey, setOf("snapshot.read"), 1300,
            requireNotNull(ResourceScope.create(emptySet(), setOf(id))))))

    private fun proof(grantId: String, id: String, seq: Long = 1): LocalGrantGate.Request {
        val p = LocalGrantGate.Request(grantId, seq, 1030, "snapshot.read",
            LocalSnapshotBroker.arguments(id, 1, 2), byteArrayOf())
        return p.copy(signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(LocalGrantGate.signingBytes(audience, p))
            sign()
        })
    }

    private fun digest(worker: IBinder, endpoint: IBinder): ByteArray? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(IsolationProbeService.DESCRIPTOR)
            data.writeStrongBinder(endpoint)
            assertTrue(worker.transact(IsolationProbeService.SNAPSHOT_DIGEST, data, reply, 0))
            reply.readException()
            val status = reply.readInt()
            val value = if (status == 1) reply.createByteArray() else {
                assertEquals(0, status)
                null
            }
            assertEquals(0, reply.dataAvail())
            value
        } finally { data.recycle(); reply.recycle() }
    }

    private fun direct(endpoint: IBinder, extra: Boolean): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SnapshotReadEndpoint.DESCRIPTOR)
            if (extra) data.writeInt(5)
            assertTrue(endpoint.transact(SnapshotReadEndpoint.READ, data, reply, 0))
            reply.readException()
            val status = reply.readInt()
            assertEquals(0, reply.dataAvail())
            status == 1
        } finally { data.recycle(); reply.recycle() }
    }

    @Test fun exactSignedBytesCrossIsolatedBoundaryOnce() {
        val w = worker()
        try {
            val id = requireNotNull(broker.importLocally(byteArrayOf(11,22,33,44)))
            val g = grant(id)
            val p = proof(g, id)
            val endpoint = requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, p))
            endpoint.use {
                // A caller modifying its original arrays cannot change the bound request.
                p.argumentBytes.fill(0)
                p.signature.fill(0)
                assertFalse(direct(it, false))
                try {
                    direct(it, true)
                    fail("unexpected payload accepted")
                } catch (_: SecurityException) { }
                assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(byteArrayOf(22,33)),
                    digest(w, it))
                assertNull(digest(w, it))
            }
            // Even another endpoint cannot reuse the consumed client signature.
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(g,id))).use {
                assertNull(digest(w, it))
            }
        } finally { broker.close(); grants.closeLocally() }
    }

    @Test fun wrongResourceBadSignatureRevocationAndRemovalDenyDelivery() {
        val w = worker()
        try {
            val a = requireNotNull(broker.importLocally(byteArrayOf(1,2,3)))
            val b = requireNotNull(broker.importLocally(byteArrayOf(4,5,6)))
            val g = grant(a)
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(g,b))).use {
                assertNull(digest(w, it))
            }
            val bad = proof(g,a,2).also { it.signature[0] = 0 }
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, bad)).use {
                assertNull(digest(w, it))
            }
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(g,a,2))).use {
                assertNotNull(digest(w, it))
            }
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(g,a,3))).use {
                assertTrue(grants.revokeLocally(g))
                assertNull(digest(w, it))
            }
            val other = grant(b)
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(other,b))).use {
                assertTrue(broker.removeLocally(b))
                assertNull(digest(w, it))
            }
        } finally { broker.close(); grants.closeLocally() }
    }

    @Test fun explicitCloseAndDomainCloseDenyDelivery() {
        val w = worker()
        try {
            val a = requireNotNull(broker.importLocally(byteArrayOf(1,2,3)))
            val g = grant(a)
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(g,a))).use {
                it.close()
                assertNull(digest(w, it))
            }
            requireNotNull(ProbeWorkerEnrollment.openSnapshot(context, w, broker, proof(g,a))).use {
                broker.close()
                assertNull(digest(w, it))
            }
        } finally { broker.close(); grants.closeLocally() }
    }
}
