package app.fds.update

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Properties
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * T14（GPT DESIGN-aed45a3 第 2 项）：在提交流程的每一个外部动作前后让“进程死亡”，
 * 只保留已落盘状态、闸门、系统会话表和已装包，用生产同一份 PairReconciler 连续恢复两遍并断言。
 * Death 是 Error，不被 catch(Exception) 吃掉，模拟“死亡时外部状态冻结”。
 */
class PairRestartTest {
    @get:Rule val folder = TemporaryFolder()
    private val fixture by lazy { PairReleaseTest.fixture() }
    private val base = Recovery.Pair2(Recovery.Snap(400, "a".repeat(64)), Recovery.Snap.MISSING)
    private class Death : Error()

    private class Installer : InstallerPort {
        val sessions = linkedMapOf<Int, ByteArrayOutputStream>()
        val children = mutableListOf<Int>()
        var next = 1
        var attempts = 0; var accepted = 0
        var hook: (String) -> Unit = {}
        override fun ownSessions() = sessions.keys.toSet()
        private fun create(): Int { val id = next++; hook("create$id"); sessions[id] = ByteArrayOutputStream(); hook("created$id"); return id }
        override fun createParent() = create()
        override fun createChild(pkg: String) = create()
        override fun abandon(id: Int) { hook("abandon$id"); sessions.remove(id) }
        override fun open(id: Int): InstallSession {
            hook("open$id"); val target = sessions.getValue(id)
            return object : InstallSession {
                override fun openWrite(name: String, bytes: Long): OutputStream { hook("stream$id")
                    return object : OutputStream() { override fun write(b: Int) { target.write(b) } } }
                override fun fsync(out: OutputStream) { hook("sync$id") }
                override fun addChild(id: Int) { hook("add$id"); children += id; hook("added$id") }
                override fun commit(tx: String) { attempts++; hook("commit"); accepted++; hook("accepted") }
                override fun close() { }
            }
        }
    }
    private class Store : UpdateStateStore {
        var disk = Properties().apply { setProperty("high.host", "400") }
        var n = 0
        var hook: (String) -> Unit = {}
        override fun read() = disk.clone() as Properties
        override fun replace(p: Properties) { n++; hook("before$n"); disk = p.clone() as Properties; hook("after$n") }
    }
    private class Gate(var c: Boolean) : GatePort { override val closed get() = c; override fun open() { c = false } }

    private inner class World {
        val port = Installer(); val store = Store(); var installed = base; val gate = Gate(true)
        val host = folder.newFile().apply { writeBytes(fixture.second) }
        val worker = folder.newFile().apply { writeBytes(fixture.second) }
        val events = mutableListOf<String>()
        fun submit() = PairTransaction(port, store, InstalledPackages { installed })
            .submit("tx", fixture.first, base, 1, host, worker) { gate.c = false }
        fun reconcile() = PairReconciler(port, store, InstalledPackages { installed }, { true }, gate).run()
        val target get() = Recovery.Pair2(Recovery.Snap(fixture.first.host.versionCode, fixture.first.host.sha256),
            Recovery.Snap(fixture.first.worker.versionCode, fixture.first.worker.sha256))
    }

    /** 先跑一遍记下所有外部动作的断点名。 */
    private fun allPoints(): List<String> {
        val w = World(); val seen = mutableListOf<String>()
        w.port.hook = { seen += "i:$it" }; w.store.hook = { seen += "s:$it" }
        w.submit()
        assertEquals(1, w.port.accepted)
        return seen
    }

    @Test fun t14DeathAtEveryBreakpointRecoversSafely() {
        val points = allPoints()
        assertTrue(points.size > 10)
        for (pt in points) {
            val w = World()
            val die: (String) -> Unit = { if (it == pt) throw Death() }
            w.port.hook = { die("i:$it") }; w.store.hook = { die("s:$it") }
            try { w.submit(); fail("应当在 $pt 死亡") } catch (_: Death) { }
            // 重启：内存全丢，只留外部状态；不再注入故障
            w.port.hook = {}; w.store.hook = {}
            val attemptsAtDeath = w.port.attempts
            val accepted = w.port.accepted > 0
            val statusAtDeath = w.store.disk.getProperty("pending.status")
            w.reconcile(); w.reconcile()
            assertEquals("$pt: 恢复不得重新提交", attemptsAtDeath, w.port.attempts)
            assertTrue("$pt: 历史上限不降", (w.store.disk.getProperty("high.host") ?: "0").toLong() >= 400)
            val status = w.store.disk.getProperty("pending.status")
            if (statusAtDeath == null || statusAtDeath == "preparing") {
                assertEquals(0, attemptsAtDeath)
                // 从未提交：全部会话清理（含未记录 ID）、待定清除、闸门打开
                assertTrue("$pt: 会话残留 " + w.port.sessions.keys, w.port.sessions.isEmpty())
                assertNull("$pt: 待定应清除", status)
                assertFalse("$pt: 闸门应打开", w.gate.c)
                assertNull(w.store.disk.getProperty("floor.stable.sequence"))
                continue
            }
            // 已尝试提交：会话还在时保持待定和闸门关闭，不推断结果
            assertNotNull("$pt: 待定不能丢", status)
            assertTrue("$pt: 闸门应保持关闭", w.gate.c)
            assertNull(w.store.disk.getProperty("floor.stable.sequence"))
            // 系统随后结束会话：接受了就装上目标，否则什么都没变
            w.port.sessions.clear()
            if (accepted) w.installed = w.target
            w.reconcile(); w.reconcile()
            assertEquals(attemptsAtDeath, w.port.attempts)
            assertNull("$pt: 应已核实", w.store.disk.getProperty("pending.status"))
            assertFalse(w.gate.c)
            if (accepted) assertEquals(fixture.first.sequence.toString(), w.store.disk.getProperty("floor.stable.sequence"))
            else assertNull(w.store.disk.getProperty("floor.stable.sequence"))
        }
    }

    @Test fun t14StateWriteFailureDuringRecoveryKeepsGateClosed() {
        val w = World()
        w.port.hook = { if (it == "accepted") throw Death() }
        try { w.submit() } catch (_: Death) { }
        w.port.hook = {}
        w.port.sessions.clear(); w.installed = w.target
        w.store.hook = { if (it.startsWith("before")) throw java.io.IOException("disk") }
        assertTrue(runCatching { w.reconcile() }.isFailure)
        assertTrue(w.gate.c)                                        // 写失败不提前开闸
        assertNotNull(w.store.disk.getProperty("pending.tx"))       // 待定保留
        w.store.hook = {}
        w.reconcile()
        assertFalse(w.gate.c)
        assertEquals(1, w.port.attempts)
    }

    @Test fun t14PartialInstallIsUnknownAndKeepsGate() {
        val w = World()
        w.port.hook = { if (it == "accepted") throw Death() }
        try { w.submit() } catch (_: Death) { }
        w.port.hook = {}
        w.port.sessions.clear()
        w.installed = Recovery.Pair2(w.target.host, base.worker)       // 只装上一个
        w.reconcile(); w.reconcile()
        assertEquals("unknown", w.store.disk.getProperty("pending.status"))
        assertTrue(w.gate.c)
        assertNull(w.store.disk.getProperty("floor.stable.sequence"))
    }
}
