package app.fds.core

import app.fds.core.kernel.grant.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class PreviewConsentTest {
    private val actor = Subject.LocalAgent("host")
    private val scope = Scope.of("script.preview:python-worker","file.read:*","file.preview.python:A")
    private var stop = 1L
    private val store = GrantStore({ 0L }, { stop })
    private fun allow() = assertTrue(store.allowPreview(store.previewConsent()))
    private fun begin() = requireNotNull(store.beginPinnedTask(actor,stop,scope,store.previewConsent()))

    @Test fun revokedResponseCannotBeCopiedEvenAfterReallow() {
        allow()
        val h = begin()
        assertTrue(store.previewLive(h))
        store.revokePreview()
        allow()
        assertFalse(store.copyPreviewReply(h) { fail("old bytes copied") })
        var writes = 0
        assertTrue(store.copyPreviewReply(begin()) { writes++ })
        assertEquals(1, writes)
    }

    @Test fun replyCopyHoldsRevocationMonitorAndReleasesOnFailure() {
        allow()
        val h = begin()
        val failure = IllegalStateException("parcel failure")
        val caught = runCatching {
            store.copyPreviewReply(h) {
                assertTrue(Thread.holdsLock(store))
                throw failure
            }
        }.exceptionOrNull()
        assertSame(failure, caught)
        assertFalse(Thread.holdsLock(store))
        stop++
        assertFalse(store.copyPreviewReply(h) { fail("stopped task copied") })
    }

    @Test fun offByDefaultAndCannotRetrofit() {
        val before = store.previewConsent()
        assertNull(store.beginTask(actor,stop,scope))
        val chat = requireNotNull(store.beginTask(actor,stop,Scope.of("file.read:*")))
        allow()
        assertNull(store.beginPinnedTask(actor,stop,scope,before))
        assertFalse(store.previewLive(chat))
        assertTrue(store.previewLive(begin()))
    }

    @Test fun unpinnedCallerCannotGrantPreview() {
        allow()
        assertNull(store.beginTask(actor,stop,scope))
    }

    @Test fun lateConfirmationNeverEnablesConsent() {
        val pending = store.previewConsent()
        store.revokePreview()
        assertFalse(store.allowPreview(pending))
        assertFalse(store.previewConsent().enabled)
        val current = store.previewConsent()
        assertTrue(store.allowPreview(current))
        assertFalse(store.allowPreview(current))
    }

    @Test fun revokeWhileReadingAndReallowCannotDeliverOldResult() {
        allow()
        val h = begin()
        assertTrue(store.previewReadAllowed(h,"file.read:A"))
        assertFalse(store.previewReadAllowed(h,"file.read:B"))
        store.revokePreview()
        // No stop-epoch advance: cancellation could be delayed or fail.
        assertFalse(store.previewLive(h))
        allow()
        assertFalse(store.previewReadAllowed(h,"file.read:A"))
        assertFalse(store.previewLive(h))
        assertTrue(store.previewLive(begin()))
    }

    @Test fun changedStopEpochRejectsPinnedScope() {
        allow()
        val expected = store.previewConsent()
        val old = stop++
        assertNull(store.beginPinnedTask(actor,old,scope,expected))
    }

    @Test fun realGrantsRejectsRevocationDuringScopeResolution() {
        val gs = Grants.store
        gs.revokePreview()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val task = FutureTask<TaskHandle?> {
            Grants.beginTask { enabled ->
                check(enabled)
                entered.countDown()
                check(release.await(5,TimeUnit.SECONDS))
                scope
            }
        }
        try {
            assertTrue(gs.allowPreview(gs.previewConsent()))
            Thread(task).start()
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            gs.revokePreview()
            assertTrue(gs.allowPreview(gs.previewConsent()))
            val fresh = requireNotNull(Grants.beginTask { scope })
            release.countDown()
            assertNull(task.get(5,TimeUnit.SECONDS))
            assertSame(fresh,Grants.current)
            assertTrue(gs.previewLive(fresh))
        } finally {
            release.countDown()
            task.cancel(true)
            Grants.endTask(Grants.current)
            gs.revokePreview()
        }
    }
}
