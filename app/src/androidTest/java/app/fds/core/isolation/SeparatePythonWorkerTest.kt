package app.fds.core.isolation

import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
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
class SeparatePythonWorkerTest {
    @get:Rule val service = ServiceTestRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val workerPackage = "app.fds.android.pythonworker"
    private val descriptor = "app.fds.securityworker.PYTHON_PROBE_V1"

    @Test fun separatePackageRuntimeWorksWithoutHostDataOrNetworkPermission() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        val pm = context.packageManager
        val info = pm.getPackageInfo(workerPackage, PackageManager.GET_PERMISSIONS)
        val worker = requireNotNull(info.applicationInfo)
        assertNotEquals(Process.myUid(), worker.uid)
        assertNull(info.sharedUserId)
        assertFalse(info.requestedPermissions.orEmpty().contains(android.Manifest.permission.INTERNET))
        assertEquals(PackageManager.PERMISSION_DENIED,
            pm.checkPermission(android.Manifest.permission.INTERNET, workerPackage))
        assertEquals(PackageManager.SIGNATURE_MATCH,
            pm.checkSignatures(Process.myUid(), worker.uid))

        val canary = File(context.filesDir, "fds-isolation-probe-canary")
        assertFalse(canary.exists())
        assertTrue(canary.createNewFile())
        try {
            canary.writeText("synthetic-separate-python-ci")
            val remote = service.bindService(Intent().setClassName(workerPackage,
                "app.fds.securityworker.PythonWorkerProbeService"))
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(descriptor)
                assertTrue(remote.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0))
                reply.readException()
                assertEquals(worker.uid, reply.readInt())
                assertEquals(0, reply.readInt()) // network permission
                assertEquals(0, reply.readInt()) // host canary
                assertEquals(1, reply.readInt()) // own runtime cache
                val result = reply.readString()
                assertEquals(0, reply.dataAvail())
                assertEquals("separate package Python compatibility", "RUNTIME_OK", result)
            } finally { data.recycle(); reply.recycle() }
            val extra = Parcel.obtain()
            val denied = Parcel.obtain()
            try {
                extra.writeInterfaceToken(descriptor)
                extra.writeString("synthetic unexpected argument")
                assertTrue(remote.transact(IBinder.FIRST_CALL_TRANSACTION, extra, denied, 0))
                try { denied.readException(); fail("unexpected payload accepted") }
                catch (_: SecurityException) { }
            } finally { extra.recycle(); denied.recycle() }
        } finally { canary.delete() }
    }
}
