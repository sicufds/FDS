package app.fds

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 1.9.110：FDS 自己的页面直达。以前 AI（包括外部连接进来的 Claude）要到「能力测试」，
 * 得回桌面一屏屏找 FDS 图标、再点底栏、再找入口，每一步问一次模型。现在一条命令就到。
 */
object FdsNav {
    /** 主界面要切到哪一页 / 打开哪个面板；主界面处理完清成 null。 */
    val pending = mutableStateOf<String?>(null)
    /** 「本机」页自己管的面板（密钥、自检、功能说明、一键设置）。 */
    val sub = mutableStateOf<String?>(null)

    const val EXTRA = "fds_page"

    /** 页面 id → 给 AI 看的说明。旧地址一直有效，改版只换说明和去处。 */
    val PAGES = linkedMapOf(
        "act" to "行动页（发布任务）",
        "chat" to "智能体页（对话、群聊）",
        "tools" to "工具页（插件、Python、浏览器、GitHub）",
        "me" to "本机页（模型、密钥、系统授权、文件、外观）",
        "records" to "行动页的记录（任务、改动、拦截）",
        "bench" to "能力测试",
        "model" to "模型与接入方式",
        "wallet" to "密钥管理",
        "undo" to "撤回改动",
        "selfcheck" to "一键自检",
        "setup" to "一键设置（系统权限和后台运行）",
        "caps" to "FDS 功能说明",
        "relay" to "外部 AI 连接",
        "team" to "AI 团队",
        "wf" to "定时任务和工作流",
        "webtools" to "我的工具",
        "gh" to "GitHub",
        "env" to "编程环境与开发模式",
        "toolbox" to "权限管理（各智能体的权限）",
        "system" to "系统授权",
        "shizuku" to "高级权限",
        "memory" to "记忆",
        "demo" to "体验演示",
        "log" to "日志",
        "term" to "实时终端",
        "about" to "关于"
    )

    /** 由 SettingsPage 自己打开的面板。 */
    val SUB = setOf("wallet", "selfcheck", "setup", "caps")

    /** 每个地址属于底部哪一页：直达时先切到那一页，返回时也回到那里。 */
    fun home(page: String): Int = when (page) {
        "act", "wf" -> Tab.ACT
        "records", "undo", "log", "term" -> Tab.RECORDS
        "chat", "relay", "team", "memory", "toolbox" -> Tab.AGENTS
        "tools", "webtools", "gh", "env" -> Tab.TOOLS
        else -> Tab.DEVICE
    }

    fun open(c: Context, page: String) {
        val i = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra(EXTRA, page)
        c.startActivity(i)
    }

    /** MainActivity 收到 intent 时调用。 */
    fun take(i: Intent?) {
        val p = i?.getStringExtra(EXTRA)?.trim().orEmpty()
        if (p.isEmpty()) return
        i?.removeExtra(EXTRA)
        if (p in SUB) sub.value = p
        pending.value = p
    }
}

/** 主界面的页号。前四个在底部；其余从它们进入。数字沿用旧的，已有的自定义图标不会错位。 */
internal object Tab {
    const val ACT = 0; const val INBOX = 1; const val DEVICE = 3; const val RIGHTS = 4; const val TASK = 5; const val AGENTS = 6; const val TERM = 7; const val RECORDS = 8
    const val SUB = 9; const val FOCUS = 11; const val TOOLS = 12; const val SYSTEM = 13

    /** 打开的是 tab 时，底部哪一个亮着。from：从哪一页进来的。 */
    fun root(tab: Int, from: Int): Int = when (tab) {
        AGENTS, TOOLS, DEVICE, ACT -> tab
        RIGHTS, TERM, INBOX, FOCUS, SYSTEM -> if (from in listOf(RIGHTS, TERM, INBOX, FOCUS, SYSTEM)) ACT else root(from, ACT)
        SUB -> DEVICE
        else -> ACT
    }
}

/** 底部四页：谁来做、在做什么、用什么做、手机本身怎么设置。 */
internal val MAIN_TABS = listOf(Tab.AGENTS to "智能体", Tab.ACT to "行动", Tab.TOOLS to "工具", Tab.DEVICE to "本机")

/** fds.open：直接打开 FDS 的某一页或某个面板（不用回桌面找图标、不用点底栏）。 */
class FdsOpenTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "fds.open",
        version = 1,
        name = "打开 FDS 的某一页",
        description = "直接跳到 FDS 自己的页面或面板，一步到位，不要回桌面找 FDS 图标。page 可选：" +
            FdsNav.PAGES.entries.joinToString("；") { it.key + "=" + it.value } + "。打开后用 screen.read 看内容。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("page", buildJsonObject { put("type", "string"); put("maxLength", 30) })
            })
            put("required", buildJsonArray { add("page") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 8_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "打开 FDS：" + (FdsNav.PAGES[pageOf(arguments)] ?: pageOf(arguments))

    private fun pageOf(a: JsonObject) = (a["page"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    override fun execute(arguments: JsonObject): JsonObject {
        val p = pageOf(arguments)
        if (p !in FdsNav.PAGES) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "unknown page, choose one of: " + FdsNav.PAGES.keys.joinToString(","))
        try { FdsNav.open(appContext, p) } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused to bring FDS to the front")
        }
        // 等 FDS 到前台（最多 3 秒）
        var front = ""
        for (i in 0 until 15) {
            Thread.sleep(200)
            front = try { app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString().orEmpty() } catch (e: Exception) { "" }
            if (front == appContext.packageName) break
        }
        return buildJsonObject {
            put("page", p)
            put("title", FdsNav.PAGES[p] ?: p)
            put("verified", front == appContext.packageName)
            if (front.isNotEmpty() && front != appContext.packageName) put("front_app", front)
        }
    }
}
