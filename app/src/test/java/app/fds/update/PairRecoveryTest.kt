package app.fds.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** GPT REVIEW-PAIR-UPDATER-21d5162 的可纯 JVM 部分：T08–T10（结果判定）、T15/T16（入场与真实静止）、T17（账本不明）。 */
class PairRecoveryTest {
    private fun s(v: Long, h: String?) = Recovery.Snap(v, h)
    private val base = Recovery.Pair2(s(10, "h10"), Recovery.Snap.MISSING)
    private val target = Recovery.Pair2(s(11, "h11"), s(5, "w5"))

    @Test fun t09_bothExactTargetIsSuccess() =
        assertEquals(Recovery.Result.SUCCESS, Recovery.classify(target, base, target, true, false))

    @Test fun t09_onlyOnePackageUpdatedIsUnknown() {
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, Recovery.Pair2(s(11, "h11"), Recovery.Snap.MISSING), true, false))
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, Recovery.Pair2(s(10, "h10"), s(5, "w5")), true, false))
    }

    @Test fun t09_sameVersionDifferentBytesIsUnknown() =
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, Recovery.Pair2(s(11, "other"), s(5, "w5")), true, false))

    @Test fun t09_unreadableApkIsNeverSuccessOrCancelled() {
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, Recovery.Pair2(s(11, null), s(5, "w5")), true, false))
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, Recovery.Pair2(s(10, null), Recovery.Snap.MISSING), true, false))
    }

    @Test fun t09_targetButWorkerIdentityOrFloorConflictIsUnknown() {
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, target, false, false))
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, target, true, true))
    }

    @Test fun t10_exactBaselineIncludingMissingIsCancelled() =
        assertEquals(Recovery.Result.CANCELLED, Recovery.classify(target, base, base, true, false))

    @Test fun t10_lowerButNotBaselineIsUnknown() =
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, base, Recovery.Pair2(s(9, "h9"), Recovery.Snap.MISSING), true, false))

    @Test fun t10_sameVersionRepairCancelledIsCancelled() {
        val b = Recovery.Pair2(s(11, "broken"), s(5, "w5"))
        assertEquals(Recovery.Result.CANCELLED, Recovery.classify(target, b, b, true, false))
    }

    @Test fun t08_unchangedPackageSwappedDuringInstallIsUnknown() {
        // 只更新 worker；宿主在安装期间被换成别的字节
        val b = Recovery.Pair2(s(11, "h11"), Recovery.Snap.MISSING)
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, b, Recovery.Pair2(s(11, "swapped"), s(5, "w5")), true, false))
        // 只更新宿主；worker 被卸载
        val b2 = Recovery.Pair2(s(10, "h10"), s(5, "w5"))
        assertEquals(Recovery.Result.UNKNOWN, Recovery.classify(target, b2, Recovery.Pair2(s(11, "h11"), Recovery.Snap.MISSING), true, false))
    }

    @Test fun snapWireRoundTrip() {
        for (x in listOf(s(3, "abc"), Recovery.Snap.MISSING, s(7, null))) assertEquals(x, Recovery.Snap.parse(x.wire()))
    }

    // ---- T15 / T16：入场计数 ----
    private fun gate() = Admission { }

    @Test fun t15_admittedButNotYetRunningBlocksIdleAndCloseRejectsNew() {
        val g = gate()
        assertTrue(g.tryEnter())            // 已拿槽、登记，还没 running
        g.close()
        assertFalse(g.tryEnter())           // 关闸后新请求拒绝
        assertFalse(g.awaitIdle(50))        // 不能误判静止
        g.exit()
        assertTrue(g.awaitIdle(50))
    }

    @Test fun t16_cancelledButStillRunningWorkerKeepsActive() {
        val g = gate()
        val release = CountDownLatch(1); val entered = CountDownLatch(1); val exited = CountDownLatch(1)
        val t = Thread {
            check(g.tryEnter()); entered.countDown()
            try { while (true) { try { if (release.await(10, TimeUnit.SECONDS)) break } catch (e: InterruptedException) { /* 忽略中断 */ } } }
            finally { g.exit(); exited.countDown() }
        }
        t.start(); assertTrue(entered.await(5, TimeUnit.SECONDS))
        g.close(); t.interrupt()            // 取消信号
        assertFalse(g.awaitIdle(200))       // 线程忽略中断，仍在执行
        release.countDown(); assertTrue(exited.await(5, TimeUnit.SECONDS))
        assertTrue(g.awaitIdle(1000))
    }

    @Test fun closeFailsWhenPersistFails() {
        val g = Admission { throw IllegalStateException("disk") }
        try { g.close() } catch (e: IllegalStateException) { }
        assertFalse(g.isClosed())
        assertTrue(g.tryEnter())            // 落盘失败就没关上，安装也不会开始（close 抛出）
    }

    // ---- T17：账本不明 ----
    @Test fun t17_journalStates() {
        val begin = """{"state":"begin","fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}"""
        fun l(i: Int, st: String) = """{"i":$i,"op":"move","path":"a","to":"b","state":"$st","extra":"","post":""}"""
        assertFalse(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "done"), """{"state":"committed","count":1}""")))
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "pending"))))                       // 做到一半
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "done"), l(1, "pending"))))
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "failed"))))      // 旧 failed 按不明
        assertFalse(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "failed_clean")))) // 已证明无副作用
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "unknown"))))
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "unknown"), """{"i":0,"state":"resolved","by":"user"}""")))
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "pending"), l(0, "failed"), """{"i":0,"state":"reverted"}""")))
        assertTrue(JournalScan.unknown(listOf(begin, "{\"i\":0,\"sta")))                     // 损坏
        assertFalse(JournalScan.unknown(listOf(begin)))
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "done"))))                          // 顺序不对
        assertTrue(JournalScan.unknown(listOf(begin, l(0, "weird"))))                         // 不认识的状态
        assertTrue(JournalScan.unknown(listOf(begin, """{"state":"pending"}""")))             // 缺字段
    }

    @Test fun t17_earlierUnresolvedJournalStillBlocks() {
        val d = createTempDir("fdsjournal")
        try {
            java.io.File(d, "1_old.jsonl").writeText("""{"state":"begin","fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}""" + "\n" + """{"i":0,"state":"pending"}""" + "\n")
            java.io.File(d, "2_new.jsonl").writeText("""{"state":"begin","fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}""" + "\n" + """{"state":"committed","count":0}""" + "\n")
            assertTrue(JournalScan.anyUnknown(d))
        } finally { d.deleteRecursively() }
    }

    @Test fun userResolutionAppendsAndKeepsOriginal() {
        val d = createTempDir("fdsresolve")
        try {
            val f = java.io.File(d, "1.jsonl")
            f.writeText("""{"state":"begin","fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}""" + "\n" + """{"i":0,"op":"move","path":"A/x","to":"B/x","state":"pending"}""" + "\n" +
                """{"i":0,"op":"move","path":"A/x","to":"B/x","state":"unknown"}""" + "\n")
            val before = f.readText()
            val items = JournalScan.unresolved(d)
            assertEquals(1, items.size)
            assertTrue(JournalScan.conflicts(items[0], listOf("B/y")))
            assertFalse(JournalScan.conflicts(items[0], listOf("C/z")))
            JournalScan.resolveByUser(items[0])
            assertTrue(f.readText().startsWith(before))      // 原记录不改
            assertTrue(JournalScan.unresolved(d).isEmpty())
            val bad = java.io.File(d, "2.jsonl"); bad.writeText("{broken")
            val c = JournalScan.unresolved(d); assertEquals(-1, c.single().i)
            assertTrue(runCatching { JournalScan.resolveByUser(c.single()) }.isFailure)
            assertTrue(JournalScan.anyUnknown(d))
            assertEquals("{broken", bad.readText())
        } finally { d.deleteRecursively() }
    }
}
