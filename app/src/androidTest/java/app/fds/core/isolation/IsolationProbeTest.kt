package app.fds.core.isolation

import android.content.Intent
import android.os.Parcel
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ServiceTestRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IsolationProbeTest {
    @get:Rule val service = ServiceTestRule()

    @Test fun rejectsUnexpectedIpcPayload() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val remote = service.bindService(Intent(ctx, IsolationProbeService::class.java))
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("app.fds.core.isolation.PROBE_V1")
            data.writeInt(123)
            assertTrue(remote.transact(android.os.IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
            try {
                reply.readException()
                fail("unexpected payload accepted")
            } catch (_: SecurityException) { }
        } finally { data.recycle(); reply.recycle() }
    }

    @Test fun rejectsFileDescriptorPayload() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val remote = service.bindService(Intent(ctx, IsolationProbeService::class.java))
        val pipe = android.os.ParcelFileDescriptor.createPipe()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(IsolationProbeService.DESCRIPTOR)
            pipe[0].writeToParcel(data, 0)
            assertTrue("synchronous IPC must return a structured refusal",
                remote.transact(IsolationProbeService.PROBE, data, reply, 0))
            try {
                reply.readException()
                fail("file descriptor accepted")
            } catch (_: SecurityException) { }
        } finally {
            data.recycle()
            reply.recycle()
            pipe.forEach { it.close() }
        }
    }

    @Test fun enrollmentRejectsHostEvenWithCorrectChallenge() {
        val challenge = ProbeEnrollmentChallenge()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ProbeEnrollmentChallenge.DESCRIPTOR)
            challenge.writeChallenge(data)
            assertTrue(challenge.transact(ProbeEnrollmentChallenge.CHECK, data, reply, 0))
            reply.readException()
            assertEquals(0, reply.readInt())
            assertNull(challenge.takeUid())
        } finally { challenge.close(); data.recycle(); reply.recycle() }
    }

    @Test fun enrollmentRejectsReplayAndWrongChallenge() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val remote = service.bindService(Intent(ctx, IsolationProbeService::class.java))
        fun send(challenge: ProbeEnrollmentChallenge, correct: Boolean): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(IsolationProbeService.DESCRIPTOR)
                data.writeStrongBinder(challenge)
                if (correct) challenge.writeChallenge(data)
                else {
                    val wrong = Parcel.obtain()
                    try {
                        challenge.writeChallenge(wrong)
                        wrong.setDataPosition(0)
                        data.writeLong(wrong.readLong() xor 1L)
                        data.writeLong(wrong.readLong())
                    } finally { wrong.recycle() }
                }
                assertTrue(remote.transact(IsolationProbeService.ENROLL, data, reply, 0))
                reply.readException()
                reply.readInt() == 1
            } finally { data.recycle(); reply.recycle() }
        }
        val invalid = ProbeEnrollmentChallenge()
        try {
            assertFalse(send(invalid, false))
            assertFalse(send(invalid, true))
            assertNull(invalid.takeUid())
        } finally { invalid.close() }
        val replay = ProbeEnrollmentChallenge()
        try {
            assertTrue(send(replay, true))
            assertFalse(send(replay, true))
            assertNull(replay.takeUid())
        } finally { replay.close() }
        val one = ProbeEnrollmentChallenge()
        try {
            assertTrue(send(one, true))
            val uid = requireNotNull(one.takeUid())
            assertNotEquals(Process.myUid(), uid)
            assertNull(one.takeUid())
            assertFalse(send(one, true))
        } finally { one.close() }
    }

    @Test fun brokerAcceptsOnlyWorkerAndRejectsReplayAndClosedSession() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val remote = service.bindService(Intent(ctx, IsolationProbeService::class.java))
        val broker = requireNotNull(ProbeWorkerEnrollment.open(remote)) {
            "kernel UID enrollment failed"
        }
        fun check(sequence: Long, viaWorker: Boolean): Boolean {
            val input = Parcel.obtain()
            val output = Parcel.obtain()
            return try {
                if (viaWorker) {
                    input.writeInterfaceToken("app.fds.core.isolation.PROBE_V1")
                    input.writeStrongBinder(broker)
                    input.writeLong(sequence)
                    assertTrue(remote.transact(android.os.IBinder.FIRST_CALL_TRANSACTION + 1, input, output, 0))
                } else {
                    input.writeInterfaceToken(ProbeBrokerEndpoint.DESCRIPTOR)
                    input.writeLong(sequence)
                    assertTrue(broker.transact(ProbeBrokerEndpoint.CHECK, input, output, 0))
                }
                output.readException()
                output.readInt() == 1
            } finally { input.recycle(); output.recycle() }
        }
        try {
            assertFalse(check(1, false))
            assertTrue(check(1, true))
            assertFalse(check(1, true))
            assertTrue(check(2, true))
            broker.close()
            assertFalse(check(3, true))
        } finally { broker.close() }
    }

    @Test fun isolatedUidHasNoNetworkPermissionOrPrivateCanaryAccess() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val canary = File(ctx.filesDir, "fds-isolation-probe-canary")
        assertTrue("test refuses to overwrite an existing file", canary.createNewFile())
        try {
            canary.writeText("synthetic-test-only")
            assertEquals("synthetic-test-only", canary.readText())
            val remote = service.bindService(Intent(ctx, IsolationProbeService::class.java))
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken("app.fds.core.isolation.PROBE_V1")
                assertTrue(remote.transact(android.os.IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
                reply.readException()
                assertNotEquals(Process.myUid(), reply.readInt())
                assertEquals(0, reply.readInt()) // isolated process INTERNET permission
                assertEquals(0, reply.readInt()) // private canary access
                assertEquals(0, reply.dataAvail())
            } finally { data.recycle(); reply.recycle() }
        } finally { canary.delete() }
    }
}
