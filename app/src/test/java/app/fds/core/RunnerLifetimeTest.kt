package app.fds.core

import app.fds.RunnerLifetime
import app.fds.update.UpgradeGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class RunnerLifetimeTest {
    @Test fun t15StopCannotReleaseParallelChildOrStartup() {
        assertTrue(UpgradeGate.tryEnter())
        val drains = AtomicInteger()
        val life = RunnerLifetime { drains.incrementAndGet(); UpgradeGate.exit() }
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val parent = life.launch {
            life.launch {
                entered.countDown()
                unblock.await(10,TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            parent.join(5000)
            assertFalse(parent.isAlive)
            life.stop()
            assertTrue(runCatching { life.launch {} }.isFailure)
            assertFalse(UpgradeGate.awaitIdle(0))
        } finally { life.exit(); unblock.countDown() }
        assertTrue(UpgradeGate.awaitIdle(5000))
        assertEquals(1,drains.get())
        assertTrue(runCatching { life.launch {} }.isFailure)
    }

    @Test fun t15ThreadStillHeldAfterStartReturned() {
        val drained = CountDownLatch(1)
        val release = CountDownLatch(1)
        val life = RunnerLifetime { drained.countDown() }
        val started = CountDownLatch(1)
        val child = life.launch { started.countDown(); release.await(10,TimeUnit.SECONDS) }
        assertTrue(started.await(5,TimeUnit.SECONDS)) // 没真正开始就喊停的，本来就会直接结束
        life.exit()
        life.stop()
        try { assertEquals(1L,drained.count) } finally { release.countDown() }
        assertTrue(drained.await(5,TimeUnit.SECONDS))
        child.join(5000)
        assertFalse(child.isAlive)
    }
}
