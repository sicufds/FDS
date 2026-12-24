package app.fds.relay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalClientHistoryTest {
    @Test fun historyPersistsButNeverCarriesAuthority() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("fds-history-test-", ".txt", ctx.cacheDir)
        try {
            val a = "a".repeat(64)
            val b = "b".repeat(64)
            val h = LocalClientHistory.forTest(file)
            assertTrue(h.rememberLocally(b))
            assertTrue(h.rememberLocally(a))
            assertFalse(h.rememberLocally("*"))
            assertEquals(setOf(a, b), LocalClientHistory.forTest(file).listLocally())
            assertEquals("$a\n$b\n", file.readText())
            val grants = LocalGrantGate({ 1000L }, "test")
            assertFalse(grants.isLive(a, "screen.read", 1030))
            assertTrue(grants.listLocally().isEmpty())
            assertTrue(h.forgetLocally(a))
            assertEquals(setOf(b), LocalClientHistory.forTest(file).listLocally())
            assertTrue(h.clearLocally())
            assertTrue(h.listLocally()!!.isEmpty())
        } finally { file.delete() }
    }

    @Test fun malformedOrOversizedHistoryRequiresExplicitClear() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("fds-history-test-", ".txt", ctx.cacheDir)
        try {
            val h = LocalClientHistory.forTest(file)
            file.writeText("a".repeat(9000))
            assertNull(h.listLocally())
            assertFalse(h.rememberLocally("a".repeat(64)))
            file.writeText("a".repeat(64))
            assertNull(h.listLocally())
            assertTrue(h.clearLocally())
            assertEquals(emptySet<String>(), h.listLocally())
        } finally { file.delete() }
    }
}
