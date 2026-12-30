package app.fds.tools.device

import android.content.Context
import app.fds.Projects
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** project：项目工作台。把一个大目标拆成步骤清单，记录进度，把中间素材存进项目文件夹。只动 FDS 自己的文件夹，不需要批准。 */
class ProjectTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "project", version = 1, name = "项目工作台",
        description = "管理项目：短的（做视频、做 PPT、办活动）和超长期的（做一整个 App、文字游戏推演、模组长期平衡）。action：" +
            "create（title、goal、kind=general/app/story/balance，不给 steps 就用模板的起步步骤；steps 每项写成“阶段|ai: …”，谁来做：ai/app/user/fds）；" +
            "list；brief（project，长期项目开工先读它，只有简报、下一步、最近决定和进展）；read（完整步骤清单）；" +
            "step（project、step=第几步、status=todo/doing/done/blocked、note）；add_step（project、text）；rename（project、text=新名字）；set_steps（project、steps=整份新清单，重新规划/拆细/调顺序时用，同名步骤保留状态）；note；save_file（project、name、text）；" +
            "files（看素材文件夹里有什么，包括用户导入的资料）；read_file（name，读文字/Word/Excel/PPT/PDF/图片/zip/epub 的内容；step=从第几个字接着读，PDF 是从第几页）；" +
            "spec（读设定；给 text 就整份替换，给 name 只读含这个词的那一节）；state（读状态；给 text 就整份替换，比如角色属性、参数表）；" +
            "decide（text=决定了什么，note=为什么）；log（text=这段做了什么）；set_brief（text，2000 字内的项目简报）；set_next（text）；" +
            "save（name=存档名，存下状态和简报）；load（name，回到存档）；fork（name=存档名，title=新路线名，从存档分出新项目）；" +
            "推演类项目还有 players（读玩家表；给 text 就替换，一行一个“名字|扮演谁|备注”）、secrets（只给主持人的秘密，读或给 text 替换；给玩家的文字里绝不能出现）、" +
            "private（name=玩家名；读这个人独有的情报，不写 name 读全部；给 text 就追加一条）。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject { put("type", "string") })
                put("project", buildJsonObject { put("type", "string"); put("maxLength", 60) })
                put("title", buildJsonObject { put("type", "string"); put("maxLength", 60) })
                put("goal", buildJsonObject { put("type", "string"); put("maxLength", 2000) })
                put("steps", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                put("step", buildJsonObject { put("type", "integer") })
                put("status", buildJsonObject { put("type", "string") })
                put("note", buildJsonObject { put("type", "string"); put("maxLength", 500) })
                put("text", buildJsonObject { put("type", "string"); put("maxLength", 30000) })
                put("kind", buildJsonObject { put("type", "string") })
                put("name", buildJsonObject { put("type", "string"); put("maxLength", 60) })
            })
            put("required", buildJsonArray { add(JsonPrimitive("action")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER,
        timeoutMs = 60_000,
        readOnly = false
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    /** 正文原样取：空格和换行也是内容。没传返回 null，和传了空的不是一回事。 */
    private fun JsonObject.body() = (this["text"] as? JsonPrimitive)?.contentOrNull

    override fun describeAction(arguments: JsonObject) = "项目工作台：" + arguments.str("action")

    // 读文件可能要认很久的字，不占锁；其余的读出来到存回去之间，不能让用户在页面上的改动插进来
    override fun execute(arguments: JsonObject): JsonObject =
        if (arguments.str("action") == "read_file") run(arguments) else synchronized(Projects) { run(arguments) }

    private fun run(arguments: JsonObject): JsonObject {
        val action = arguments.str("action")
        fun need(key: String): Projects.Project =
            Projects.find(context, key) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "未找到该项目，请先用 action=list 查看。")
        val msg: String = when (action) {
            "create" -> {
                val steps = ((arguments["steps"] as? JsonArray) ?: JsonArray(emptyList()))
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it.isNotBlank() }.take(40).map { Projects.parseStep(it) }
                val p = try { Projects.create(context, arguments.str("title"), arguments.str("goal"), steps, arguments.str("kind").ifEmpty { "general" }) }
                catch (e: IllegalStateException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message ?: "创建失败") }
                "已创建。\n" + Projects.summary(p)
            }
            "list" -> {
                val all = Projects.list(context)
                if (all.isEmpty()) "暂无项目。" else all.joinToString("\n") { p ->
                    "《${p.title}》 " + p.steps.count { it.status == "done" } + "/" + p.steps.size + " 步完成"
                }
            }
            "read" -> {
                val p = need(arguments.str("project"))
                val files = Projects.filesDir(context, p).list()?.sorted()?.joinToString("、").orEmpty()
                Projects.summary(p) + "素材文件夹：" + Projects.filesDir(context, p).absolutePath + (if (files.isNotEmpty()) "（已有：$files）" else "（空）")
            }
            "step" -> {
                val p = need(arguments.str("project"))
                val n = (arguments["step"] as? JsonPrimitive)?.intOrNull ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 step")
                val s = p.steps.getOrNull(n - 1) ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "没有第 $n 步")
                val st = arguments.str("status")
                if (st.isNotEmpty()) { if (st !in Projects.STATUS) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "status 只能是 todo/doing/done/blocked"); s.status = st }
                if (arguments.containsKey("note")) s.note = arguments.str("note")
                Projects.save(context, p)
                "已更新第 $n 步。"
            }
            "rename" -> {
                val p = need(arguments.str("project"))
                val t = arguments.str("text").ifEmpty { arguments.str("title") }.take(40)
                if (t.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "text 写新名字")
                p.title = t
                Projects.save(context, p)
                "已改名为《$t》。"
            }
            "set_steps" -> {
                val p = need(arguments.str("project"))
                val list = ((arguments["steps"] as? JsonArray) ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要给 steps（整份新清单）"))
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it.isNotBlank() }.take(60)
                if (list.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "steps 不能是空的")
                val merged = Projects.mergeSteps(p.steps, list.map { Projects.parseStep(it) })
                p.steps.clear(); p.steps.addAll(merged)
                Projects.addLog(p, "重新排了步骤（" + merged.size + " 步）")
                Projects.save(context, p)
                "步骤已换成新清单（同名步骤保留了状态和结果）。\n" + Projects.summary(p)
            }
            "add_step" -> {
                val p = need(arguments.str("project"))
                if (p.steps.size >= 60) throw ToolException(ErrorCodes.EXECUTION_FAILED, "步骤过多")
                p.steps.add(Projects.parseStep(arguments.str("text")))
                Projects.save(context, p)
                "已加到第 ${p.steps.size} 步。"
            }
            "note" -> {
                val p = need(arguments.str("project"))
                p.notes = (p.notes + "\n" + arguments.str("text")).trim().takeLast(4000)
                Projects.save(context, p)
                "已记下。"
            }
            "files" -> {
                val p = need(arguments.str("project"))
                val fs = Projects.filesDir(context, p).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
                if (fs.isEmpty()) "素材文件夹是空的。" else fs.joinToString("\n") { it.name + "（" + app.fds.ProjectFileOps.sizeText(it.length()) + "）" } +
                    "\n用 action=read_file（name=文件名，step=从第几个字开始，默认 0）读内容。"
            }
            "read_file" -> {
                val p = need(arguments.str("project"))
                val dir = Projects.filesDir(context, p)
                val f = File(dir, File(arguments.str("name")).name)
                if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有该文件，请先用 action=files 查看。")
                val ext = f.extension.lowercase()
                val stepArg = (arguments["step"] as? JsonPrimitive)?.intOrNull ?: 0
                if (ext == "pdf") {
                    val (t, total) = try { app.fds.ProjectFileOps.pdfText(f, stepArg) } catch (e: Exception) {
                        throw ToolException(ErrorCodes.EXECUTION_FAILED, "这个 PDF 无法打开（可能加了密码或已损坏）")
                    }
                    val next = stepArg + 4
                    return buildJsonObject { put("result", "（PDF 共 $total 页，这次读第 " + (stepArg + 1) + "~" + minOf(total, next) + " 页，文字是在手机上识别的，可能有错字）\n" + t +
                        (if (next < total) "\n…接着读用 step=$next" else "")) }
                }
                if (ext in app.fds.ProjectFileOps.IMAGE_EXT) {
                    val t = try { app.fds.ProjectFileOps.imageText(f) } catch (e: Exception) { null }
                    return buildJsonObject { put("result", if (t.isNullOrBlank()) "这张图里没识别出文字（你看不到画面，需要的话请用户描述一下）。" else "（图片里识别出的文字）\n" + t) }
                }
                val text = try { app.fds.ProjectFileOps.textOf(f) } catch (e: Exception) { null }
                    ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "这个文件（" + f.extension + "）读不成文字。能读的有：文字类、Word、Excel、PPT、PDF、图片（识别文字）、zip、epub。其它的请用户告诉你里面是什么。")
                val from = stepArg.coerceIn(0, maxOf(0, text.length))
                val part = text.substring(from, minOf(text.length, from + 8000))
                part + (if (from + 8000 < text.length) "\n…（共 " + text.length + " 字，接着读用 step=" + (from + 8000) + "）" else "")
            }
            "save_file" -> {
                val p = need(arguments.str("project"))
                val name = arguments.str("name").replace(Regex("[^\\w.\\-\\u4e00-\\u9fa5]"), "_").trim('.').ifEmpty { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少文件名") }
                val text = arguments.body() ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 text（正文），未保存。确实要存空文件时写 text=\"\"")
                val dir = Projects.filesDir(context, p); val old = File(dir, name)
                if (old.isFile && old.length() == text.toByteArray().size.toLong() && old.readText() == text) "内容与已有文件相同，未改动：" + old.absolutePath
                else { val f = app.fds.plugin.Zips.free(dir, name); app.fds.SafeWrite.text(f, text)
                    (if (f.name != name) "已有同名文件，未覆盖，本次另存为：" else "已存到项目素材文件夹：") + f.absolutePath }
            }
            "players" -> {
                val p = need(arguments.str("project"))
                if (arguments.containsKey("text")) {
                    p.players = Projects.parsePlayers(arguments.str("text")).joinToString("\n") { it.name + "|" + it.role + "|" + it.note }
                    Projects.save(context, p); "玩家表已更新（" + Projects.parsePlayers(p.players).size + " 人）。"
                } else p.players.ifBlank { "（只有用户一个人）" }
            }
            "private" -> {
                val p = need(arguments.str("project"))
                val who = arguments.str("name")
                if (arguments.containsKey("text")) {
                    if (who.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要写 name（玩家名）")
                    p.privates[who] = ((p.privates[who] ?: "") + "\n" + arguments.str("text")).trim().takeLast(6000)
                    Projects.save(context, p); "已记到 $who 名下（只有他知道）。"
                } else if (who.isNotEmpty()) p.privates[who]?.ifBlank { null } ?: "（$who 尚未独有的情报）"
                else if (p.privates.isEmpty()) "（没有人有独有的情报）"
                else p.privates.entries.joinToString("\n\n") { "【" + it.key + " 独有】\n" + it.value }
            }
            "secrets" -> {
                val p = need(arguments.str("project"))
                if (arguments.containsKey("text")) {
                    p.secrets = arguments.body().orEmpty().take(Projects.STATE_MAX); Projects.save(context, p); "秘密已更新（只给主持人看）。"
                } else p.secrets.ifBlank { "（没有秘密）" }
            }
            "brief" -> {
                val p = need(arguments.str("project"))
                Projects.briefing(p, Projects.saves(context, p).map { it.label })
            }
            "spec" -> {
                val p = need(arguments.str("project"))
                if (arguments.containsKey("text")) {
                    p.spec = arguments.body().orEmpty().take(Projects.SPEC_MAX); Projects.save(context, p); "设定已更新（" + p.spec.length + " 字）。"
                } else {
                    val key = arguments.str("name")
                    if (key.isEmpty()) p.spec.ifEmpty { "（尚未设定）" }.take(12000)
                    else p.spec.split(Regex("(?m)^(?=#)")).filter { it.contains(key) }.joinToString("").ifEmpty { "设定里没有含“$key”的一节。" }.take(12000)
                }
            }
            "state" -> {
                val p = need(arguments.str("project"))
                if (arguments.containsKey("text")) {
                    p.state = arguments.body().orEmpty().take(Projects.STATE_MAX); Projects.save(context, p); "状态已更新。"
                } else p.state.ifEmpty { "（尚未状态）" }
            }
            "decide" -> {
                val p = need(arguments.str("project"))
                Projects.addDecision(p, arguments.str("text"), arguments.str("note")); Projects.save(context, p); "已记下这个决定。"
            }
            "log" -> {
                val p = need(arguments.str("project"))
                Projects.addLog(p, arguments.str("text")); Projects.save(context, p); "已记进展。"
            }
            "set_brief" -> {
                val p = need(arguments.str("project"))
                p.brief = arguments.str("text").take(Projects.BRIEF_MAX); Projects.save(context, p); "简报已更新（" + p.brief.length + " 字）。"
            }
            "set_next" -> {
                val p = need(arguments.str("project"))
                p.next = arguments.str("text").take(500); Projects.save(context, p); "下一步已记下。"
            }
            "save" -> {
                val p = need(arguments.str("project"))
                "已存档：" + Projects.saveSnapshot(context, p, arguments.str("name").ifEmpty { "存档" + (Projects.saves(context, p).size + 1) })
            }
            "load" -> {
                val p = need(arguments.str("project"))
                if (Projects.loadSnapshot(context, p, arguments.str("name"))) "已回到存档「" + arguments.str("name") + "」（原来的状态自动存成了“回档前…”）。"
                else throw ToolException(ErrorCodes.EXECUTION_FAILED, "没有这个存档：" + Projects.saves(context, p).joinToString("、") { it.label })
            }
            "fork" -> {
                val p = need(arguments.str("project"))
                val n = Projects.fork(context, p, arguments.str("name"), arguments.str("title"))
                    ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "没有这个存档：" + Projects.saves(context, p).joinToString("、") { it.label })
                "已分出新路线《" + n.title + "》。"
            }
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 不认识")
        }
        return buildJsonObject { put("result", msg) }
    }
}
