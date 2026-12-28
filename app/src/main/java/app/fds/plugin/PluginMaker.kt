package app.fds.plugin

import android.content.Context
import app.fds.FdsApp
import app.fds.core.cage.NotificationFrame
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 手机里的智能体自己做工具：先看写法、检查代码（都不用问），再请用户同意留下来。
 * 同意的是「留着并允许手机里的智能体用」，不是里面的操作：做出来的插件从 Z 级开始，每一步照样过权限。
 */
internal class PluginMaker private constructor(context: Context, private val make: Boolean) : Tool {
    private val c = context.applicationContext
    override val descriptor = if (make) ToolDescriptor(id = "plugin.make", version = 1, name = "做一个自己的工具",
        description = "把一段 JavaScript 做成以后一直能用的工具，用户同意后留下来，之后像自带工具一样直接调用。现成工具做不到、而且以后还会用到时才做；只用一次的直接用 code.exec。" +
            "写之前先用 plugin.guide 看写法，写好后用 plugin.guide 的 code 检查，没有错再交。改已有的：replace 写它的名字，代码要给完整的。",
        inputSchema = schema(mapOf("title" to ("string" to "插件的名字，给用户看，中文"), "about" to ("string" to "一句话说明它做什么，给用户看"), "code" to ("string" to "完整代码，里面用 tool(…) 声明工具"),
            "permissions" to ("array" to "要用的能力：files 手机文件、apps 打开应用、screen 屏幕、model 本地模型、tools 其他工具。不用的不要写"),
            "sites" to ("array" to "要联网的网站，如 example.com。不联网就不写"), "replace" to ("string" to "要改的插件的名字，只能改你以前做的")), listOf("title", "about", "code")),
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.ALWAYS, timeoutMs = 60_000, readOnly = false)
    else ToolDescriptor(id = "plugin.guide", version = 1, name = "怎么写插件工具",
        description = "看怎么写插件工具，或检查写好的代码。什么都不填：给出写法；topic：看说明书里的某一节（如 屏幕、压缩包、联网、模型）；plugin：看你以前做的那个插件现在的代码；code：检查代码，列出里面声明的工具或哪里写错了，不会真的运行。",
        inputSchema = schema(mapOf("topic" to ("string" to "说明书里的一节"), "plugin" to ("string" to "插件的名字"), "code" to ("string" to "要检查的完整代码")), emptyList()),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 30_000, readOnly = true)

    private fun s(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun l(a: JsonObject, k: String) = (a[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    override fun describeAction(arguments: JsonObject): String = if (!make) "看插件工具的写法" else ask(s(arguments, "title"), s(arguments, "about"), l(arguments, "permissions"), l(arguments, "sites"), s(arguments, "replace"))

    override fun execute(arguments: JsonObject): JsonObject {
        val app = c as? FdsApp ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "FDS 还没准备好")
        PluginTool.person(app) ?: throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "只有用户在手机上直接交代的任务，才能做工具。")
        fun find(name: String): Plugins.Plugin { val all = Plugins.all(c).filter { it.mine && it.ai }
            return all.firstOrNull { it.id == PluginAi.match(all.map { p -> p.id to p.manifest.title }, name) } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有找到你做过的这个插件。你做过的有：${all.joinToString("、") { it.manifest.title }.ifEmpty { "（没有）" }}。用户自己写的和导入的不能改") }
        val code = s(arguments, "code")
        if (!make) return NotificationFrame.markClear(when {
            code.isNotBlank() -> buildJsonObject { val m = PluginTools.read(c, code); check(code, m)?.let { put("ok", false); put("error", it) } ?: run { put("ok", true); put("tools", JsonArray(m.tools.map(::line))) } }
            s(arguments, "plugin").isNotBlank() -> find(s(arguments, "plugin")).let { p -> buildJsonObject { put("plugin", p.manifest.title); put("about", p.manifest.summary); put("permissions", JsonArray(p.manifest.permissions.map { JsonPrimitive(it.key) })); put("sites", JsonArray(p.manifest.sites.map { JsonPrimitive(it) })); put("code", Plugins.code(c, p.id)) } }
            else -> { val book = c.assets.open("plugin-guide.md").use { it.readBytes().decodeToString() }; val t = s(arguments, "topic").trim()
                buildJsonObject { if (t.isEmpty()) put("guide", HOW) else section(book, t)?.let { put("guide", it) } ?: put("topics", JsonArray(titles(book).map { JsonPrimitive(it) })) } }
        })
        val menu = PluginTools.read(c, code); check(code, menu)?.let { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "$it。没有保存，改好后重新交") }
        val asks = permissions(l(arguments, "permissions")) ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "permissions 只能写：${PluginPermission.values().joinToString("、") { it.key }}")
        val sites = PluginManifest.sites(l(arguments, "sites").joinToString(" ")) ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "sites 写成 example.com 这样，最多 ${PluginManifest.MAX_SITES} 个")
        val old = s(arguments, "replace").takeIf { it.isNotBlank() }?.let(::find)
        if (old != null && app.runner.plugins.has(old.id)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "它正在运行，先用 plugin.stop 停下来再改")
        val p = try { Plugins.keep(c, old, s(arguments, "title").ifBlank { "工具" }, s(arguments, "about"), asks, sites, code) } catch (e: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message ?: "没有保存") }
        PluginTools.of(c, p)
        return NotificationFrame.markClear(buildJsonObject { put("plugin", p.manifest.title); put("tools", JsonArray(menu.tools.map(::line)))
            put("note", "已经留下来了，下一步起可以直接调用这些工具。先真的用一次，确认结果对了再告诉用户做好了；不对就用 replace 改。用户在「设置 → 插件与扩展」里能看代码、关掉或删除。") })
    }

    private fun line(t: PluginTools.Spec) = buildJsonObject { put("name", OwnTools.PREFIX_NAME + t.name); put("about", t.about); put("parameters", t.schema) }

    companion object {
        val IDS = setOf("plugin.guide", "plugin.make")
        fun all(c: Context) = listOf(PluginMaker(c, false), PluginMaker(c, true))

        private fun schema(props: Map<String, Pair<String, String>>, need: List<String>) = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { for ((k, v) in props) put(k, buildJsonObject { put("type", v.first); put("description", v.second)
                if (v.first == "array") put("items", buildJsonObject { put("type", "string") }) else put("maxLength", if (k == "code") PluginManifest.MAX_CODE else 300) }) })
            put("required", buildJsonArray { need.forEach { add(it) } }); put("additionalProperties", false)
        }

        fun permissions(keys: List<String>): Set<PluginPermission>? = keys.map { PluginPermission.of(it.trim()) ?: return null }.toSet()

        private fun check(code: String, m: PluginTools.Menu): String? = when {
            m.error.isNotEmpty() -> m.error
            m.tools.isEmpty() -> "代码里没有用 tool(…) 声明工具"
            else -> null
        }

        /** 弹窗里的话。写的是它能申请什么，不替智能体说好话；认不出的权限照原样写出来，后面会被拒绝。 */
        fun ask(title: String, about: String, permissions: List<String>, sites: List<String>, replace: String): String {
            fun clean(t: String, n: Int) = t.replace(Regex("\\s+"), " ").trim().take(n)
            val asks = permissions.map { PluginPermission.of(it.trim())?.label ?: it.take(20) }
            return (if (replace.isBlank()) "做一个工具「${clean(title, 48)}」留着以后用" else "改掉以前做的工具「${clean(replace, 48)}」") + "\n它自己说的用途：${clean(about, 120)}" +
                "\n它可以申请：" + asks.joinToString("、").ifEmpty { "不用手机权限" } + "\n联网：" + (if (PluginPermission.TOOLS.key in permissions) "任何网站" else sites.joinToString("、") { it.take(60) }.take(300).ifEmpty { "不联网" }) +
                "\n同意后手机里的智能体可以随时用它。它从「每一步都问你」开始，你能在「插件与扩展」里看代码、关掉或删除。"
        }

        fun titles(book: String) = book.lines().filter { it.startsWith("## ") }.map { it.drop(3).substringAfter(". ") }
        /** 说明书里的一节：标题里有这个词的优先，其次是内容里提得最多的。 */
        fun section(book: String, word: String): String? {
            val parts = ("\n" + book).split("\n## ").drop(1); val w = word.trim(); if (w.isEmpty()) return null
            return (parts.firstOrNull { w in it.lineSequence().first() } ?: parts.maxByOrNull { it.split(w).size }?.takeIf { w in it })?.take(9_000)
        }

        const val HOW = """插件工具是一段 JavaScript，在手机的隔离环境里运行，没有 fetch、setTimeout、import、document。能做的事都要通过下面这些函数，前面写 await。

最小的例子：
tool("word_count", { about: "数一段文字有多少字", args: { text: "要数的文字" } }, async a => ({ count: a.text.length }))

声明工具：tool(名字, { about, args }, async a => 结果)
- 名字只用小写英文字母、数字、下划线。about 写清楚做什么、什么时候用，以后就靠它决定用不用。
- args 的每一项写一句说明就是必填的文字；要别的写成 { about, type, optional: true, options: ["甲", "乙"] }，type 可以是 string、number、integer、boolean、object、array（文字清单）。
- 函数返回的东西就是结果，文字、数字、对象、清单都行。失败就 throw new Error("原因")，不要返回假的结果。
- tool(…) 写在最前面，在第一个 await 之前。每次调用都从头跑一遍代码，变量不会留到下次；要留的用 store。
- 工具外面的代码每次也会执行，不要在外面做事。

能用的函数：
- await fds("file ls /sdcard/Download")：fds 命令，得到文字；await fds.json("…") 得到对象。要 files / apps / screen 权限。
- await fds.tool("web.fetch", { url: "https://example.com/x" })：联网读网页或接口，得到对象，正文在里面。网站要写进 sites。
- await fds.tool("工具 id", { 参数 })：FDS 的其他工具，要 tools 权限；await fds.tools("词") 查有哪些。
- await store.get("名字", 默认值)、await store.set("名字", 值)：下次还在。
- await sleep(秒)；print(内容)：写进输出；quote(文字)：给命令里的名字加引号。
- 屏幕、点按、图片、压缩包、本地模型：用 plugin.guide 的 topic 看对应的一节。

权限只写真的要用的。每一步仍会按用户给的信任级别判断，用户拒绝了就把原因 throw 出去，不要换办法绕过。不要做付款、输入密码、替用户发消息的工具。"""
    }
}
