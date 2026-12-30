package app.fds

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.ai.ChatBackend
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 第二轮审计 01、05、06：走真的闹钟入口。任务没做完之前记录都在，做完马上让手机休息。 */
class SchedDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FdsApp
    private val prefs = app.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private var before: String? = null
    @Volatile private var asked = 0

    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(50) }; fail(what + " " + Sched.load(app) + " running=" + app.runner.taskBusy) }
    private fun put(vararg t: SchedTask) { prefs.edit().putString("sched", Sched.encode(t.toList())).commit() }
    private fun one(id: Int) = Sched.load(app).firstOrNull { it.id == id }
    private fun alarm(id: Int) = app.sendBroadcast(Intent(app, SchedReceiver::class.java).setAction(Sched.ACTION_RUN).putExtra("id", id))
    private fun model(say: () -> String) { TaskFixture.backend = { object : ChatBackend { override fun complete(messages: JsonArray, tools: JsonArray): JsonObject { asked++; val t = say(); return buildJsonObject { put("content", t) } } } } }
    private fun due(id: Int, daily: Boolean) = SchedTask(id, 8, 0, daily, "说一句你好", true, at = System.currentTimeMillis() - 1000)

    @Before fun setUp() { check(app.packageName == "app.fds.android.securitytest"); before = prefs.getString("sched", null); until("idle") { !app.runner.taskBusy } }
    @After fun tearDown() { TaskFixture.backend = null; until("idle") { !app.runner.taskBusy && !AwakeHold.busy }; for (t in Sched.load(app)) Sched.cancel(app, t.id); prefs.edit().putString("sched", before).commit() }

    @Test fun theRecordStaysUntilTheWorkIsReallyDone() {
        val go = CountDownLatch(1); model { go.await(20, TimeUnit.SECONDS); "你好" }
        put(due(1, false), due(2, true), due(3, false))
        alarm(1); until("begun") { (one(1)?.begun ?: 0) > 0 }
        assertTrue("做完之前 CPU 不能睡", AwakeHold.busy)
        // 同一时间到点的另两个：等一等，记录不动，也没有报没做成
        alarm(2); alarm(3); Thread.sleep(1500)
        for (id in 2..3) one(id)!!.let { assertTrue(it.toString(), it.enabled && it.begun == 0L && it.said.isEmpty()) }
        // 做到一半时 FDS 别处重新安排闹钟：正在做的那个不能被当成断掉的
        Sched.rescheduleAll(app); assertTrue(one(1)!!.begun > 0)
        go.countDown(); until("done and gone") { one(1) == null }; until("released") { !AwakeHold.busy && !app.runner.taskBusy }
        alarm(3); until("the waiting one is done later") { one(3) == null }; until("idle") { !app.runner.taskBusy }
        alarm(2); until("daily goes on") { one(2)!!.let { it.begun == 0L && it.at > System.currentTimeMillis() } && !app.runner.taskBusy }
        assertEquals("", one(2)!!.said); val n = asked; assertTrue(n >= 3)
        // 每天的今天已经做过了，再响一次不会重复做
        alarm(2); Thread.sleep(1000); assertEquals(n, asked)
    }

    @Test fun oneThatCouldNotBeDoneStaysWithTheReason() {
        model { throw java.io.IOException("连不上网") }
        put(due(1, false), due(2, false).copy(begun = System.currentTimeMillis() - 5000), due(3, true).copy(at = System.currentTimeMillis() - 5 * 3_600_000L))
        alarm(1); until("kept") { one(1)!!.said.isNotEmpty() }
        one(1)!!.let { assertTrue(it.toString(), !it.enabled && it.begun == 0L && "执行失败" in it.said) }
        until("idle") { !app.runner.taskBusy }; val n = asked
        Sched.rescheduleAll(app)
        one(2)!!.let { assertTrue(it.toString(), !it.enabled && "执行过程中" in it.said) }; one(3)!!.let { assertTrue(it.toString(), it.enabled && it.at > System.currentTimeMillis() && "未执行" in it.said) }
        for (id in 1..3) alarm(id); Thread.sleep(1500); assertEquals("停着的不会自己又做", n, asked)
        Sched.setEnabled(app, 2, true); one(2)!!.let { assertTrue(it.toString(), it.enabled && it.said.isEmpty() && it.at > System.currentTimeMillis()) }
    }

    @Test fun manyChangesAtOnceAreAllKept() {
        put(); val ids = java.util.Collections.synchronizedList(ArrayList<Int>())
        (1..8).map { n -> Thread { Sched.add(app, 3, n, true, "任务 $n")?.let { ids.add(it) } }.apply { start() } }.forEach { it.join() }
        assertEquals(8, ids.toSet().size); assertEquals(8, Sched.load(app).size)
        ids.take(4).map { i -> Thread { Sched.remove(app, i) }.apply { start() } }.forEach { it.join() }; assertEquals(4, Sched.load(app).size)
    }
}
