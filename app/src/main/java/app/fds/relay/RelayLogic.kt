package app.fds.relay

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * Claude 连接（中转站）里不碰安卓的部分，方便在电脑上测试。
 * Claude 那边的工具名 → FDS 自己的工具 id 和参数。
 */
object RelayLogic {
    data class Mapped(val toolId: String, val args: JsonObject)

    /**
     * 1.9.59：FDS = 给 AI 用的安卓工具箱 + 说明书。接进来的别家 AI 第一眼看到的是这份说明：
     * 怎么调、先查做法、路径规则、核心工具写全，技能包按组列名字；已合并的旧工具不列（叫旧名仍能用）。
     */
    fun toolGuide(all: List<app.fds.core.tool.ToolDescriptor>): String {
        val G = app.fds.core.ai.ToolGroups
        fun params(d: app.fds.core.tool.ToolDescriptor) = (d.inputSchema["properties"] as? JsonObject)?.keys?.joinToString(",").orEmpty()
        fun line(d: app.fds.core.tool.ToolDescriptor, full: Boolean): String {
            val desc = if (full) d.description.take(900) else d.description.substringBefore('。').take(60)
            val p = params(d)
            return d.id + (if (d.readOnly) " [只读]" else "") + " — " + d.name + "：" + desc + (if (p.isNotEmpty()) " 参数($p)" else "")
        }
        val visible = all.filter { it.id != "debug.echo" && it.id !in LOCAL_ONLY && G.groupOf(it.id)?.id != G.LEGACY }
        val sb = StringBuilder()
        sb.append("FDS：给 AI 用的安卓手机工具箱。用 fds_call 调用：{\"tool\": id, \"args\": {...}}。多数工具会先在手机上问用户，用户可以勾选本次连接不再询问；计算器直接可用。\n")
        sb.append("\n【最省事的用法：fds 命令】手机上的文件、应用、屏幕、撤回都用它，不用先看下方的工具。\n")
        sb.append("fds_call {\"tool\":\"fds\",\"args\":{\"command\":\"fds file ls /sdcard/Download\"}}\n")
        sb.append("每条命令的结果都写明做了什么，不用每步再读一遍确认。整理文件直接用 file 命令，不要打开文件管理器去点。\n")
        sb.append(app.fds.core.command.FdsCommand.help()).append('\n')
        sb.append("\n【其他工具怎么用】\n")
        sb.append("1. methods 的 task 写 fds.help 通读环境与权限手册，写具体任务查做法。缺可申请的开关可用 perm.request。\n")
        sb.append("2. 手机中的文件用上方的 fds file。工作区、收集箱、我的文件用 file.read/write/edit/list/op，路径：工作区直接写 files/a.csv；手机存储写 手机:Download/a.txt；收集箱写 收集箱:名字；我的文件写 我的文件:名字。\n")
        sb.append("3. 处理数据、算数、批量改文件：先 file.op import 进工作区，用 code.exec 跑 Python，做好再 file.op export 存回手机。\n")
        sb.append("4. 改文件前先读原文；说「做好了」前亲眼验证。付款、输密码、替用户发消息一律不做。\n")
        sb.append("5. 用户没及时回应弹窗时，请求会留 10 分钟，输出里有编号；用 fds wait <编号> 等结果，不要重复提交。\n")
        sb.append("\n【核心工具】\n")
        val other = setOf("life.note", "media.control", "debug.needs_approval", "image.gen", "vision.detect")
        visible.filter { G.groupOf(it.id) == null && it.id !in other }.forEach { sb.append(line(it, true)).append('\n') }
        sb.append("\n【技能包】需要时直接调；参数不清楚先调一次看报错中的说明\n")
        for (g in G.ALL) {
            val ds = visible.filter { G.groupOf(it.id)?.id == g.id }
            if (ds.isEmpty()) continue
            sb.append("◆ ").append(g.title).append('\n')
            ds.forEach { sb.append("  ").append(line(it, false)).append('\n') }
        }
        visible.filter { it.id in other }.takeIf { it.isNotEmpty() }?.let { os ->
            sb.append("◆ 其它（生图、识别物体、媒体控制、陪伴日记）\n")
            os.forEach { sb.append("  ").append(line(it, false)).append('\n') }
        }
        sb.append("\n旧工具名（fs.*、code.read/write/edit、ws.*、inbox.*、memory.save 等）仍然能用，但请用上方的统一工具。\n")
        return sb.toString()
    }

    /** 只能看、不能改的命令入口。 */
    const val READ_ONLY = "fds_read"

    /** 是 fds 命令就返回命令原文，否则返回 null。也认把整条命令直接写在 tool 里的写法。 */
    fun command(tool: String, args: JsonObject): String? {
        fun line(a: JsonObject?) = (a?.get("command") as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (tool == "fds" || tool == READ_ONLY) return line(args)
        if (tool != "fds_call") return null
        val (id, a) = generic(args)
        return when { id == "fds" -> line(a); id.startsWith("fds ") || id.startsWith("fds\n") -> id; else -> null }
    }

    /** fds_call 的工具名和参数。有的模型按自己的习惯写成 name、arguments，意思一样，照样认。 */
    private fun generic(args: JsonObject): Pair<String, JsonObject?> =
        ((args["tool"] ?: args["name"]) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() to ((args["args"] ?: args["arguments"]) as? JsonObject)

    /** 应用名或包名 → 候选。写全名就只有一个；写一部分时把含它的都列出来，受保护的应用不列。 */
    fun matchApps(apps: List<Pair<String, String>>, name: String, hidden: (String) -> Boolean): List<Pair<String, String>> {
        val n = name.trim(); if (n.isEmpty()) return emptyList()
        apps.firstOrNull { it.second == n }?.let { return listOf(it) }
        apps.filter { it.first.equals(n, ignoreCase = true) }.takeIf { it.isNotEmpty() }?.let { return it }
        return apps.filter { it.first.contains(n, ignoreCase = true) && !hidden(it.second) }
    }

    /** 返回 null 表示参数不对，错误原因放在 error 里。 */
    class Result(val mapped: Mapped?, val error: String?)

    fun map(tool: String, args: JsonObject, findPackage: (String) -> String?): Result {
        return when (tool) {
            "screen_read" -> Result(Mapped("screen.read", buildJsonObject { }), null)
            "screen_tap" -> {
                val text = (args["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val x = (args["x"] as? JsonPrimitive)?.doubleOrNull
                val y = (args["y"] as? JsonPrimitive)?.doubleOrNull
                when {
                    text.isNotEmpty() -> Result(Mapped("screen.tap", buildJsonObject { put("text", text.take(100)) }), null)
                    x != null && y != null && x >= 0 && y >= 0 ->
                        Result(Mapped("screen.tap_point", buildJsonObject { put("x", x.toInt()); put("y", y.toInt()) }), null)
                    else -> Result(null, "要给 text（屏幕上的文字），或者同时给 x 和 y")
                }
            }
            "open_app" -> {
                val name = (args["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) return Result(null, "要给 name（应用名）")
                val pkg = findPackage(name) ?: return Result(null, "手机上找不到叫“$name”的应用")
                Result(Mapped("device.open_app", buildJsonObject { put("package", pkg) }), null)
            }
            // 中转站清单里的看图入口；1.9.283 起由手机端实现
            "view_image" -> {
                val path = (args["path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (path.isEmpty()) return Result(null, "要给 path（图片路径）")
                Result(Mapped("image.view", buildJsonObject { put("path", path); (args["max_side"] as? JsonPrimitive)?.doubleOrNull?.let { put("max_side", it.toInt()) } }), null)
            }
            // 通用入口：Claude 可以用 FDS 的任何工具（先用 fds_tools 查有哪些）
            "fds_call" -> {
                val (id, a) = generic(args)
                if (id.isEmpty()) return Result(null, "要给 tool（FDS 工具 id，用 fds_tools 查）")
                Result(Mapped(id, a ?: buildJsonObject { }), null)
            }
            else -> Result(null, "没有这个工具：$tool")
        }
    }

    /**
     * 应用名 → 包名。apps 是 (显示名, 包名)。
     * 顺序：包名完全一样 → 名字完全一样 → 名字包含它（取名字最短的那个）。
     */
    fun pickPackage(apps: List<Pair<String, String>>, name: String): String? {
        val n = name.trim()
        if (n.isEmpty()) return null
        apps.firstOrNull { it.second == n }?.let { return it.second }
        apps.firstOrNull { it.first.equals(n, ignoreCase = true) }?.let { return it.second }
        return apps.filter { it.first.contains(n, ignoreCase = true) }.minByOrNull { it.first.length }?.second
    }

    /** 这些工具每次都问（创始人定的：跑代码、读文档、改图、问别的 AI、root、删文件、下载）。 */
    val ALWAYS_ASK = setOf(
        "code.run", "code.exec", "code.phone", "doc.read", "image.edit", "ai_app.ask",
        "root.shell", "root.debloat", "fs.delete", "web.download", "browser.upload", "browser.download", "store.search", "inbox.clear"
    )

    /** 只给手机里的 AI 用的工具：外部 AI 调用一定被拒，就不列给它看。 */
    private val LOCAL_ONLY = app.fds.plugin.PluginTool.IDS + "compute.python" + "mcp.call"

    /** 中转站一次最多等手机 110 秒：会等很久的工具（如 gh.runs 的 wait_seconds）压到 80 秒内，多看几次就行。 */
    fun fitTimeout(m: Mapped): Mapped {
        // dev.ship 默认要等 300 秒构建，远程调用一定超时、被误报成「可能没点允许」。
        // 推送之后最多等 45 秒就返回 running，远程 AI 再用 gh.runs / action=status 看。
        if (m.toolId == "dev.ship") {
            val w = (m.args["wait_seconds"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            if (w != null && w <= 45) return m
            return Mapped(m.toolId, JsonObject(m.args + ("wait_seconds" to JsonPrimitive(45))))
        }
        if (m.toolId != "gh.runs") return m
        val w = (m.args["wait_seconds"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return m
        if (w <= 80) return m
        return Mapped(m.toolId, JsonObject(m.args + ("wait_seconds" to JsonPrimitive(80))))
    }

    /** 断线后等几秒再连：2、4、8……最多 60 秒。 */
    fun backoffSeconds(failures: Int): Long {
        val f = failures.coerceIn(0, 5)
        return minOf(60L, 2L shl f)
    }

    /**
     * 工具结果交给外部 AI 前的最后一步。有的 AI 用代码调工具、用代码拆结果，所以：
     * - 再长也必须是完整的 JSON：缩短的是里面最长的那一项，并写明缩到哪、怎么接着读。以前从中间切断，代码一解析就失败，拿到空的。
     * - 正文不叫 content：外层协议的字段就叫 content，里面再来一个同名的，容易拆错一层。
     */
    fun deliver(s: String, max: Int = 20_000): String {
        val o = if (!s.startsWith("{")) null else try { kotlinx.serialization.json.Json.parseToJsonElement(s) as? JsonObject } catch (e: Exception) { null }
        if (o == null) return clip(s, max)
        val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        for ((k, v) in o) out[if (k == "content" && "text" !in o) "text" else k] = v
        fun size() = JsonObject(out).toString().length
        if (size() <= max) return JsonObject(out).toString()
        val first = HashMap<String, kotlinx.serialization.json.JsonElement>()
        for (i in 0 until 12) {
            val over = size() - (max - 300); if (over <= 0) break
            val (k, v) = out.entries.maxBy { it.value.toString().length }
            val len = v.toString().length; val part = (len - over).coerceAtLeast(0).toDouble() / len
            out[k] = when {
                v is JsonPrimitive && v.isString -> JsonPrimitive(v.content.take((v.content.length * part).toInt()).let { t ->
                    val whole = t.substringBeforeLast('\n', "")
                    if (whole.length > t.length / 2) whole else if (t.isNotEmpty() && t.last().isHighSurrogate()) t.dropLast(1) else t })
                v is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(v.take((v.size * part).toInt()))
                else -> JsonPrimitive("（过长，没有给出）")
            }
            first.putIfAbsent(k, v)
        }
        val notes = first.map { (k, v) -> val now = out.getValue(k)
            if (v is kotlinx.serialization.json.JsonArray) "$k 只给了前 ${(now as? kotlinx.serialization.json.JsonArray)?.size ?: 0} 项，共 ${v.size} 项，请缩小范围再查"
            else if (v is JsonPrimitive && v.isString && now is JsonPrimitive) {
                // 带行号的正文：直接给出下一段从哪一行开始
                val line = Regex("(\\d+)\\|").matchAt(now.content.substringAfterLast('\n'), 0)?.groupValues?.get(1)?.toIntOrNull()
                val whole = v.content.startsWith(now.content + "\n")
                if (line != null && whole) "$k 过长，只给到第 $line 行，接着读用 from_line=${line + 1}"
                else "$k 过长，只给了前 ${now.content.length} 字，共 ${v.content.length} 字"
            } else "$k 过长，没有给出" }
        out["cut"] = JsonPrimitive(notes.joinToString("；"))
        val r = JsonObject(out).toString()
        return if (r.length <= max) r else buildJsonObject { put("cut", "结果过长（${s.length} 字），没法给出，请缩小范围再查") }.toString()
    }

    /** 给 AI 的结果不要太长。 */
    fun clip(s: String, max: Int = 8000): String = if (s.length <= max) s else s.take(max) + "…（后面省略了 " + (s.length - max) + " 字）"
}
