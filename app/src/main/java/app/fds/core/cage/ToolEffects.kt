package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.CageNetworkPolicy.Level
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** 权限类别，见 docs/FDS-CAGE.md 第 2 节。REQUEST = 只能申请，不能授予。FORBIDDEN = 任何级别都不提供。 */
enum class Cls { A, B, C1, C2, D1, D2, E1, E2, E3, E4, F, P1, P2, REQUEST, FORBIDDEN }

/** 结果或中间产物里可能带有的数据，决定交付时还要查什么。 */
internal enum class Holds { NOTIFICATION, PERSONAL, SCREEN, FILE, WEB }

/** 结果交给谁。由 Core 按可信上下文判断，不接受工具或模型自报。 */
internal enum class Recipient { ON_DEVICE, OWN_CLOUD_MODEL, EXTERNAL_AGENT, THIRD_PARTY }

/**
 * 一次调用的全部效果。每一项都要通过；main 只用于展示。
 * delegates：会产生后续步骤，本身通过不代表后续步骤通过，每一步重新判断。
 * userAccount：会用到用户本人的登录身份，不属于 E4，不能用 E4 特授代替。
 * accountService：需要 E4；账号名必须由可信代码补全，补不全就拒绝。
 * touchesFds：可能改动 FDS 自身，Core 必须另行核对对象。
 */
internal data class ToolEffect(
    val main: Cls,
    val classes: Set<Cls>,
    val network: Set<Effect> = emptySet(),
    val holds: Set<Holds> = emptySet(),
    val delegates: Boolean = false,
    val userAccount: Boolean = false,
    val accountService: String? = null,
    val touchesFds: Boolean = false
)

internal object ToolEffects {
    /** 不能当作隔离代码直接放行：Python 和 FDS 用同一个系统身份，code.run 还能指定手机里的文件。 */
    val UNISOLATED = setOf("code.run", "code.exec")

    /** 不是工具参数：由 Core 按任务实际登记的输入算出来，见 [arg]。 */
    private const val PHONE_INPUTS = "\u0000phone_inputs"
    /** 取一个参数给 [of] 用。 */
    fun arg(id: String, a: JsonObject, k: String): String = if (k == PHONE_INPUTS) (if (app.fds.core.pytask.PyTasks.phoneSources(id, a).isEmpty()) "none" else "some") else (a[k] as? JsonPrimitive)?.let { if (it is kotlinx.serialization.json.JsonNull) "" else it.content }.orEmpty()

    /** 统一入口：执行前已改写成具体工具；以原名到达 Core 时按未知处理。 */
    val ROUTED = setOf("file.read", "file.write", "file.edit", "file.list", "file.op", "memory")

    private val table = HashMap<String, ToolEffect>()
    private fun put(ids: String, main: Cls, vararg more: Cls, net: Set<Effect> = emptySet(), holds: Set<Holds> = emptySet(),
                    delegates: Boolean = false, userAccount: Boolean = false, account: String? = null, touchesFds: Boolean = false) {
        for (id in ids.split(' ')) check(table.put(id, ToolEffect(main, setOf(main) + more, net, holds, delegates, userAccount, account, touchesFds)) == null) { id }
    }

    private val GET = setOf(Effect.NETWORK)
    private val SEND = setOf(Effect.NETWORK, Effect.UPLOAD)

    init {
        // A 基础
        put("calc.eval compute.python code.js code.lua code.run methods spec.list spec.read task.steps user.ask notes.write notes.read " +
            "screen.wait diagram.draw device.get_info fds.status schedule.list schedule.remove debug.echo debug.needs_approval", Cls.A)
        put("ui.preview", Cls.A, Cls.D1, holds = setOf(Holds.FILE))
        put("perm.request workspace.request trust.request", Cls.REQUEST)
        // D1 自己的工作区和 FDS 内部数据
        put("code.read code.grep code.ls code.symbol code.check code.exec ws.zip", Cls.D1, holds = setOf(Holds.FILE))
        // Python 后台任务：只能读写登记过的输入输出，没有网络和手机操作；登记了工作区以外的文件时才算手机文件
        put("python.task_start python.task_resume", Cls.D2, Cls.D1, holds = setOf(Holds.FILE))
        put("python.task_status python.task_logs python.task_list python.result", Cls.D1, holds = setOf(Holds.FILE))
        put("python.info python.task_stop python.task_delete", Cls.D1)
        put("code.write code.edit code.rm spec.save spec.delete webtool.create", Cls.D1)
        put("memory.save memory.forget", Cls.D1)
        put("memory.recall", Cls.D1, holds = setOf(Holds.PERSONAL))
        // 用户分享进来的、和「我的文件」：不是智能体自己的工作区
        put("inbox.list inbox.read files.read", Cls.D2, holds = setOf(Holds.FILE))
        put("inbox.clear files.write", Cls.D2)
        // D2 手机文件
        put("fs.list fs.hash fs.read fs.search fs.picture_read fs.text_read doc.read file.inspect", Cls.D2, holds = setOf(Holds.FILE))
        put("image.view", Cls.D2, Cls.D1, holds = setOf(Holds.FILE))
        // 只给插件：把一个模型文件交给模型运行模块。插件拿不到文件内容，只拿到算出来的结果
        put("model.open", Cls.D2, holds = setOf(Holds.FILE))
        put("fs.write fs.edit fs.copy fs.move fs.mkdir fs.delete fs.restore fs.zip fs.picture_write fs.dataset_open fs.pack fs.unpack fs.keep", Cls.D2)
        put("fs.open", Cls.D2, Cls.C1)
        put("ws.import", Cls.D2, Cls.D1, holds = setOf(Holds.FILE))
        put("ws.export undo files.undo_last image.edit", Cls.D2, Cls.D1)
        // 游戏资源：读手机或工作区里的包和贴图，结果是新文件，不改原件
        put(app.fds.tools.game.Game.IDS.joinToString(" "), Cls.D2, Cls.D1, holds = setOf(Holds.FILE))
        put("media", Cls.D2, Cls.D1, Cls.C1, delegates = true)
        // E 联网
        put("web.fetch web.search video.understand", Cls.E1, net = GET, holds = setOf(Holds.WEB))
        put("web.download", Cls.E1, Cls.D2, net = GET, holds = setOf(Holds.WEB))
        // 内置浏览器：用的是用户在里面登录的账号，看也算；关掉自己的页面不算
        put("browser.open browser.read browser.shot browser.click browser.type browser.go", Cls.E2, Cls.E1, net = SEND, holds = setOf(Holds.WEB), userAccount = true)
        put("browser.upload", Cls.E2, Cls.E1, Cls.D2, net = SEND, holds = setOf(Holds.WEB), userAccount = true)
        put("browser.download", Cls.E1, Cls.D2, net = GET, holds = setOf(Holds.WEB), userAccount = true)
        put("browser.close", Cls.A)
        put("web.ask_ai", Cls.E2, net = SEND, holds = setOf(Holds.WEB), userAccount = true)
        put("web.ask_result", Cls.E1, net = GET, holds = setOf(Holds.WEB), userAccount = true)
        put("ai_app.ask", Cls.E2, Cls.B, net = SEND, holds = setOf(Holds.WEB, Holds.SCREEN), delegates = true, userAccount = true)
        put("image.gen", Cls.E2, Cls.D1, net = SEND)
        put("vision.look vision.detect", Cls.E2, Cls.D1, Cls.D2, net = SEND, holds = setOf(Holds.FILE))
        put("share.text", Cls.E2, Cls.C1, net = SEND)
        put("fs.share", Cls.E2, Cls.D2, Cls.C1, net = SEND)
        // 本人的另一台手机：命令和结果都会离开这台。结果里实际有什么看那台手机给的标记，见 RemoteMarks
        put("remote.run", Cls.E2, net = SEND, holds = Holds.values().toSet(), delegates = true)
        put("remote.list", Cls.A)
        // 插件用自己的身份，每一步按它自己的级别再判断；能不能由智能体启动，看用户给这个插件的开关，见 plugin/PluginAi。输出里可能有它读到的任何东西
        put("plugin.run plugin.result plugin.call", Cls.A, holds = Holds.values().toSet(), delegates = true)
        put("plugin.list plugin.stop plugin.guide", Cls.A)
        // 留下一个新插件并允许手机里的智能体用它：每次都要用户当场同意，见 Remember.ONCE
        put("plugin.make", Cls.D1)
        // 外部 MCP 服务：参数交给那个网站，用的可能是用户自己的令牌
        put("mcp.call", Cls.E2, Cls.E1, Cls.D1, net = SEND, holds = setOf(Holds.WEB), userAccount = true)
        // F 开发
        put("gh.diff", Cls.F, Cls.D1, holds = setOf(Holds.FILE))
        put("gh.whoami gh.runs gh.run_log", Cls.F, Cls.E1, net = GET, holds = setOf(Holds.WEB), userAccount = true)
        put("gh.pull gh.artifact", Cls.F, Cls.E1, Cls.D1, net = GET, holds = setOf(Holds.WEB), userAccount = true)
        put("gh.push", Cls.F, Cls.E2, Cls.D1, net = SEND, userAccount = true)
        // 触发工作流可能发版、改更新源，对象是不是 FDS 自身要另查
        put("gh.create_repo gh.dispatch", Cls.F, Cls.E2, net = SEND, userAccount = true, touchesFds = true)
        put("dev.ship", Cls.F, Cls.E2, Cls.D1, Cls.C1, net = SEND, userAccount = true, touchesFds = true)
        // C1 非 shell 命令
        put("device.apk_resources", Cls.C1, holds = setOf(Holds.FILE))
        // 取出来的只能放进工作区，由工具自己拦
        // 别的应用在 Android/data 里的文件夹：既算这个应用，也算这个文件夹，两样都要用户同意过
        put("appdata.read", Cls.D2, Cls.C1, Cls.D1, holds = setOf(Holds.FILE))
        put("appdata.write appdata.delete", Cls.D2, Cls.C1, Cls.D1)
        put("device.apk_asset", Cls.C1, Cls.D1, holds = setOf(Holds.FILE))
        put("alarm.set timer.set flashlight.set media.control settings.set_volume settings.set_brightness settings.set_dnd " +
            "display.font_scale display.rotate display.screen_timeout app.find device.list_apps device.open_app phone.dial", Cls.C1)
        put("device.open_settings device.open_app_info fds.open", Cls.C1, touchesFds = true)
        put("device.open_url maps.search store.search device.open_link", Cls.C1, Cls.E1, net = GET)
        put("sms.compose calendar.add_event", Cls.C1, Cls.P2)
        // C2 系统命令
        put("shizuku.list_packages root.settings_get system.look", Cls.C2)
        put("shizuku.force_stop shizuku.set_radio root.settings_put root.debloat root.restore_app display.color_mode system.run", Cls.C2, touchesFds = true)
        // 只有打开要用高级权限；打开以后每一步仍按它看到的应用判断
        put("display.own", Cls.C2)
        put("root.shell", Cls.FORBIDDEN, touchesFds = true)
        // B 操控。读屏可能读到通知栏
        put("screen.read screen.elements screen.read_image screen.wait_for screen.wait_text", Cls.B, holds = setOf(Holds.SCREEN, Holds.NOTIFICATION))
        put("screen.capture", Cls.B, Cls.D1, holds = setOf(Holds.SCREEN, Holds.NOTIFICATION))
        put("screen.tap screen.tap_point screen.tap_keys screen.long_press screen.swipe screen.hold screen.type_text", Cls.B, holds = setOf(Holds.SCREEN), touchesFds = true)
        // 只给插件：同意连续看某个应用。露出通知的画面在给出去之前就扣下，见 plugin/LiveDesk
        // 圈出一个地方请用户自己动手；只带回「做了没有」
        put("user.help", Cls.B)
        put("screen.watch", Cls.B, holds = setOf(Holds.SCREEN))
        put("screen.touch", Cls.B, holds = setOf(Holds.SCREEN))
        put("screen.scroll screen.back screen.nav screen.label_icon playbook", Cls.B)
        put("plan.run code.phone", Cls.B, holds = setOf(Holds.SCREEN, Holds.NOTIFICATION), delegates = true, touchesFds = true)
        // P 个人信息
        put("notifications.read", Cls.P1, net = setOf(Effect.READ_NOTIFICATION), holds = setOf(Holds.NOTIFICATION))
        put("contacts.find calendar.query clipboard.read", Cls.P2, holds = setOf(Holds.PERSONAL))
        put("clipboard.write", Cls.P2)
        // 委托：每个后续步骤重新判断
        put("agent.spawn fds.task schedule.add task.later workflow project", Cls.A, delegates = true)
        put("fds.task_result", Cls.A, holds = Holds.values().toSet())
        // AI 自有社交账号
        put("social.me", Cls.D1, holds = setOf(Holds.PERSONAL))
        put("social.open", Cls.C1, Cls.E1, net = GET)
        put("social.inbox", Cls.E4, Cls.P1, net = setOf(Effect.READ_NOTIFICATION, Effect.NETWORK, Effect.USE_ACCOUNT), holds = setOf(Holds.NOTIFICATION), account = "social")
        put("social.reply", Cls.E4, Cls.E3, Cls.E2, net = SEND + Effect.SEND_NOTIFICATION + Effect.USE_ACCOUNT, account = "social")
        put("social.post", Cls.E4, Cls.E2, Cls.C1, net = SEND + Effect.USE_ACCOUNT, account = "social")
        // 把某个账号标成「AI 的」会改变防护判断，等同调整权限
        put("social.mark", Cls.FORBIDDEN, touchesFds = true)
    }

    val ids: Set<String> get() = table.keys + "web.call"

    /**
     * arg 只用于读取已解析的参数；类别由这里推导，不采用模型自报的类别。
     * 未知工具、未归类的工具返回 null，调用方必须拒绝。
     */
    fun of(id: String, arg: (String) -> String): ToolEffect? {
        if (id == "web.call") {
            val sends = arg("json").isNotBlank() || arg("upload").isNotBlank() || arg("method").trim().uppercase().let { it.isNotEmpty() && it != "GET" }
            val c = buildSet {
                add(if (sends) Cls.E2 else Cls.E1)
                if (arg("upload").isNotBlank() || arg("save_to").isNotBlank()) add(Cls.D1)
            }
            return ToolEffect(if (sends) Cls.E2 else Cls.E1, c, if (sends) SEND else GET,
                buildSet { add(Holds.WEB); if (arg("upload").isNotBlank()) add(Holds.FILE) })
        }
        val e = table[id] ?: return null
        return when (id) {
            // 链接不是网页时不算联网（如地图、拨号），但仍会离开当前应用
            "device.open_link" -> if (arg("url").trim().lowercase().let { it.startsWith("http://") || it.startsWith("https://") || it.isEmpty() }) e
                else e.copy(classes = setOf(Cls.C1), network = emptySet())
            // 工作区里的图片不涉及手机文件
            "image.edit", "image.view", "vision.look", "vision.detect" ->
                if (arg("path").let { it.startsWith("files/") && ".." !in it } && arg("out").let { it.isEmpty() || (it.startsWith("files/") && ".." !in it) })
                    e.copy(main = if (id.startsWith("image.")) Cls.D1 else e.main, classes = e.classes - Cls.D2) else e
            // 来源和去处都在工作区时不涉及手机文件；replace、like 只能写工作区路径，由工具自己拦
            "archive.diff" -> if (arg("path").isEmpty() && arg("out").isEmpty()) e.copy(main = Cls.D1, classes = setOf(Cls.D1)) else e
            in app.fds.tools.game.Game.IDS -> if (app.fds.tools.game.Game.inWorkspace(arg("path")) && arg("out").let { it.isEmpty() || app.fds.tools.game.Game.inWorkspace(it) })
                e.copy(main = Cls.D1, classes = setOf(Cls.D1)) else e
            "python.task_start", "python.task_resume" -> if (arg(PHONE_INPUTS) == "none") e.copy(main = Cls.D1, classes = setOf(Cls.D1)) else e
            "display.own" -> if (arg("action") == "open") e else ToolEffect(Cls.A, setOf(Cls.A))
            // 打开通知栏之后读屏就能看到通知
            "screen.nav" -> if (arg("action").trim().lowercase() == "notifications")
                e.copy(classes = e.classes + Cls.P1, network = setOf(Effect.READ_NOTIFICATION), holds = setOf(Holds.NOTIFICATION)) else e
            else -> e
        }
    }

    /** 只有画面里真的露出通知（通知栏、横幅、锁屏通知）时才含通知内容的工具。 */
    internal val ONLY_IF_VISIBLE = setOf("screen.read", "screen.elements", "screen.read_image", "screen.capture", "screen.wait_for", "screen.wait_text",
        "fds.task_result", "remote.run", "plugin.run", "plugin.result", "plugin.call")

    /** 自己不产出屏幕内容，里面每一步都单独经过交付检查。 */
    private val CHECKED_PER_STEP = setOf("plan.run", "code.phone")

    /**
     * 结果交付前要再查的网络效果。
     * 创始人 2026-12-22 决定：通知内容交给云端算外发，没有权限的云端智能体无权获得具体内容；
     * 外发分两档：交给智能体自己的云端服务商（或已配对的外部智能体），与发给其他人或其他服务。
     * notificationVisible：取得结果的那一刻画面里是否露出通知，由 Core 按实际窗口判断；判断不了时传 true。
     */
    fun delivery(id: String, e: ToolEffect, to: Recipient, notificationVisible: Boolean = true): Set<Effect> = when {
        Holds.NOTIFICATION !in e.holds || to == Recipient.ON_DEVICE -> emptySet()
        id in CHECKED_PER_STEP || (id in ONLY_IF_VISIBLE && !notificationVisible) -> emptySet()
        to == Recipient.THIRD_PARTY -> setOf(Effect.FORWARD_NOTIFICATION)
        else -> setOf(Effect.FORWARD_TO_PROVIDER)
    }

    /**
     * 未获准外发时交付的替代结果：只说明有几条通知，不含应用名、标题和正文；其他工具整份不交付。
     * 不给智能体弹窗，也不提示它去申请。
     */
    fun withheld(id: String, result: JsonObject): JsonObject = buildJsonObject {
        if (id == "notifications.read") (result["count"] as? JsonPrimitive)?.intOrNull?.let { put("count", it) }
        if (id == "remote.run") for (k in listOf("device", "state", "partial")) result[k]?.let { put(k, it) }
        if (id.startsWith("plugin.")) for (k in listOf("plugin", "state")) result[k]?.let { put(k, it) }
        put("withheld", true)
        put("note", if (id.startsWith("screen.")) "画面里露出了通知，或无法确认没有通知，这次的内容没有交给你。请先 screen.back 收起通知栏，或等几秒横幅消失后再读一次。"
            else if (id in setOf("contacts.find", "calendar.query", "clipboard.read")) "当前权限不允许把这些个人信息交给你，不要换其他方式读取。"
            else if (id == "remote.run") "那台手机已处理完这一步，不要重做。结果里有通知或个人信息，或那台手机没有说明有没有（两台都更新到最新的 FDS 就会说明），本机没有允许把它们交给你，所以没有给你。用户可以在那台手机上直接看。"
            else if (id.startsWith("plugin.")) "插件运行的这段时间里读过通知或个人信息，输出没有交给你，不要重新运行。用户可以在插件页里直接看。"
            else if (id == "fds.task_result") "这个任务用到了通知或个人信息，结果没有交给你。用户可以在手机上直接看。"
            else "通知内容未获准交给云端，不要弹窗申请或换其他方式读取。用户需要时，可以告诉他：FDS 设置 → AI 权限 → 权限管理 → 选这个智能体 → 通知，由他本人开启。")
    }

    /** 第 3 节的级别表。LISTED：对象在用户名单内直接，否则询问。SPECIAL：交给 CageNetworkPolicy。 */
    enum class Rule { DIRECT, LISTED, ASK, SPECIAL, DENY }

    fun rule(level: Level, c: Cls): Rule {
        if (level == Level.CHAT || c == Cls.FORBIDDEN) return Rule.DENY
        return when (c) {
            Cls.A, Cls.D1, Cls.E1, Cls.P1, Cls.REQUEST -> Rule.DIRECT
            Cls.E3, Cls.E4 -> Rule.SPECIAL
            Cls.C1 -> if (level == Level.Z) Rule.ASK else Rule.DIRECT
            Cls.C2 -> when (level) { Level.Z -> Rule.DENY; Level.G -> Rule.ASK; else -> Rule.DIRECT }
            Cls.P2 -> if (level < Level.T) Rule.ASK else Rule.DIRECT
            Cls.B, Cls.D2, Cls.E2, Cls.F -> when (level) { Level.Z -> Rule.ASK; Level.G -> Rule.LISTED; else -> Rule.DIRECT }
            Cls.FORBIDDEN -> Rule.DENY
        }
    }

    /** 多个效果合并：任何一项拒绝就整步拒绝，其余原样返回，由 Core 合并询问范围。 */
    fun rules(level: Level, e: ToolEffect): Map<Cls, Rule>? =
        e.classes.associateWith { rule(level, it) }.takeIf { Rule.DENY !in it.values }
}
