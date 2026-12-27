package app.fds.plugin

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageAccess
import app.fds.FdsApp
import app.fds.Principals
import app.fds.core.cage.Cage
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 真的隔离环境、真的权限核心、真的任务入口。 */
class PluginDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = ctx.applicationContext as FdsApp
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private var saved: Map<String, String?> = emptyMap()

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest")
        saved = listOf("cage_records_v1", "principal_policies").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
    }
    @After fun tearDown() {
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
    }

    private class Desk(val answer: (String) -> Pair<Boolean, String> = { true to "结果" }) : PluginSession.Host {
        val out = ArrayList<String>(); @Volatile var stop = false; override val stopped get() = stop
        override fun command(text: String) = answer(text)
        override fun ask(question: String, options: List<String>) = true to (options.firstOrNull() ?: question)
        override fun sleep(seconds: Double) = Thread.sleep((seconds * 1000).toLong())
        override fun print(text: String) { out.add(text) }
    }
    private fun run(code: String, d: Desk = Desk()) = PluginSession(PluginSandbox.open(ctx), PluginSandbox.boot(ctx), d).run(code) to d.out

    @Test fun codeRunsInTheSandboxAndMistakesPointToTheLine() {
        run("print(\"你好\", 1)\nconst r = await fds(\"file ls\")\nprint(r)\nprint(await input(\"选\", [\"甲\", \"乙\"]))\nawait sleep(0.1)\nprint(quote('a \"b\"'))").let { (o, out) -> assertEquals(o.message, PluginSession.Outcome(true), o); assertEquals(listOf("你好 1", "结果", "甲", "\"a \\\"b\\\"\""), out) }
        // 一条命令失败：能接住；不接就停在那一行
        val no = Desk { false to "文件不存在" }
        assertEquals(listOf("没做成：文件不存在"), run("try { await fds('x') } catch (e) { print('没做成：' + e.message) }", no).second)
        run("print(1)\n\nawait fds('x')", Desk { false to "文件不存在" }).first.let { assertEquals(it.toString(), PluginSession.Outcome(false, "文件不存在", 3), it) }
        run("print(1)\nprnt(2)").first.let { assertEquals(it.toString(), 2, it.line); assertTrue(it.message, "prnt" in it.message) }
        run("print(1)\nprint(“你好”)").first.let { assertEquals(it.toString(), 2, it.line); assertTrue(it.message, "中文符号" in it.message) }
        run("print(1)\nprint(2\nprint(3)").first.let { assertTrue(it.toString(), !it.ok && it.line in 2..3) }
        run("if (true) {\n  print(1)\n").first.let { assertFalse(it.ok); assertTrue(it.toString(), "没写完" in it.message) }
        // 清单、忘写 await 都有说法
        assertEquals(listOf("a.txt"), run("for (const f of await fds.json('file ls')) print(f.name)", Desk { true to """[{"name":"a.txt"}]""" }).second)
        assertTrue(run("print(fds('x'))").second.single().contains("await"))
    }

    @Test fun theSandboxHasNothingOfThePhone() {
        val (o, out) = run("print([typeof fetch, typeof XMLHttpRequest, typeof WebSocket, typeof document, typeof window, typeof require, typeof Java, typeof Android].join(' '))")
        assertTrue(o.toString(), o.ok); assertEquals(List(8) { "undefined" }.joinToString(" "), out.single())
        // 上一次运行留下的东西，下一次看不到
        run("globalThis.left = 1"); assertEquals("undefined", run("print(typeof left)").second.single())
    }

    @Test fun stopEndsEvenAnEndlessLoop() {
        val p = Plugins.create(ctx, "停不下来"); val done = CountDownLatch(1); var said = ""
        assertTrue(app.runner.startPlugin(PluginRun(p, "while (true) {}")) { said = it; done.countDown() })
        Thread.sleep(4_000); assertTrue("still running: $said", app.runner.plugins.has(p.id)); assertFalse("不占智能体的位置", app.runner.running)
        app.runner.stopAll(); assertTrue(done.await(5, TimeUnit.SECONDS)); assertEquals("已停止", said)
        // 停下之后马上能跑下一个
        val end = System.currentTimeMillis() + 10_000; while (app.runner.plugins.busy && System.currentTimeMillis() < end) Thread.sleep(50)
        assertFalse(app.runner.plugins.busy); assertEquals("插件运行完成", go(p, "print(1)"))
    }

    private fun go(p: Plugins.Plugin, code: String): String {
        val end = System.currentTimeMillis() + 10_000; while (app.runner.plugins.busy && System.currentTimeMillis() < end) Thread.sleep(50)
        val done = CountDownLatch(1); var said = ""
        app.runner.startPlugin(PluginRun(p, code)) { said = it; done.countDown() }
        assertTrue("no answer", done.await(40, TimeUnit.SECONDS)); return said
    }
    private fun level(p: Plugins.Plugin, l: Level) {
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf(p.subject to Cage.encode(CageRecord(l, fallback = Level.CHAT)))).toString()).commit()); Principals.invalidate(p.subject)
    }

    @Test fun aPluginActsOnlyAsItselfWithinWhatItAskedFor() {
        val p = Plugins.create(ctx, "看看应用"); assertEquals(Level.Z, CageAccess.effective(ctx, p.subject)); assertTrue(CageAccess.known(ctx, p.subject))
        assertEquals("插件运行完成", go(p, "if (!(await fds('help')).includes('fds file ls')) throw new Error('no help')"))
        level(p, Level.T)
        // 没有写明要用的，级别再高也不行
        go(p, "await fds('app list')").let { assertTrue(it, "没有申请「打开应用」权限" in it && "第 1 行" in it) }
        go(p, "await fds('web get https://example.com')").let { assertTrue(it, "没有申请访问 example.com" in it) }
        Plugins.saveAbout(ctx, p.id) { it.copy(permissions = setOf(PluginPermission.APPS)) }; val q = Plugins.get(ctx, p.id)!!
        assertEquals("插件运行完成", go(q, "const l = await fds.json('app list'); if (!l.length || !l[0].package) throw new Error(JSON.stringify(l))"))
        // 写明了，但用户把它降到仅对话：一样不行
        level(q, Level.CHAT); go(q, "await fds('app list')").let { assertFalse(it, it == "插件运行完成") }
        // 删掉以后身份立即作废
        Plugins.remove(ctx, p.id); assertFalse(CageAccess.known(ctx, p.subject)); assertEquals(Level.CHAT, CageAccess.effective(ctx, p.subject)); assertFalse(go(q, "print(1)") == "插件运行完成")
    }

    @Test fun sharingAndInstallingKeepsTheAuthorAndStartsLow() {
        val p = Plugins.create(ctx, "分享试试"); Plugins.saveCode(ctx, p.id, "print('你好')")
        assertTrue(runCatching { Plugins.share(ctx, p.id) }.exceptionOrNull()?.message.orEmpty().contains("简介"))
        Plugins.saveAbout(ctx, p.id) { it.copy(summary = "说一句你好", permissions = setOf(PluginPermission.FILES)) }
        val one = Plugins.share(ctx, p.id); val two = Plugins.share(ctx, p.id); val o = PluginPackage.open(two)
        assertEquals(2, o.manifest.version); assertEquals(p.author, o.author.fingerprint); assertNotNull(Plugins.problem(ctx, o))
        Plugins.remove(ctx, p.id)
        // 换一台手机来看：是别人写的，从 Z 级开始，不能退回旧版
        val got = Plugins.install(ctx, two); assertFalse(got.mine); assertEquals(Level.Z, CageAccess.effective(ctx, got.subject)); assertEquals("print('你好')", Plugins.code(ctx, got.id))
        assertTrue(runCatching { Plugins.install(ctx, one) }.isFailure); assertTrue(runCatching { Plugins.saveCode(ctx, got.id, "x") }.isFailure)
        assertTrue(Plugins.share(ctx, got.id).contentEquals(two))
    }
}
