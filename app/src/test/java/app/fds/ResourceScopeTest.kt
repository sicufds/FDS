package app.fds

import app.fds.relay.ResourceScope
import app.fds.core.execution.ScopedResourceContext as C
import org.junit.Assert.*
import org.junit.Test

class ResourceScopeTest {
    private val a = "com.example.a"
    private val b = "com.example.b"

    @Test fun exactResourceAndNarrowing() {
        val original = mutableSetOf(a, b)
        val scope = requireNotNull(ResourceScope.create(original))
        original.clear()
        assertTrue(scope.allowsScreen(a))
        assertFalse(scope.allowsScreen("com.example"))
        assertFalse(scope.allowsScreen("$a.extra"))
        assertFalse(ResourceScope.none().allowsScreen(a))
        val child = requireNotNull(scope.narrow(setOf(b)))
        assertTrue(child.allowsScreen(b))
        assertFalse(child.allowsScreen(a))
        assertNull(child.narrow(setOf(a, b)))
        assertNotNull(scope.narrow(emptySet()))
        assertNull(ResourceScope.create(setOf("*")))
        assertNull(ResourceScope.create(setOf("com.example.*")))
    }

    @Test fun contextDeniesMissingPolicyAndRevokedResource() {
        assertFalse(C.active())
        assertFalse(C.allowsScreen(a))
        C.withScope(null) { assertTrue(C.active()); assertFalse(C.allowsScreen(a)) }
        val scope = requireNotNull(ResourceScope.create(setOf(a)))
        var live = true
        C.withScope({ live && scope.allowsScreen(it) }) {
            assertTrue(C.allowsScreen(a))
            assertFalse(C.allowsScreen(b))
            live = false
            assertFalse(C.allowsScreen(a))
            assertTrue(runCatching { C.withScope({ true }) {} }.isFailure)
        }
        assertFalse(C.active())
    }

    @Test fun contextClearsAfterErrorAndDoesNotInherit() {
        assertTrue(runCatching { C.withScope({ true }) { error("test") } }.isFailure)
        assertFalse(C.active())
        C.withScope({ error("test") }) { assertFalse(C.allowsScreen(a)) }
        C.withScope({ true }) {
            val childActive = java.util.concurrent.atomic.AtomicBoolean(true)
            val child = Thread { childActive.set(C.active()) }
            child.start()
            child.join()
            assertFalse(childActive.get())
        }
        assertFalse(C.active())
    }
}

class RelayFolderContextTest {
    @Test fun folderScopeIsWorkerLocalAndClearedOnExit() {
        assertNull(C.relayFolders())
        C.withScope(null, setOf("Documents")) {
            assertEquals(setOf("Documents"), C.relayFolders())
            assertFalse(C.allowsScreen("com.example.one"))
            val child = java.util.concurrent.FutureTask<Set<String>?> { C.relayFolders() }
            Thread(child).start()
            assertNull(child.get())
        }
        assertNull(C.relayFolders())
    }
}
