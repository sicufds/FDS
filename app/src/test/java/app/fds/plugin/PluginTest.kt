package app.fds.plugin

import app.fds.core.cage.ToolEffects
import app.fds.core.command.FdsCommand
import app.fds.modules.ContentArchive
import app.fds.modules.ModuleKeyPolicy
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginTest {
    private class Author {
        private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val key = ModuleKeyPolicy.Key.parse(Base64.getEncoder().encodeToString(pair.public.encoded))
        fun sign(raw: ByteArray, use: String = ModuleKeyPolicy.PLUGIN): ByteArray = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update("$use\u0000".toByteArray()); update(raw); sign() }
        fun manifest(slug: String = "p1", version: Int = 1, permissions: Set<PluginPermission> = setOf(PluginPermission.FILES), sites: Set<String> = emptySet()) =
            PluginManifest(ModuleKeyPolicy.phoneId(key, slug), "整理下载", "把下载文件夹分类", version, permissions, sites)
    }
    private fun zip(files: Map<String, ByteArray>) = ContentArchive.pack(files)

    // ---- 安装包 ----

    @Test fun aSharedPluginOpensAsWritten() {
        val a = Author(); val m = a.manifest(sites = setOf("example.com")); val code = "print(\"你好\")\n"
        val o = PluginPackage.open(PluginPackage.pack(m, code, a.key) { a.sign(it) })
        assertEquals(m, o.manifest); assertEquals(code, o.code); assertEquals(a.key.fingerprint, o.author.fingerprint)
        assertTrue(PluginPackage.looksLike(PluginPackage.pack(m, code, a.key) { a.sign(it) })); assertFalse(PluginPackage.looksLike(zip(mapOf("module.json" to byteArrayOf(1)))))
    }

    @Test fun anythingChangedOnTheWayIsRefused() {
        val a = Author(); val b = Author(); val m = a.manifest(); val code = "print(1)"; val raw = PluginPackage.json(m, code)
        fun files(json: ByteArray = raw, sig: ByteArray = a.sign(raw), pub: Author = a, js: String = code) =
            linkedMapOf("module.json" to json, "module.sig" to sig, "module.pub" to pub.key.spkiBase64.toByteArray(), "main.js" to js.toByteArray())
        assertNotNull(PluginPackage.open(zip(files())))
        fun bad(f: Map<String, ByteArray>) { assertThrows(Exception::class.java) { PluginPackage.open(zip(f)) } }
        bad(files(js = "print(2)"))
        bad(files(json = PluginPackage.json(m.copy(permissions = PluginPermission.values().toSet()), code)))
        // 换成自己的钥匙重新签，编号就对不上：不能冒充别人发更新
        bad(files(sig = b.sign(raw), pub = b))
        // 资料扩展的签名不能拿来当插件的签名
        bad(files(sig = a.sign(raw, "FDS-MODULE-V2")))
        bad(files() + ("extra.txt" to byteArrayOf(1))); bad(files() - "module.pub")
    }

    // ---- 能做什么 ----

    @Test fun onlyWhatItAskedForIsOpen() {
        val m = Author().manifest(sites = setOf("example.com")); val none = buildJsonObject { }
        fun url(u: String) = m.refuse("web.fetch", buildJsonObject { put("url", u) })
        assertNull(m.refuse("fs.list", none)); assertNull(m.refuse("doc.read", none)); assertNull(m.refuse("undo", none))
        for (t in listOf("screen.read", "screen.tap", "device.open_app", "device.list_apps")) assertTrue(t, m.refuse(t, none)!!.contains("没有申请"))
        // 别的工具要写明「更多能力」；没有这个工具的照实说
        val ids = ToolEffects.ids; val more = m.copy(permissions = setOf(PluginPermission.TOOLS))
        val index = "device.apk_resources"
        assertNotNull(m.refuse(index, none))
        assertNotNull(more.refuse(index, none))
        assertNotNull(m.copy(permissions = setOf(PluginPermission.APPS)).refuse(index, none))
        assertNull(m.copy(permissions = setOf(PluginPermission.APPS, PluginPermission.FILES)).refuse(index, none))
        for (t in listOf("web.ask_ai", "web.download", "notifications.read", "code.exec", "system.run", "clipboard.read", "fs.share")) { assertTrue(t, t in ids && m.refuse(t, none)!!.contains("没有申请「更多能力」")); assertNull(t, more.refuse(t, none)) }
        assertNotNull(more.refuse("brand.new", none)); assertNotNull("更多能力不包括文件", more.refuse("fs.list", none)); assertNull(more.refuse("web.fetch", buildJsonObject { put("url", "https://evil.net") }))
        // 换别人的身份做事、给自己要权限，写明了也不行
        val all = m.copy(permissions = PluginPermission.values().toSet())
        for (t in listOf("fds.task", "agent.spawn", "schedule.add", "task.later", "workflow", "project", "playbook", "remote.run", "perm.request", "trust.request", "workspace.request")) { assertTrue(t, t in ids); assertNotNull(t, all.refuse(t, none)) }
        // 以后新加的「会产生后续步骤」的工具，要先想清楚后续用谁的身份
        assertEquals(setOf("media", "ai_app.ask", "plan.run", "code.phone"), ids.filter { id -> ToolEffects.of(id) { "" }?.delegates == true && all.refuse(id, none) == null }.toSet())
        assertNull(url("https://example.com/a")); assertNull(url("https://api.example.com/a?b=1"))
        for (u in listOf("https://example.com.evil.net/", "https://evil.net/?u=example.com", "https://example.com@evil.net/", "https://notexample.com", "file:///sdcard/a", "x")) assertNotNull(u, url(u))
    }

    @Test fun sitesCanBePastedInAnyForm() {
        assertEquals(setOf("example.com", "api.b.cn"), PluginManifest.sites("https://Example.com/a/b, api.b.cn"))
        assertEquals(emptySet<String>(), PluginManifest.sites("  "))
        for (s in listOf("192.168.1.1", "localhost", "http://127.0.0.1:8080", "*.com", "ex ample", "https://")) assertNull(s, PluginManifest.sites(s))
        assertTrue(Author().manifest(sites = setOf("a.com")).canLeak); assertFalse(Author().manifest().canLeak); assertFalse(Author().manifest(permissions = setOf(PluginPermission.APPS), sites = setOf("a.com")).canLeak); assertTrue(Author().manifest(permissions = setOf(PluginPermission.TOOLS)).canLeak)
    }

    // ---- 运行 ----

    /** 照着写好的顺序回答，不真的跑 JavaScript；真的跑在设备测试里。 */
    private class Script(vararg val batches: String, val fail: Map<String, String> = emptyMap()) : PluginSession.Engine {
        val seen = ArrayList<String>(); var at = 0; var closed = false
        override fun eval(code: String): String { seen.add(code); fail.entries.firstOrNull { it.key in code }?.let { throw PluginSession.ScriptError(it.value) }; return if (code == "__next()") batches[at++] else "" }
        override fun close() { closed = true }
    }
    private class Desk(var stopped0: Boolean = false, val answer: (String) -> Pair<Boolean, String> = { true to "好" }) : PluginSession.Host {
        val did = ArrayList<String>(); override val stopped get() = stopped0
        override fun command(text: String): Pair<Boolean, String> { did.add(text); return answer(text) }
        override fun ask(question: String, options: List<String>): Pair<Boolean, String> { did.add("问：$question$options"); return true to "小克" }
        override fun sleep(seconds: Double) { did.add("等 $seconds") }
        override fun print(text: String) { did.add("印：$text") }
    }

    @Test fun eachRequestIsDoneAndAnswered() {
        val e = Script("""[{"kind":"print","text":"开始"},{"id":1,"kind":"fds","text":"file ls /sdcard"}]""", """[{"id":2,"kind":"input","text":"[\"名字\",[\"甲\",\"乙\"]]"}]""", """[{"id":3,"kind":"sleep","text":"0.5"}]""", """[{"kind":"done"}]""")
        val d = Desk { if ("ls" in it) false to "不能\"用\"\n第二行" else true to "" }
        assertEquals(PluginSession.Outcome(true), PluginSession(e, "BOOT", d).run("x"))
        assertEquals(listOf("印：开始", "file ls /sdcard", "问：名字[甲, 乙]", "等 0.5"), d.did)
        assertTrue(e.seen.toString(), """__reply(1,false,"不能\"用\"\n第二行")""" in e.seen && """__reply(2,true,"小克")""" in e.seen); assertTrue(e.closed)
        assertEquals("globalThis.__main=async()=>{x\n};''\n//# sourceURL=main.js", e.seen[1])
    }

    @Test fun stoppingEndsItAtOnce() {
        val d = Desk(); val e = Script("""[{"id":1,"kind":"fds","text":"a"},{"id":2,"kind":"fds","text":"b"}]""")
        val s = PluginSession(e, "", object : PluginSession.Host by d { override val stopped get() = d.did.isNotEmpty(); override fun command(text: String) = d.command(text) })
        assertEquals(PluginSession.STOPPED, s.run("x")); assertEquals(listOf("a"), d.did); assertTrue(e.closed)
        // 停止时隔离环境被关掉，正在等的那一步会报错，不能说成插件自己出错
        assertEquals(PluginSession.STOPPED, PluginSession(Script(fail = mapOf("__next" to "closed")), "", Desk(true)).run("x"))
    }

    /** 有界面时，等待不能占住：用户点了按钮，排在后面的事马上能做。 */
    @Test fun aPressIsNotHeldUpByWaiting() {
        val e = object : PluginSession.Engine { val seen = java.util.Collections.synchronizedList(ArrayList<String>()); val q = java.util.concurrent.LinkedBlockingQueue<String>(); override fun close() {}
            override fun eval(code: String): String { seen.add(code); if (code.startsWith("__event")) q.add("""[{"id":3,"kind":"tool","text":"[\"a.b\",{}]"}]"""); if (code.startsWith("__reply(3")) q.add("""[{"kind":"done"}]"""); return if (code == "__next()") q.take() else "" } }
        e.q.add("""[{"id":1,"kind":"panel","text":"{\"op\":\"open\"}"},{"id":2,"kind":"sleep","text":"60"}]"""); val d = Desk(); var tell: ((String, JsonPrimitive) -> Unit)? = null
        val s = PluginSession(e, "", object : PluginSession.Host by d { override fun panel(ask: kotlinx.serialization.json.JsonObject, tell0: (String, JsonPrimitive) -> Unit): Pair<Boolean, String> { tell = tell0; return true to "{}" }
            override fun tool(ask: kotlinx.serialization.json.JsonArray, list: Boolean) = true to ask.toString() })
        Thread { Thread.sleep(300); tell!!("go", JsonPrimitive(true)) }.start(); val t = System.currentTimeMillis()
        assertEquals(PluginSession.Outcome(true), s.run("x")); assertTrue(System.currentTimeMillis() - t < 10_000); assertTrue(e.seen.toString(), """__event("go",true)""" in e.seen); assertTrue(d.did.isEmpty())
    }

    // ---- 自己的界面 ----

    private fun panel(json: String) = PluginPanel.parse(Json.parseToJsonElement(json).jsonArray)
    @Test fun aPanelIsCheckedBeforeItIsShown() {
        val l = panel("""[{"type":"text","text":"你好","size":"big","color":"#ff0000"},{"type":"row","items":[{"type":"button","id":"a","text":"开始","main":true},{"type":"switch","id":"b","value":true}]},{"type":"slider","id":"c","min":0,"max":1,"value":0.333},{"type":"choice","id":"d","options":["快","慢"],"value":"慢"}]""")
        assertEquals(4, l.size); assertTrue(l[1].items[0].main); assertEquals("true", l[1].items[1].value.content); assertEquals("0.33", PluginPanel.show(l[2].value.content.toDouble())); assertEquals("慢", l[3].value.content)
        fun bad(json: String, why: String) { val e = assertThrows(Exception::class.java) { panel(json) }; assertTrue("$why · ${e.message}", why in e.message!!) }
        bad("[]", "空的"); bad("[1]", "清单"); bad("""[{"type":"web"}]""", "没有「web」"); bad("""[{"type":"button"}]""", "要写 id"); bad("""[{"type":"text","id":"a"},{"type":"button","id":"a"}]""", "两次")
        bad("""[{"type":"slider","id":"a","min":5,"max":5}]""", "min"); bad("""[{"type":"choice","id":"a","options":["x"]}]""", "2 到 8"); bad("""[{"type":"row","items":[{"type":"row","items":[]}]}]""", "不能再放"); bad("""[{"type":"text","color":"红"}]""", "颜色")
        bad((1..41).joinToString(",", "[", "]") { """{"type":"text"}""" }, "40")
        assertEquals(7.5, PluginPanel.snap(7.4, 0.0, 10.0, 2.5), 0.0); assertEquals(9.0, PluginPanel.snap(99.0, 0.0, 10.0, 3.0), 0.0); assertEquals("0.1", PluginPanel.show(0.1)); assertEquals("20", PluginPanel.show(20.0))
    }

    @Test fun itStartsOnlyOnArriving() {
        val m = mapOf("x" to PluginAuto.Rule(setOf("game", "game2")), "y" to PluginAuto.Rule(setOf("chat"), false)); assertEquals(m, PluginAuto.decode(PluginAuto.encode(m))); assertTrue(PluginAuto.decode("坏的").isEmpty())
        assertEquals(listOf("x"), PluginAuto.pick(m, "", "game")); assertEquals(listOf("y"), PluginAuto.pick(m, "game", "chat")); assertTrue(PluginAuto.pick(m, "game", "game2").isEmpty()); assertTrue(PluginAuto.pick(m, "chat", "home").isEmpty())
        // 几个插件选了同一个应用，一起开始
        assertEquals(setOf("x", "y"), PluginAuto.pick(m + ("y" to PluginAuto.Rule(setOf("game"))), "", "game").toSet())
    }

    @Test fun mistakesPointToTheLineInPlainWords() {
        val code = "print(1)\nprint(“你好”)\nprint(3)"
        PluginErrors.syntax("SyntaxError: Invalid or unexpected token\nprint(“你好”)", code).let { assertEquals(2, it.line); assertTrue(it.message, "中文符号「“」" in it.message) }
        PluginErrors.syntax("Uncaught SyntaxError: missing ) after argument list\nglobalThis.__main=async()=>{print(1", "print(1\nprint(2)").let { assertEquals(1, it.line); assertTrue(it.message, "右括号" in it.message) }
        assertEquals(3, PluginErrors.syntax("SyntaxError: Unexpected end of input", "if (a) {\nprint(1)\n").line)
        PluginErrors.runtime("ReferenceError: prnt is not defined", "ReferenceError: prnt is not defined\n at globalThis.__main (main.js:2:1)\n at fds-boot:18:20", code).let { assertEquals(2, it.line); assertTrue(it.message, "没有叫 prnt 的东西" in it.message && "原文" in it.message) }
        // 命令失败时，说明原样给出，不套模板
        assertEquals("文件不存在", PluginErrors.runtime("文件不存在", "at a (main.js:3:9)", code).message)
        assertEquals(0, PluginErrors.runtime("x", "at fds-boot:1:1", code).line)
        assertNull(PluginErrors.wide("print(\"你好，（世界）\") // 注释（可以）")); assertEquals('（', PluginErrors.wide("print（1)"))
    }

    // ---- 给插件用的命令写法 ----

    @Test fun listsCanBeReadWithoutTakingTextApart() {
        fun run(json: String, line: String) = FdsCommand({ _, _ -> true to json }).run(line).let { assertTrue(it.second, it.first); it.second }
        val l = Json.parseToJsonElement(run("""{"total":2,"items":[{"name":"图","dir":true},{"name":"a b.txt","dir":false,"bytes":7}]}""", "file ls /sdcard/Download --json")).jsonArray
        assertEquals("/sdcard/Download/a b.txt", l[1].jsonObject["path"]!!.jsonPrimitive.content); assertEquals("7", l[1].jsonObject["bytes"]!!.jsonPrimitive.content); assertEquals("true", l[0].jsonObject["dir"]!!.jsonPrimitive.content)
        assertEquals("[]", run("""{"total":0,"items":[]}""", "fds file ls /sdcard/Download --json"))
        assertEquals("""[{"name":"发票.pdf","path":"/sdcard/Download/发票.pdf","dir":false,"bytes":20}]""", run("""{"count":1,"results":[{"path":"Download/发票.pdf","dir":false,"bytes":20}]}""", "file find /sdcard 发票 --json"))
        // 没找到时工具会改列全部应用，不能当成找到了
        assertEquals("[]", run("""{"total":9,"no_match_showing_all_apps":true,"apps":[{"label":"相机","package":"c"}]}""", "app list 不存在的 --json"))
        val s = Json.parseToJsonElement(run("""{"package":"p","texts":["甲"],"elements":[{"n":3,"label":"开关","type":"switch","checked":true}]}""", "screen read --json")).jsonObject
        assertEquals("p", s["app"]!!.jsonPrimitive.content); assertEquals("true", s["items"]!!.jsonArray[0].jsonObject["on"]!!.jsonPrimitive.content)
    }

    @Test fun readingAWebPageIsACommandToo() {
        var got = ""
        val c = FdsCommand({ t, a -> got = t + a; true to """{"url":"u","text":"正文","next_offset":5000}""" })
        assertTrue(c.run("fds web get example.com").second.startsWith("正文")); assertTrue(got, got.startsWith("web.fetch") && "https://example.com" in got)
        assertTrue(c.run("fds web get https://a.com --offset 5000").second.contains("--offset 5000")); assertFalse(c.run("fds web post https://a.com").first)
    }
}
