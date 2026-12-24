package app.fds.relay

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LegacyRelaySessionTest {
    @Test fun resetDropsQueueAndLateDecisionAndReply() {
        val session = LegacyRelaySession()
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val writes = AtomicInteger()
        session.enqueue {
            entered.countDown()
            try { Thread.sleep(10000) } catch (_: InterruptedException) {}
            session.publish { writes.incrementAndGet() }
            done.countDown()
        }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            session.enqueue { writes.incrementAndGet() }
        } finally { session.revoke() }
        assertTrue(done.await(3, TimeUnit.SECONDS))
        session.enqueue { writes.incrementAndGet() }
        assertFalse(session.live())
        assertEquals(0, writes.get())
    }
}

class RelayAllowlistTest {
    private val none = emptySet<String>()
    private fun listOfRepos(vararg repo: String) = RelayAllowlist(repo.toSet(), none, none)

    @org.junit.Test fun emptyRepoIsNotWildcard() {
        assertNotNull(listOfRepos().problem())
        val apps = RelayAllowlist(none, setOf("org.example.one"), none)
        assertNull(apps.problem())
        assertNull(apps.checkoutFor("repos/project/main.kt"))
        assertNull(RelayAllowlist(none, none, setOf("Documents")).problem())
    }

    @org.junit.Test fun exactCheckoutOnly() {
        val scope = listOfRepos("alice/app", "bob/widgets")
        assertNull(scope.problem())
        assertEquals("alice/app", scope.checkoutFor("repos/app/src/a.kt"))
        assertEquals("bob/widgets", scope.checkoutFor("repos/widgets/main.py"))
        for (path in listOf("repos/app2/a.kt", "repos/app/../widgets/b.kt", "repos/app/.github/a.kt",
            "repos/app/.env", "repos/app/secrets.json", "repos/app/key.jks", "repos/app/a.kt ",
            "repos/app/credentials.txt", "repos/app/a\\b.kt", "files/test.kt"))
            assertNull(path, scope.checkoutFor(path))
    }

    @org.junit.Test fun rejectAliasAndDistribution() {
        assertNotNull(listOfRepos("a/test","b/Test").problem())
        for (name in listOf("sicufds/FDS-releases","a/b.git","a/../b","*","a/b/","a/b."))
            assertNotNull(name, listOfRepos(name).problem())
    }
}
