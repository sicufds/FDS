package app.fds

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.kernel.fs.*
import app.fds.update.JournalScan
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneDirectDeviceTest {
    @Test fun atomicSwapAndVerifiedRestoreOnEmulatedStorage() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        val name = "swap-" + UUID.randomUUID()
        val root = File(checkNotNull(ctx.externalCacheDir), name).canonicalFile
        val privateRoot = File(ctx.cacheDir, name)
        try {
            val dir = File(privateRoot, "fstx").apply { check(mkdirs()) }
            val store = UndoStore(File(privateRoot, "undo"))
            val f = File(root, "Docs/a.txt")
            check(f.parentFile!!.mkdirs())
            f.writeText("one")
            fun swap(text: String, restore: Boolean) {
                val tx = PhoneSwap("phone:test:key", "Docs/a.txt",
                    PhoneSwap.hash(PhoneSwap.read(f)), restore, text.toByteArray())
                FsTx.replacePhone(tx, tx.fingerprint, root, dir, store) { f }
                assertEquals(text, f.readText())
                assertFalse(JournalScan.anyUnknown(dir))
            }
            swap("two", false)
            swap("three", false)
            assertEquals(3L, store.usedBytes())
            swap("one", true)
            assertTrue(store.tasks().single().undone)
        } finally {
            root.deleteRecursively()
            privateRoot.deleteRecursively()
        }
    }
}
