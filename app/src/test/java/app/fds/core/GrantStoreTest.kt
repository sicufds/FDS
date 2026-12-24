package app.fds.core

import app.fds.core.kernel.grant.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class GrantStoreTest {
    private var t = 1000L
    @Volatile private var stopEpoch = 1L
    private var epochUnavailable = false
    private val gs = GrantStore({ t }, {
        if (epochUnavailable) error("synthetic epoch failure")
        stopEpoch
    })
    private val hash = "a".repeat(64)
    private val local = Subject.LocalAgent("fds")
    private val remote = Subject.RemoteClient("ab".repeat(32))
    private val key = "file.write:Download"
    private val other = "file.write:DCIM"

    private fun task(subject: Subject = local, epoch: Long = stopEpoch): TaskHandle {
        stopEpoch = epoch
        return requireNotNull(gs.beginTask(subject,epoch,Scope.of("file.write:*")))
    }
    private fun permit(h: TaskHandle, k: String = key) =
        requireNotNull(gs.authorizeCommit(h,h.epoch,hash,setOf(k)))

    @Test fun startIsOneShotAndCloseNeverReopens() {
        val h = task()
        for (outcome in Outcome.values()) {
            val p = permit(h)
            assertFalse(gs.check(p,key))
            assertTrue(gs.start(p))
            assertFalse(gs.start(p))
            assertTrue(gs.check(p,key))
            assertFalse(gs.check(p,other))
            gs.close(p,outcome)
            assertFalse(gs.start(p))
            assertFalse(gs.check(p,key))
        }
    }

    @Test fun concurrentlyOnlyOneCallerStarts() {
        val p = permit(task())
        val go = CountDownLatch(1)
        val count = AtomicInteger()
        val threads = List(12) {
            Thread { go.await(); if (gs.start(p)) count.incrementAndGet() }
        }
        threads.forEach { it.start() }
        go.countDown()
        threads.forEach { it.join(2000); assertFalse(it.isAlive) }
        assertEquals(1,count.get())
        gs.close(p,Outcome.FAILED)
        assertFalse(gs.start(p))
    }

    @Test fun permitAndTaskIdentityCannotBeForged() {
        val h = task(remote)
        val fakeTask = TaskHandle(h.taskId,h.subject,h.epoch,h.leaseId)
        assertNull(gs.authorizeCommit(fakeTask,h.epoch,hash,setOf(key)))
        val p = permit(h)
        val fake = CommitPermit(p.grantId,p.leaseId,p.manifestHash,p.epoch,Scope.of(other))
        assertFalse(gs.start(fake))
        assertTrue(gs.start(p))
        assertFalse(gs.check(fake,other))
        gs.close(fake,Outcome.DONE)
        assertTrue(gs.check(p,key))
        gs.close(p,Outcome.DONE)
    }

    @Test fun stoppedOrOldApprovalCannotAuthorizeNewTask() {
        val a = task()
        val p = permit(a)
        val b = task(remote,2)
        assertFalse(gs.start(p))
        assertNull(gs.authorizeCommit(a,2,hash,setOf(key)))
        gs.endTask(a)
        val q = permit(b)
        assertTrue(gs.start(q))
        gs.endTask(b)
        assertFalse(gs.check(q,key))
        assertNull(gs.authorizeCommit(b,2,hash,setOf(key)))
        val c = task()
        assertNull(gs.authorizeCommit(b,c.epoch,hash,setOf(key)))
    }

    @Test fun immutableScopesAndExactPurpose() {
        val keys = mutableSetOf("file.read:Download")
        val h = requireNotNull(gs.beginTask(local,1,Scope(keys)))
        keys.add(key)
        assertNull(gs.authorizeCommit(h,1,hash,setOf(key)))
        val requested = mutableSetOf("file.read:Download")
        val p = requireNotNull(gs.authorizeCommit(h,1,hash,requested))
        requested.clear(); requested.add(key)
        assertTrue(gs.start(p))
        assertTrue(gs.check(p,"file.read:Download"))
        assertFalse(gs.check(p,key))
        try { (p.scope.keys as MutableSet<String>).add(key); fail("mutable scope") }
        catch (_: UnsupportedOperationException) {}
    }

    @Test fun expiryNoRenewalAndClockRollbackFailClosed() {
        val h = task()
        val p = permit(h)
        t += GrantStore.COMMIT_MS
        assertFalse(gs.start(p))
        val q = permit(h)
        assertTrue(gs.start(q))
        t += GrantStore.LEASE_IDLE_MS
        assertFalse(gs.check(q,key))
        assertNull(gs.authorizeCommit(h,h.epoch,hash,setOf(key)))
        val fresh = task()
        val r = permit(fresh)
        t--
        assertFalse(gs.start(r))
        t += 1000
        assertNull(gs.beginTask(local,2,Scope.of(key)))
    }

    @Test fun invalidHashEpochKeysAndEmptyScopeRejected() {
        assertNull(gs.beginTask(local,1,Scope(emptySet())))
        val h = task()
        for (bad in listOf("x".repeat(64), "a".repeat(63), "A".repeat(64)))
            assertNull(gs.authorizeCommit(h,h.epoch,bad,setOf(key)))
        assertNull(gs.authorizeCommit(h,h.epoch+1,hash,setOf(key)))
        assertNull(gs.authorizeCommit(h,h.epoch,hash,setOf("file.write:*")))
        assertNull(gs.authorizeCommit(h,h.epoch,hash,setOf("file.write:")))
        assertNull(gs.authorizeCommit(h,h.epoch,hash,emptySet()))
        assertNotNull(gs.authorizeCommit(h,h.epoch,hash,setOf(key)))
    }

    @Test fun epochChangeInvalidatesReadyRunningAndOldApprovalsWithoutEndTask() {
        val h = task()
        val ready = permit(h)
        val running = permit(h)
        assertTrue(gs.start(running))
        stopEpoch++
        assertFalse(gs.start(ready))
        assertFalse(gs.check(running,key))
        assertNull(gs.authorizeCommit(h,h.epoch,hash,setOf(key)))
        assertNull(gs.authorizeCommit(h,stopEpoch,hash,setOf(key)))
        val fresh = task()
        val p = permit(fresh)
        assertNull(gs.beginTask(local,h.epoch,Scope.of(key)))
        gs.endTask(h)
        assertTrue(gs.start(p))
        assertTrue(gs.check(p,key))
    }

    @Test fun staleEpochCannotMintOrStartEvenWithoutAdapterChecks() {
        val h = task()
        val p = permit(h)
        stopEpoch++
        assertNull(gs.authorizeCommit(h,h.epoch,hash,setOf(key)))
        assertNull(gs.beginTask(local,h.epoch,Scope.of(key)))
        assertFalse(gs.start(p))
        val fresh = task()
        assertTrue(gs.start(permit(fresh)))
    }

    @Test fun epochSupplierFailurePermanentlyClosesStore() {
        val h = task()
        val p = permit(h)
        assertTrue(gs.start(p))
        epochUnavailable = true
        assertFalse(gs.check(p,key))
        epochUnavailable = false
        assertNull(gs.beginTask(local,stopEpoch,Scope.of(key)))
        assertFalse(gs.check(p,key))
    }

    @Test fun epochRollbackPermanentlyClosesStore() {
        val h = task(epoch=5)
        val p = permit(h)
        stopEpoch = 4
        assertFalse(gs.start(p))
        stopEpoch = 6
        assertNull(gs.beginTask(local,6,Scope.of(key)))
        assertNull(gs.authorizeCommit(h,h.epoch,hash,setOf(key)))
    }

    @Test fun epochChangesDuringLeaseCreationOrAuthorizationAreRejected() {
        var calls = 0
        var liveEpoch = 3L
        var stopAtCall = Int.MAX_VALUE
        val store = GrantStore({ 1000L }, {
            if (++calls == stopAtCall) liveEpoch++
            liveEpoch
        })
        stopAtCall = 2
        assertNull(store.beginTask(local,3,Scope.of(key)))
        stopAtCall = Int.MAX_VALUE
        val h = requireNotNull(store.beginTask(local,4,Scope.of(key)))
        stopAtCall = calls + 2
        assertNull(store.authorizeCommit(h,4,hash,setOf(key)))
        assertNull(store.authorizeCommit(h,5,hash,setOf(key)))
        assertNotNull(store.beginTask(local,5,Scope.of(key)))
    }


    private fun previewTask(scope: Scope) =
        gs.beginPinnedTask(local,stopEpoch,scope,gs.previewConsent())

    @Test fun previewReadsUseTheSameLiveTaskAndExactReadScope() {
        assertTrue(gs.allowPreview(gs.previewConsent()))
        val h = requireNotNull(previewTask(
            Scope.of("script.preview:python-worker","file.read:Download",
                "file.preview.python:Download","file.write:DCIM")))
        assertTrue(gs.previewLive(h))
        assertTrue(gs.previewReadAllowed(h,"file.read:Download"))
        assertFalse(gs.previewReadAllowed(h,"file.read:DCIM"))
        assertFalse(gs.previewReadAllowed(h,"file.write:DCIM"))
        assertFalse(gs.previewReadAllowed(h,"file.read:*"))
        assertFalse(gs.previewReadAllowed(h,"file.read:"))
        val fake = TaskHandle(h.taskId,h.subject,h.epoch,h.leaseId)
        assertFalse(gs.previewLive(fake))
        assertFalse(gs.previewReadAllowed(fake,"file.read:Download"))
        val p = requireNotNull(gs.authorizeCommit(h,h.epoch,hash,setOf("file.write:DCIM")))
        assertFalse(gs.check(p,"file.write:DCIM"))
        stopEpoch++
        assertFalse(gs.previewLive(h))
        assertFalse(gs.previewReadAllowed(h,"file.read:Download"))
        assertFalse(gs.start(p))
    }

    @Test fun previewChecksDoNotKeepIdleLeaseAliveOrReopenStoppedTasks() {
        assertTrue(gs.allowPreview(gs.previewConsent()))
        val h = requireNotNull(previewTask(Scope.of("script.preview:python-worker","file.read:*","file.preview.python:*")))
        assertTrue(gs.previewReadAllowed(h,"file.read:Download"))
        t += GrantStore.LEASE_IDLE_MS - 1
        assertTrue(gs.previewLive(h))
        assertTrue(gs.previewReadAllowed(h,"file.read:Download"))
        t++
        assertFalse(gs.previewLive(h))
        assertFalse(gs.previewReadAllowed(h,"file.read:Download"))
        val fresh = requireNotNull(previewTask(Scope.of(
            "script.preview:python-worker","file.read:Download","file.preview.python:Download")))
        gs.endTask(h)
        assertTrue(gs.previewReadAllowed(fresh,"file.read:Download"))
        gs.endTask(fresh)
        assertFalse(gs.previewLive(fresh))
    }


    @Test fun previewRecipientAndReadPermissionMustBeGrantedSeparately() {
        assertTrue(gs.allowPreview(gs.previewConsent()))
        fun withScope(vararg keys: String) =
            requireNotNull(previewTask(Scope.of(*keys)))
        val ordinary = withScope("file.read:*","file.write:*")
        assertFalse(gs.previewLive(ordinary))
        assertFalse(gs.previewReadAllowed(ordinary,"file.read:Download"))
        val wildcardRecipient = withScope("script.preview:*","file.read:*","file.preview.python:*")
        assertFalse(gs.previewLive(wildcardRecipient))
        val noDelivery = withScope("script.preview:python-worker","file.read:*")
        assertTrue(gs.previewLive(noDelivery))
        assertFalse(gs.previewReadAllowed(noDelivery,"file.read:Download"))
        val noRead = withScope("script.preview:python-worker","file.preview.python:Download")
        assertFalse(gs.previewReadAllowed(noRead,"file.read:Download"))
        val narrow = withScope("script.preview:python-worker","file.read:*","file.preview.python:Download")
        assertTrue(gs.previewReadAllowed(narrow,"file.read:Download"))
        assertFalse(gs.previewReadAllowed(narrow,"file.read:DCIM"))
        assertNull(gs.authorizeCommit(narrow,narrow.epoch,hash,setOf("file.write:Download")))
    }

}
