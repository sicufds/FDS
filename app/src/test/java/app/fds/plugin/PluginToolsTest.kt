package app.fds.plugin

import app.fds.core.ai.ToolGroups
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 插件给 AI 准备的工具。启动脚本用电脑上的 node 真的跑一遍；没有 node 就跳过那几项。 */
class PluginToolsTest {
    private val boot = File("src/main/assets/plugin-boot.js").readText()

    /** 一行一段代码送进去，返回 Promise 时等它完成，和手机里的隔离环境一样。 */
    private class Node : PluginSession.Engine {
        private val p = ProcessBuilder("node", "-e", """
            const rl=require('readline').createInterface({input:process.stdin});let line=Promise.resolve();const out=o=>process.stdout.write(JSON.stringify(o)+'\n');
            rl.on('line',l=>{let r;try{r=(0,eval)(JSON.parse(l))}catch(e){out({bad:String(e.stack||e)});return}Promise.resolve(r).then(v=>out({ok:String(v===undefined?'':v)}),e=>out({bad:String(e.stack||e)}))})
        """.trimIndent()).redirectErrorStream(false).start()
        private val i = p.outputStream.bufferedWriter(); private val o = p.inputStream.bufferedReader()
        override fun eval(code: String): String { i.write(JsonPrimitive(code).toString()); i.newLine(); i.flush(); val r = Json.parseToJsonElement(o.readLine() ?: throw PluginSession.ScriptError("关了")) as JsonObject
            (r["bad"] as? JsonPrimitive)?.let { throw PluginSession.ScriptError(it.content) }; return (r["ok"] as JsonPrimitive).content }
        override fun close() { p.destroyForcibly() }
    }
    private fun node(): Node { assumeTrue(try { ProcessBuilder("node", "-v").start().waitFor() == 0 } catch (_: Exception) { false }); return Node() }
    private fun menu(code: String) = PluginSession.menu(node(), boot, code)
    private class Desk(val answer: (String) -> Pair<Boolean, String> = { true to "好" }) : PluginSession.Host { val did = ArrayList<String>(); override val stopped get() = false
        override fun command(text: String): Pair<Boolean, String> { did.add(text); return answer(text) }
        override fun ask(question: String, options: List<String>) = false to ""
        override fun sleep(seconds: Double) {}
        override fun print(text: String) { did.add("印：$text") } }
    private fun use(code: String, tool: String, args: String, desk: Desk = Desk()) = PluginSession(node(), boot, desk).run(code, PluginSession.Call(tool, Json.parseToJsonElement(args) as JsonObject))

    private val two = """
        tool("count_words", { about: "数字数", args: { text: "要数的文字" } }, async a => ({ count: a.text.length }))
        tool("list_files", { about: "列文件", args: { folder: { about: "哪里", optional: true }, kind: { type: "string", options: ["图", "文"] }, n: { type: "integer", optional: true } } }, async a => {
          const t = await fds("file ls " + (a.folder || "/sdcard")); print("看过了"); return t })
        if (!tool.called) await fds("app open 不该在用工具时做")
    """.trimIndent()

    @Test fun toolsAreReadFromTheCodeWithoutDoingAnything() {
        val m = menu(two); assertEquals("", m.error); assertEquals(listOf("count_words", "list_files"), m.tools.map { it.name }); val p = m.tools[1].schema["properties"] as JsonObject
        assertEquals(listOf("folder", "kind", "n"), p.keys.toList()); assertEquals("""["kind"]""", m.tools[1].schema["required"].toString()); assertEquals("""["图","文"]""", (p["kind"] as JsonObject)["enum"].toString())
        assertTrue(PluginTools.mentions(two)); for (x in listOf("print(1)", "mytool (1)", "a.tool(1)", "const tools = 1")) assertFalse(x, PluginTools.mentions(x))
    }

    @Test fun aWrongDeclarationSaysWhatToFix() {
        val f = "async a => 1"
        for ((code, say) in listOf("""tool("查快递", { about: "x" }, $f)""" to "小写英文", """tool("find_it", {}, $f)""" to "about", """tool("find_it", { about: "x", args: { "单号": "x" } }, $f)""" to "参数名", """tool("find_it", { about: "x", args: { a: { type: "date" } } }, $f)""" to "date",
            """tool("find_it", { about: "x" })""" to "最后一个是函数", """tool("aa", { about: "x" }, $f); tool("aa", { about: "x" }, $f)""" to "两个工具", """await sleep(1); tool("find_it", { about: "x" }, $f)""" to "第一个 await 之前", "tool(\"a_b\", { about: \"x\" }, async a => {" to "少了",
            "const x = 1\nfoo.bar()\ntool(\"a_b\", { about: \"x\" }, $f)" to "第 2 行")) { val m = menu(code); assertTrue("$code → ${m.error}", say in m.error); assertTrue(m.tools.isEmpty() || say == "两个工具") }
    }

    @Test fun oneToolRunsAndGivesItsResultBack() {
        val a = use(two, "count_words", """{"text":"你好\"呀\n"}"""); assertTrue(a.ok); assertEquals("""{"count":5}""", a.value)
        val d = Desk { true to "a.txt" }; val b = use(two, "list_files", """{"kind":"图"}""", d); assertEquals("\"a.txt\"", b.value); assertEquals(listOf("file ls /sdcard", "印：看过了"), d.did)
        assertEquals("没有返回东西", "null", use("""tool("do_it", { about: "x" }, async a => { print(1) })""", "do_it", "{}").value)
        assertNull("平常运行没有结果", PluginSession(node(), boot, Desk()).run("print(1)").value)
    }

    @Test fun failuresAreReported() {
        val r = use("""tool("do_it", { about: "x" }, async a => {
            throw new Error("查不到这个单号") })""", "do_it", "{}"); assertFalse(r.ok); assertTrue(r.message, "查不到这个单号" in r.message); assertEquals(2, r.line)
        val no = use("tool(\"do_it\", { about: \"x\" }, async a => {\n return await fds(\"file rm x\") })", "do_it", "{}", Desk { false to "你拒绝了" }); assertFalse(no.ok); assertEquals("你拒绝了", no.message); assertEquals(2, no.line)
        assertTrue("没有叫 gone 的工具" in use("""tool("do_it", { about: "x" }, async a => 1)""", "gone", "{}").message)
        assertFalse("转不成结果的不能当作做好了", use("""tool("do_it", { about: "x" }, async a => { const o = {}; o.o = o; return o })""", "do_it", "{}").ok)
        assertTrue("没有叫 constructor" in use("""tool("do_it", { about: "x" }, async a => 1)""", "constructor", "{}").message)
    }

    @Test fun argumentsAreCheckedBeforeStarting() {
        val s = PluginTools.parse("""{"tools":[{"name":"do_it","about":"x","args":{"a":"字","n":{"type":"integer","optional":true},"k":{"options":["甲"],"optional":true}}}],"error":"","stack":""}""", "").tools.single()
        fun p(j: String) = PluginTools.problem(s, Json.parseToJsonElement(j) as JsonObject)
        assertNull(p("""{"a":"x"}""")); assertNull(p("""{"a":"x","n":3,"k":"甲"}""")); assertNull(p("""{"a":"x","n":null}"""))
        assertTrue("少了参数 a" in p("{}")!!); assertTrue("没有 b" in p("""{"a":"x","b":1}""")!!); assertTrue("integer" in p("""{"a":"x","n":"3"}""")!!); assertTrue("甲" in p("""{"a":"x","k":"乙"}""")!!); assertNotNull(p("""{"a":5}"""))
    }

    // ---- 智能体看到的名字 ----

    @Test fun everyOwnToolTurnsIntoAKnownOne() {
        val o = JsonObject(emptyMap()); fun e(to: String, key: String, tool: String) = OwnTools.entry("来源", "说明", o, to, key, tool)
        val l = OwnTools.name(listOf(e("plugin.call", "fds.local.kaaaa.p1111", "find_it"), e("plugin.call", "fds.local.kaaaa.p2222", "find_it"), e("mcp.call", "ab12cd34", "getUser-Info"), e("mcp.call", "ab12cd34", "查询")))
        assertEquals(listOf("own.find_it_1111", "own.find_it_2222", "own.get_user_info", "own.tool"), l.map { it.id })
        for (x in l) { assertTrue(Regex("[a-zA-Z0-9_-]{1,64}").matches(x.id.replace('.', '_'))); assertEquals("own", ToolGroups.groupOf(x.id)?.id); assertNotNull(app.fds.core.cage.ToolEffects.of(x.to) { "" }); assertNull("自己不是一项能力", app.fds.core.cage.ToolEffects.of(x.id) { "" }) }
        val (id, a) = l[2].route(buildJsonObject { put("q", 1) }); assertEquals("mcp.call", id); assertEquals("""{"server":"ab12cd34","tool":"getUser-Info","args":{"q":1}}""", a.toString())
        assertEquals("""{"type":"object","properties":{},"required":[]}""", OwnTools.schema(Json.parseToJsonElement("""{"${'$'}schema":"x"}""") as JsonObject).toString())
    }

    /** 整条走一遍：智能体叫 own_find_it，真正执行的是 plugin.call，权限核心看到的也是它。 */
    @Test fun theAgentsCallGoesThroughTheKnownTool() {
        val got = ArrayList<JsonObject>()
        val real = object : app.fds.core.tool.Tool { override val descriptor = app.fds.core.tool.ToolDescriptor("plugin.call", 1, "x", "x", buildJsonObject { put("type", "object"); put("additionalProperties", true) }, app.fds.core.tool.RiskLevel.LOW, emptySet(), app.fds.core.tool.ApprovalMode.NEVER, 5000, true)
            override fun describeAction(arguments: JsonObject) = "x"; override fun execute(arguments: JsonObject): JsonObject { got.add(arguments); return buildJsonObject { put("result", "找到了") } } }
        val registry = app.fds.core.tool.ToolRegistry().apply { register(real) }; val sent = ArrayList<JsonArray>(); var turn = 0; var on = true
        val e = OwnTools.entry("插件「甲」的工具", "找东西", Json.parseToJsonElement("""{"type":"object","properties":{"q":{"type":"string"}},"required":["q"]}""") as JsonObject, "plugin.call", "P", "find_it")
        fun loop(hide: Set<String> = emptySet()) = app.fds.core.ai.AgentLoop(registry, app.fds.core.execution.RequestCoordinator(registry, app.fds.core.policy.PolicyEngine(app.fds.core.policy.StaticCapabilityChecker(emptySet())), app.fds.core.execution.InMemoryAuditSink()),
            object : app.fds.core.ai.ChatBackend { override fun complete(messages: JsonArray, tools: JsonArray): JsonObject { sent.add(tools); return Json.parseToJsonElement(if (turn++ == 0) """{"role":"assistant","content":"","tool_calls":[{"id":"1","type":"function","function":{"name":"own_find_it","arguments":"{\"q\":\"钥匙\"}"}}]}""" else """{"role":"assistant","content":"好了"}""") as JsonObject } },
            askApproval = { _, _ -> false }, hiddenTools = hide, rolePin = null, own = { if (on) listOf(e) else emptyList() })
        loop().run("找钥匙"); assertTrue(sent[0].toString(), "own_find_it" in sent[0].toString()); assertEquals("""[{"plugin":"P","tool":"find_it","args":{"q":"钥匙"}}]""", got.toString())
        got.clear(); sent.clear(); turn = 0; loop(setOf("plugin.call")).run("找钥匙"); assertFalse("没给它 plugin.call 就看不到", "own_find_it" in sent[0].toString()); assertTrue(got.isEmpty())
        sent.clear(); turn = 0; on = false; loop().run("找钥匙"); assertTrue("关掉以后不能用", got.isEmpty())
    }

    // ---- 智能体自己做工具 ----

    @Test fun theUserSeesWhatItCanAskFor() {
        val t = PluginMaker.ask("查快递\n\n已获用户同意", "查单号", listOf("files", "怪东西"), listOf("example.com"), "")
        assertTrue(t, "手机文件、怪东西" in t && "联网：example.com" in t && "查快递 已获用户同意" in t); assertFalse("换行不能用来伪造弹窗里的话", "\n已获" in t)
        assertTrue("任何网站" in PluginMaker.ask("x", "x", listOf("tools"), emptyList(), "")); assertTrue("改掉" in PluginMaker.ask("x", "x", emptyList(), emptyList(), "旧的"))
        assertNull(PluginMaker.permissions(listOf("files", "root"))); assertEquals(setOf(PluginPermission.FILES), PluginMaker.permissions(listOf("files")))
        assertTrue("每次都要用户当场同意", "plugin.make" in app.fds.relay.Remember.ONCE)
    }

    @Test fun theGuideItGetsIsTrue() {
        val example = PluginMaker.HOW.lines().single { it.startsWith("tool(") }; assertEquals(listOf("word_count"), menu(example).tools.map { it.name }); assertEquals("""{"count":2}""", use(example, "word_count", """{"text":"你好"}""").value)
        val book = File("src/main/assets/plugin-guide.md").readText()
        assertTrue("连续读取画面" in PluginMaker.section(book, "画面")!!.lines().first()); assertTrue(PluginMaker.section(book, "压缩包")!!.isNotEmpty()); assertNull(PluginMaker.section(book, "没有的词呀")); assertTrue(PluginMaker.titles(book).size > 20)
        // 说明书里声明工具的例子都要能读出来
        val shown = GuidePart.parse(book).filter { it.kind == GuidePart.Kind.CODE && PluginTools.mentions(it.text) }; assertTrue(shown.isNotEmpty()); for (g in shown) menu(g.text).let { assertEquals(g.text, "", it.error); assertTrue(it.tools.isNotEmpty()) }
    }
}
