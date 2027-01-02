package app.fds.core.tool

import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.Cls
import app.fds.core.cage.Cls.*
import app.fds.core.cage.Holds
import app.fds.core.cage.ToolEffect
import app.fds.core.tool.Target.App
import app.fds.core.tool.Target.Folder
import app.fds.core.tool.Target.Repo
import app.fds.core.tool.Target.Site
import app.fds.plugin.PluginPermission
import app.fds.tools.game.Game

/** 需要询问时怎么问：每次都问；按工具；按网站；按应用。长期放行只在权限页按能力设置。付款、密码、银行由执行层拦截，不靠这里。 */
internal enum class Ask { EVERY_TIME, TOOL, SITE, APP }

/** 谁能用。LOCAL：只给手机里的智能体；PLUGIN：只给插件，不出现在任何智能体的工具清单里，外部 AI 也调不到。 */
internal enum class For { ALL, LOCAL, PLUGIN }

/** 插件要写明哪些能力才能用。reason：写明了也不给，和不给的理由。SITES：没有「更多能力」时，只能访问插件写明的网站。 */
internal enum class Need(val permissions: Set<PluginPermission>, val reason: String? = null) {
    FREE(emptySet()),
    FILES(setOf(PluginPermission.FILES)),
    APPS(setOf(PluginPermission.APPS)),
    APP_FILES(setOf(PluginPermission.APPS, PluginPermission.FILES)),
    SCREEN(setOf(PluginPermission.SCREEN)),
    MODEL(setOf(PluginPermission.MODEL)),
    TOOLS(setOf(PluginPermission.TOOLS)),
    SITES(setOf(PluginPermission.TOOLS)),
    /** 派活、约定以后的任务、指挥另一台手机、运行别的插件：后续步骤用的是手机里智能体的身份，不是插件自己的。 */
    OTHERS(emptySet(), "这项能力会用其他智能体的身份做事，插件不能用。"),
    ASKING(emptySet(), "插件不能自行申请权限。级别由用户在插件页的「信任级别」中调整。"),
    OWN_SCREEN(emptySet(), "插件用的是用户的屏幕，不能另开一块。")
}

/** 从哪里得知这一步碰到了哪些对象。具体怎么算见 core/cage/CageGate.kt 的 CageTarget。deep：会一并处理文件夹的下级内容。 */
internal class Target(val app: App, val folder: Folder, val deep: Boolean, val repo: Repo, val site: Site) {
    /** COMMAND：看命令内容。DATA_FOLDER：应用自己的文件夹。PACKAGE：参数里的包名。OPENED：会把哪个应用带到前面。VISIBLE：正在显示的应用。EACH_STEP：里面每一步单独判断。LEAVING：离开当前应用，任何应用里都允许，免得困在禁用的应用里。 */
    enum class App { NONE, COMMAND, DATA_FOLDER, PACKAGE, OPENED, OPENED_OR_PACKAGE, VISIBLE, EACH_STEP, LEAVING }
    /** PATHS：参数里的路径。PHONE_SIDE：同上，但工作区里的不算。PYTHON：任务登记的手机文件。 */
    enum class Folder { NONE, PATHS, PHONE_SIDE, PYTHON }
    /** PATH：工作区路径 repos/名字/… 里的仓库名。 */
    enum class Repo { NONE, ARGUMENT, PATH }
    /** URL_REQUIRED：网址认不出来时按「不知道去哪」处理。SERVICE：用户接进来的外部服务。 */
    enum class Site { NONE, URL, URL_REQUIRED, GITHUB, SEARCH, SERVICE }
}

/** 一次调用的效果按参数再算一遍。 */
internal typealias Rule = (ToolEffect, (String) -> String) -> ToolEffect

/**
 * 每个工具只在这里登记一次：权限类别、能否记住、所属工具包、插件要申请什么、谁能用、对象从哪里看。
 * 权限判断、弹窗、工具包、插件和外部连接都从这里读。六项没有默认值，少写一项编译不过；没登记的工具不能注册（见 [ToolRegistry]）。
 * 类别的含义见 docs/FDS-CAGE.md 第 2 节。工具包的名字和触发词在 core/ai/ToolGroups.kt。
 */
internal object ToolBook {
    class Entry(val id: String, val effect: ToolEffect, val rule: Rule?, val ask: Ask,
                /** 旧的逐次确认设置：在权限判断之外，本地智能体每次调用都要确认。 */
                val confirm: Boolean,
                /** 所属工具包；空 = 核心工具，永远在手边。 */
                val pack: String?, val plugin: Need, val who: For, val target: Target)

    private val book = LinkedHashMap<String, Entry>()
    private val CORE: String? = null
    private val NOTHING = on()

    private val GET = setOf(Effect.NETWORK)
    private val SEND = setOf(Effect.NETWORK, Effect.UPLOAD)
    private val FILE = setOf(Holds.FILE); private val WEB = setOf(Holds.WEB); private val SCREEN = setOf(Holds.SCREEN)
    private val NOTIFICATION = setOf(Holds.NOTIFICATION); private val PERSONAL = setOf(Holds.PERSONAL)
    private val ANYTHING = Holds.values().toSet()

    operator fun get(id: String): Entry? = book[id]
    val ids: Set<String> get() = book.keys
    fun ids(which: (Entry) -> Boolean): Set<String> = book.values.filter(which).map { it.id }.toSet()

    private fun tool(ids: String, effect: Pair<ToolEffect, Rule?>, ask: Ask, confirm: Boolean, pack: String?, plugin: Need, who: For, target: Target) {
        for (id in ids.split(' ')) check(book.put(id, Entry(id, effect.first, effect.second, ask, confirm, pack, plugin, who, target)) == null) { id }
    }

    /** main 只用于展示，每一类都要通过。rule：类别随参数变的，在这里按参数重新算。 */
    private fun effect(main: Cls, vararg more: Cls, net: Set<Effect> = emptySet(), holds: Set<Holds> = emptySet(), delegates: Boolean = false,
                       userAccount: Boolean = false, account: String? = null, touchesFds: Boolean = false, rule: Rule? = null) =
        ToolEffect(main, setOf(main) + more, net, holds, delegates, userAccount, account, touchesFds) to rule

    private fun on(app: App = App.NONE, folder: Folder = Folder.NONE, deep: Boolean = false, repo: Repo = Repo.NONE, site: Site = Site.NONE) =
        Target(app, folder, deep, repo, site)

    // ---- 随参数变的 ----

    /** 不是工具参数：由 Core 按任务实际登记的输入算出来，见 ToolEffects.arg。 */
    const val PHONE_INPUTS = "\u0000phone_inputs"

    /** 链接不是网页时不算联网（如地图、拨号），但仍会离开当前应用。 */
    private fun links(e: ToolEffect, arg: (String) -> String) =
        if (arg("url").trim().lowercase().let { it.startsWith("http://") || it.startsWith("https://") || it.isEmpty() }) e else e.copy(classes = setOf(Cls.C1), network = emptySet())

    /** 工作区里的图片不涉及手机文件。 */
    private fun workspacePicture(e: ToolEffect, arg: (String) -> String) =
        if (arg("path").let { it.startsWith("files/") && ".." !in it } && arg("out").let { it.isEmpty() || (it.startsWith("files/") && ".." !in it) })
            e.copy(main = if (e.main == Cls.D2) Cls.D1 else e.main, classes = e.classes - Cls.D2) else e

    /** 来源和去处都在工作区时不涉及手机文件；replace、like 只能写工作区路径，由工具自己拦。 */
    private fun workspacePack(e: ToolEffect, arg: (String) -> String) =
        if (Game.inWorkspace(arg("path")) && arg("out").let { it.isEmpty() || Game.inWorkspace(it) }) e.copy(main = Cls.D1, classes = setOf(Cls.D1)) else e
    private fun compared(e: ToolEffect, arg: (String) -> String) =
        if (arg("path").isEmpty() && arg("out").isEmpty()) e.copy(main = Cls.D1, classes = setOf(Cls.D1)) else e

    private fun phoneInputs(e: ToolEffect, arg: (String) -> String) = if (arg(PHONE_INPUTS) == "none") e.copy(main = Cls.D1, classes = setOf(Cls.D1)) else e
    private fun sideScreen(e: ToolEffect, arg: (String) -> String) = if (arg("action") == "open") e else ToolEffect(Cls.A, setOf(Cls.A))

    /** 打开通知栏之后读屏就能看到通知。 */
    private fun notificationShade(e: ToolEffect, arg: (String) -> String) =
        if (arg("action").trim().lowercase() == "notifications") e.copy(classes = e.classes + Cls.P1, network = setOf(Effect.READ_NOTIFICATION), holds = setOf(Holds.NOTIFICATION)) else e

    private fun intoLinux(e: ToolEffect, arg: (String) -> String) =
        if (arg("to") == "workspace") e.copy(main = Cls.D1, classes = setOf(Cls.D1), network = emptySet(), holds = setOf(Holds.WEB)) else e

    /** 带内容、带文件或不是 GET 的才算提交。 */
    private fun webCall(e: ToolEffect, arg: (String) -> String): ToolEffect {
        val upload = arg("upload").isNotBlank()
        val sends = arg("json").isNotBlank() || upload || arg("method").trim().uppercase().let { it.isNotEmpty() && it != "GET" }
        val main = if (sends) Cls.E2 else Cls.E1
        return e.copy(main = main, classes = if (upload || arg("save_to").isNotBlank()) setOf(main, Cls.D1) else setOf(main),
            network = if (sends) SEND else GET, holds = if (upload) setOf(Holds.WEB, Holds.FILE) else setOf(Holds.WEB))
    }

    init {
        // ---- 基础、计算、用户 ----
        tool("calc.eval", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("compute.python", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.LOCAL, NOTHING)
        tool("methods", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("task.later", effect(A, delegates = true),
            Ask.TOOL, confirm = false, CORE, Need.OTHERS, For.ALL, NOTHING)
        tool("task.steps", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("user.ask", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.FREE, For.ALL, NOTHING)
        // 圈出一个地方请用户自己动手；只带回「做了没有」
        tool("user.help", effect(B),
            Ask.TOOL, confirm = false, CORE, Need.SCREEN, For.ALL, on(app = App.VISIBLE))
        tool("device.apk_asset", effect(C1, D1, holds = FILE),
            Ask.EVERY_TIME, confirm = true, "screen", Need.APP_FILES, For.ALL, on(app = App.PACKAGE))
        tool("device.apk_resources", effect(C1, holds = FILE),
            Ask.EVERY_TIME, confirm = true, "screen", Need.APP_FILES, For.ALL, on(app = App.PACKAGE))
        tool("device.get_info", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("device.list_apps", effect(C1),
            Ask.TOOL, confirm = false, "screen", Need.APPS, For.ALL, NOTHING)
        tool("device.open_app", effect(C1),
            Ask.TOOL, confirm = false, "screen", Need.APPS, For.ALL, on(app = App.OPENED_OR_PACKAGE))
        tool("device.open_app_info", effect(C1, touchesFds = true),
            Ask.TOOL, confirm = false, "screen", Need.TOOLS, For.ALL, on(app = App.OPENED_OR_PACKAGE))
        tool("device.open_link", effect(C1, E1, net = GET, rule = ::links),
            Ask.TOOL, confirm = false, "screen", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        tool("device.open_settings", effect(C1, touchesFds = true),
            Ask.TOOL, confirm = false, "screen", Need.TOOLS, For.ALL, NOTHING)
        tool("device.open_url", effect(C1, E1, net = GET),
            Ask.TOOL, confirm = true, "screen", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        tool("app.find", effect(C1),
            Ask.TOOL, confirm = false, "store", Need.TOOLS, For.ALL, NOTHING)
        // system.look 只能查，system.run 会改
        tool("system.look", effect(C2),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, on(app = App.COMMAND))
        tool("system.run", effect(C2, touchesFds = true),
            Ask.EVERY_TIME, confirm = false, CORE, Need.TOOLS, For.ALL, on(app = App.COMMAND))
        tool("undo", effect(D2, D1),
            Ask.TOOL, confirm = false, CORE, Need.FILES, For.ALL, NOTHING)
        tool("debug.echo debug.needs_approval", effect(A),
            Ask.EVERY_TIME, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("ui.preview", effect(A, D1, holds = FILE),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("diagram.draw", effect(A),
            Ask.TOOL, confirm = false, "draw", Need.TOOLS, For.ALL, NOTHING)
        tool("webtool.create", effect(D1),
            Ask.TOOL, confirm = false, "webtool", Need.TOOLS, For.ALL, NOTHING)
        tool("notes.read notes.write", effect(A),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("memory.forget memory.save", effect(D1),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("memory.recall", effect(D1, holds = PERSONAL),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("spec.delete", effect(D1),
            Ask.EVERY_TIME, confirm = true, "code", Need.TOOLS, For.ALL, NOTHING)
        tool("spec.list spec.read", effect(A),
            Ask.TOOL, confirm = false, "code", Need.TOOLS, For.ALL, NOTHING)
        tool("spec.save", effect(D1),
            Ask.TOOL, confirm = false, "code", Need.TOOLS, For.ALL, NOTHING)
        // ---- 代码和 Python ----
        tool("code.check code.exec code.symbol", effect(D1, holds = FILE),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, on(repo = Repo.PATH))
        tool("code.edit code.write", effect(D1),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, on(repo = Repo.PATH))
        tool("code.grep code.ls code.read", effect(D1, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, on(repo = Repo.PATH))
        tool("code.js code.lua", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, on(repo = Repo.PATH))
        tool("code.phone", effect(B, holds = SCREEN + NOTIFICATION, delegates = true, touchesFds = true),
            Ask.TOOL, confirm = true, "screen", Need.TOOLS, For.ALL, on(app = App.EACH_STEP, repo = Repo.PATH))
        // 独立 Linux 环境：碰不到手机，只有网络是通的。里面能把内容发到网上，所以把文件送进去按外传算；取出来的按网上来的内容算
        tool("linux.run linux.job", effect(D1, E1, net = GET, holds = WEB),
            Ask.TOOL, confirm = false, "linux", Need.TOOLS, For.ALL, NOTHING)
        tool("linux.copy", effect(E2, D1, net = SEND, holds = FILE, rule = ::intoLinux),
            Ask.TOOL, confirm = false, "linux", Need.TOOLS, For.ALL, NOTHING)
        tool("code.rm", effect(D1),
            Ask.EVERY_TIME, confirm = true, "legacy", Need.TOOLS, For.ALL, on(repo = Repo.PATH))
        tool("code.run", effect(A),
            Ask.TOOL, confirm = true, "legacy", Need.TOOLS, For.ALL, on(repo = Repo.PATH))
        tool("python.info python.task_delete python.task_stop", effect(D1),
            Ask.TOOL, confirm = false, "python", Need.TOOLS, For.ALL, NOTHING)
        tool("python.result python.task_list python.task_logs python.task_status", effect(D1, holds = FILE),
            Ask.TOOL, confirm = false, "python", Need.TOOLS, For.ALL, NOTHING)
        // Python 后台任务只能读写登记过的输入输出，没有网络和手机操作；登记了工作区以外的文件时才算手机文件
        tool("python.task_resume python.task_start", effect(D2, D1, holds = FILE, rule = ::phoneInputs),
            Ask.TOOL, confirm = false, "python", Need.TOOLS, For.ALL, on(folder = Folder.PYTHON))
        tool("ws.export", effect(D2, D1),
            Ask.TOOL, confirm = true, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("ws.import", effect(D2, D1, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, on(folder = Folder.PATHS, deep = true))
        tool("ws.zip", effect(D1, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("gh.artifact gh.pull", effect(F, D1, E1, net = GET, holds = WEB, userAccount = true),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(repo = Repo.ARGUMENT, site = Site.GITHUB))
        // 触发工作流可能发版、改更新源，对象是不是 FDS 自身要另查
        tool("gh.create_repo gh.dispatch", effect(F, E2, net = SEND, userAccount = true, touchesFds = true),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(repo = Repo.ARGUMENT, site = Site.GITHUB))
        tool("gh.diff", effect(F, D1, holds = FILE),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(repo = Repo.ARGUMENT))
        tool("gh.push", effect(F, D1, E2, net = SEND, userAccount = true),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(repo = Repo.ARGUMENT, site = Site.GITHUB))
        tool("gh.run_log gh.runs", effect(F, E1, net = GET, holds = WEB, userAccount = true),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(repo = Repo.ARGUMENT, site = Site.GITHUB))
        tool("gh.whoami", effect(F, E1, net = GET, holds = WEB, userAccount = true),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(site = Site.GITHUB))
        tool("dev.ship", effect(F, C1, D1, E2, net = SEND, userAccount = true, touchesFds = true),
            Ask.TOOL, confirm = true, "code", Need.TOOLS, For.ALL, on(repo = Repo.ARGUMENT, site = Site.GITHUB))
        // ---- 文件 ----
        tool("files.read", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("files.undo_last", effect(D2, D1),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("files.write", effect(D2),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        // 用户分享进来的和「我的文件」：不是智能体自己的工作区
        tool("inbox.clear", effect(D2),
            Ask.EVERY_TIME, confirm = true, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("inbox.list inbox.read", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.TOOLS, For.ALL, NOTHING)
        tool("fs.copy fs.move fs.zip", effect(D2),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS, deep = true))
        // 只给插件的几项有自己的写法，见 PluginManifest.PAIRED
        tool("fs.dataset_open fs.pack fs.unpack", effect(D2),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.PLUGIN, on(folder = Folder.PATHS, deep = true))
        tool("fs.delete", effect(D2),
            Ask.EVERY_TIME, confirm = true, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS, deep = true))
        tool("fs.edit fs.mkdir fs.write", effect(D2),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS))
        tool("fs.hash fs.list fs.read", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS))
        tool("fs.keep fs.picture_write", effect(D2),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.PLUGIN, on(folder = Folder.PATHS))
        tool("fs.open", effect(D2, C1),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, on(app = App.OPENED, folder = Folder.PATHS))
        tool("fs.picture_read fs.text_read", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.PLUGIN, on(folder = Folder.PATHS))
        tool("fs.restore", effect(D2),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, NOTHING)
        tool("fs.search", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS, deep = true))
        tool("fs.share", effect(E2, C1, D2, net = SEND),
            Ask.TOOL, confirm = true, "legacy", Need.TOOLS, For.ALL, on(app = App.OPENED, folder = Folder.PATHS, deep = true, site = Site.URL))
        tool("doc.read", effect(D2, holds = FILE),
            Ask.TOOL, confirm = true, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS))
        tool("file.inspect", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, "legacy", Need.FILES, For.ALL, on(folder = Folder.PATHS))
        tool("image.edit", effect(D2, D1, rule = ::workspacePicture),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(folder = Folder.PATHS))
        tool("image.gen", effect(E2, D1, net = SEND),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(site = Site.URL))
        tool("image.view", effect(D2, D1, holds = FILE, rule = ::workspacePicture),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(folder = Folder.PATHS))
        tool("vision.detect vision.look", effect(E2, D1, D2, net = SEND, holds = FILE, rule = ::workspacePicture),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(folder = Folder.PATHS, site = Site.URL))
        // 插件拿不到模型文件的内容，只拿到算出来的结果
        tool("model.open", effect(D2, holds = FILE),
            Ask.TOOL, confirm = false, CORE, Need.MODEL, For.PLUGIN, on(folder = Folder.PATHS))
        // 游戏资源：读手机或工作区里的包和贴图，结果是新文件，不改原件
        tool("archive.diff", effect(D2, D1, holds = FILE, rule = ::compared),
            Ask.TOOL, confirm = false, "game", Need.FILES, For.ALL, on(folder = Folder.PHONE_SIDE))
        tool("archive.extract archive.inspect archive.rebuild archive.search", effect(D2, D1, holds = FILE, rule = ::workspacePack),
            Ask.TOOL, confirm = false, "game", Need.FILES, For.ALL, on(folder = Folder.PHONE_SIDE))
        tool("archive.snapshot", effect(D2, D1, holds = FILE, rule = ::workspacePack),
            Ask.TOOL, confirm = false, "game", Need.FILES, For.ALL, on(folder = Folder.PHONE_SIDE, deep = true))
        tool("texture.convert texture.info", effect(D2, D1, holds = FILE, rule = ::workspacePack),
            Ask.TOOL, confirm = false, "game", Need.FILES, For.ALL, on(folder = Folder.PHONE_SIDE))
        // 别的应用在 Android/data 里的文件夹：既算这个应用，也算这个文件夹，两样都要用户同意过
        tool("appdata.delete", effect(D2, C1, D1),
            Ask.EVERY_TIME, confirm = true, "game", Need.APP_FILES, For.ALL, on(app = App.DATA_FOLDER))
        tool("appdata.read", effect(D2, C1, D1, holds = FILE),
            Ask.APP, confirm = true, "game", Need.APP_FILES, For.ALL, on(app = App.DATA_FOLDER))
        tool("appdata.write", effect(D2, C1, D1),
            Ask.APP, confirm = true, "game", Need.APP_FILES, For.ALL, on(app = App.DATA_FOLDER))
        tool("media", effect(D2, C1, D1, delegates = true),
            Ask.TOOL, confirm = false, "project", Need.TOOLS, For.ALL, on(app = App.OPENED, folder = Folder.PATHS, deep = true))
        tool("media.control", effect(C1),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        // ---- 联网 ----
        tool("web.ask_ai", effect(E2, net = SEND, holds = WEB, userAccount = true),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(site = Site.URL_REQUIRED))
        tool("web.ask_result", effect(E1, net = GET, holds = WEB, userAccount = true),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(site = Site.URL_REQUIRED))
        tool("web.call", effect(E1, net = GET, holds = WEB, rule = ::webCall),
            Ask.SITE, confirm = true, CORE, Need.TOOLS, For.ALL, on(site = Site.URL_REQUIRED))
        tool("web.download", effect(E1, D2, net = GET, holds = WEB),
            Ask.TOOL, confirm = true, "store", Need.TOOLS, For.ALL, on(folder = Folder.PATHS, site = Site.URL_REQUIRED))
        tool("web.fetch", effect(E1, net = GET, holds = WEB),
            Ask.TOOL, confirm = true, CORE, Need.SITES, For.ALL, on(site = Site.URL_REQUIRED))
        tool("web.search", effect(E1, net = GET, holds = WEB),
            Ask.TOOL, confirm = true, CORE, Need.TOOLS, For.ALL, on(site = Site.SEARCH))
        // 内置浏览器用的是用户在里面登录的账号，看也算；关掉自己的页面不算
        tool("browser.click browser.go browser.open browser.read browser.shot browser.type", effect(E2, E1, net = SEND, holds = WEB, userAccount = true),
            Ask.SITE, confirm = false, "browser", Need.TOOLS, For.ALL, on(site = Site.URL))
        tool("browser.close", effect(A),
            Ask.TOOL, confirm = false, "browser", Need.TOOLS, For.ALL, NOTHING)
        tool("browser.download", effect(E1, D2, net = GET, holds = WEB, userAccount = true),
            Ask.EVERY_TIME, confirm = false, "browser", Need.TOOLS, For.ALL, on(folder = Folder.PATHS, site = Site.URL))
        tool("browser.upload", effect(E2, D2, E1, net = SEND, holds = WEB, userAccount = true),
            Ask.EVERY_TIME, confirm = false, "browser", Need.TOOLS, For.ALL, on(folder = Folder.PATHS, site = Site.URL))
        tool("video.understand", effect(E1, net = GET, holds = WEB),
            Ask.TOOL, confirm = true, "social", Need.TOOLS, For.ALL, on(site = Site.URL))
        tool("ai_app.ask", effect(E2, B, net = SEND, holds = SCREEN + WEB, delegates = true, userAccount = true),
            Ask.TOOL, confirm = true, "project", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        // 外部 MCP 服务：参数交给那个网站，用的可能是用户自己的令牌
        tool("mcp.call", effect(E2, D1, E1, net = SEND, holds = WEB, userAccount = true),
            Ask.SITE, confirm = false, "own", Need.OTHERS, For.LOCAL, on(site = Site.SERVICE))
        tool("share.text", effect(E2, C1, net = SEND),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        tool("maps.search", effect(C1, E1, net = GET),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        tool("store.search", effect(C1, E1, net = GET),
            Ask.TOOL, confirm = true, "store", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        // ---- 手机设置和系统命令 ----
        tool("alarm.set", effect(C1),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("timer.set", effect(C1),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("flashlight.set", effect(C1),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("settings.set_brightness settings.set_dnd settings.set_volume", effect(C1),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("display.color_mode", effect(C2, touchesFds = true),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("display.font_scale display.rotate display.screen_timeout", effect(C1),
            Ask.TOOL, confirm = false, "phone", Need.TOOLS, For.ALL, NOTHING)
        // 只有打开要用高级权限；打开以后每一步仍按它看到的应用判断
        tool("display.own", effect(C2, rule = ::sideScreen),
            Ask.EVERY_TIME, confirm = false, "phone", Need.OWN_SCREEN, For.ALL, NOTHING)
        tool("phone.dial", effect(C1),
            Ask.EVERY_TIME, confirm = false, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED))
        tool("sms.compose", effect(C1, P2),
            Ask.EVERY_TIME, confirm = false, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED))
        tool("calendar.add_event", effect(C1, P2),
            Ask.TOOL, confirm = true, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED))
        tool("calendar.query", effect(P2, holds = PERSONAL),
            Ask.TOOL, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("contacts.find", effect(P2, holds = PERSONAL),
            Ask.TOOL, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("shizuku.force_stop", effect(C2, touchesFds = true),
            Ask.EVERY_TIME, confirm = true, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED_OR_PACKAGE))
        tool("shizuku.list_packages", effect(C2),
            Ask.TOOL, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("shizuku.set_radio", effect(C2, touchesFds = true),
            Ask.EVERY_TIME, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("root.debloat root.restore_app", effect(C2, touchesFds = true),
            Ask.EVERY_TIME, confirm = true, "phone", Need.TOOLS, For.ALL, on(app = App.OPENED_OR_PACKAGE))
        tool("root.settings_get", effect(C2),
            Ask.TOOL, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        tool("root.settings_put", effect(C2, touchesFds = true),
            Ask.EVERY_TIME, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        // 任何级别都不提供
        tool("root.shell", effect(FORBIDDEN, touchesFds = true),
            Ask.EVERY_TIME, confirm = true, "phone", Need.TOOLS, For.ALL, NOTHING)
        // ---- 屏幕、通知、剪贴板 ----
        // 读屏可能读到通知栏。连续看某个应用（screen.watch）时，露出通知的画面在给出去之前就扣下，见 plugin/LiveDesk
        tool("screen.back", effect(B),
            Ask.TOOL, confirm = false, "screen", Need.SCREEN, For.ALL, on(app = App.LEAVING))
        tool("screen.capture", effect(B, D1, holds = SCREEN + NOTIFICATION),
            Ask.TOOL, confirm = true, "screen", Need.SCREEN, For.ALL, on(app = App.VISIBLE))
        tool("screen.elements screen.read screen.wait_for screen.wait_text", effect(B, holds = SCREEN + NOTIFICATION),
            Ask.TOOL, confirm = false, "screen", Need.SCREEN, For.ALL, on(app = App.VISIBLE))
        tool("screen.hold", effect(B, holds = SCREEN, touchesFds = true),
            Ask.TOOL, confirm = true, "screen", Need.SCREEN, For.PLUGIN, on(app = App.VISIBLE))
        tool("screen.label_icon screen.scroll", effect(B),
            Ask.TOOL, confirm = false, "screen", Need.SCREEN, For.ALL, on(app = App.VISIBLE))
        tool("screen.long_press screen.swipe screen.tap screen.tap_keys screen.tap_point screen.type_text", effect(B, holds = SCREEN, touchesFds = true),
            Ask.TOOL, confirm = true, "screen", Need.SCREEN, For.ALL, on(app = App.VISIBLE))
        tool("screen.nav", effect(B, rule = ::notificationShade),
            Ask.TOOL, confirm = false, "screen", Need.SCREEN, For.ALL, on(app = App.LEAVING))
        tool("screen.read_image", effect(B, holds = SCREEN + NOTIFICATION),
            Ask.TOOL, confirm = true, "screen", Need.SCREEN, For.ALL, on(app = App.VISIBLE))
        tool("screen.touch screen.watch", effect(B, holds = SCREEN),
            Ask.TOOL, confirm = false, "screen", Need.SCREEN, For.PLUGIN, on(app = App.VISIBLE))
        tool("screen.wait", effect(A),
            Ask.TOOL, confirm = false, "screen", Need.SCREEN, For.ALL, NOTHING)
        tool("plan.run", effect(B, holds = SCREEN + NOTIFICATION, delegates = true, touchesFds = true),
            Ask.TOOL, confirm = false, "screen", Need.TOOLS, For.ALL, on(app = App.EACH_STEP))
        tool("playbook", effect(B),
            Ask.TOOL, confirm = false, "screen", Need.OTHERS, For.ALL, on(app = App.EACH_STEP))
        tool("notifications.read", effect(P1, net = setOf(Effect.READ_NOTIFICATION), holds = NOTIFICATION),
            Ask.TOOL, confirm = true, "screen", Need.TOOLS, For.ALL, NOTHING)
        tool("clipboard.read", effect(P2, holds = PERSONAL),
            Ask.TOOL, confirm = true, "screen", Need.TOOLS, For.ALL, NOTHING)
        tool("clipboard.write", effect(P2),
            Ask.TOOL, confirm = true, "screen", Need.TOOLS, For.ALL, NOTHING)
        // ---- 派活、插件、另一台手机 ----
        tool("agent.spawn", effect(A, delegates = true),
            Ask.TOOL, confirm = false, "helpers", Need.OTHERS, For.ALL, NOTHING)
        tool("fds.open", effect(C1, touchesFds = true),
            Ask.TOOL, confirm = false, "screen", Need.TOOLS, For.ALL, NOTHING)
        tool("fds.status", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.TOOLS, For.ALL, NOTHING)
        tool("fds.task", effect(A, delegates = true),
            Ask.TOOL, confirm = false, CORE, Need.OTHERS, For.ALL, NOTHING)
        tool("fds.task_result", effect(A, holds = ANYTHING),
            Ask.TOOL, confirm = false, CORE, Need.OTHERS, For.ALL, NOTHING)
        tool("schedule.add", effect(A, delegates = true),
            Ask.TOOL, confirm = false, "sched", Need.OTHERS, For.ALL, NOTHING)
        tool("schedule.list", effect(A),
            Ask.TOOL, confirm = false, "sched", Need.TOOLS, For.ALL, NOTHING)
        tool("schedule.remove", effect(A),
            Ask.EVERY_TIME, confirm = false, "sched", Need.OTHERS, For.ALL, NOTHING)
        tool("workflow", effect(A, delegates = true),
            Ask.TOOL, confirm = false, "project", Need.OTHERS, For.ALL, NOTHING)
        tool("project", effect(A, delegates = true),
            Ask.TOOL, confirm = false, "project", Need.OTHERS, For.ALL, NOTHING)
        // 插件用自己的身份，每一步按它自己的级别再判断；能不能由智能体启动，看用户给这个插件的开关，见 plugin/PluginAi。输出里可能有它读到的任何东西
        tool("plugin.call plugin.result plugin.run", effect(A, holds = ANYTHING, delegates = true),
            Ask.TOOL, confirm = false, "plugin", Need.OTHERS, For.LOCAL, NOTHING)
        tool("plugin.guide plugin.list plugin.stop", effect(A),
            Ask.TOOL, confirm = false, "plugin", Need.OTHERS, For.LOCAL, NOTHING)
        // 留下一个新插件并允许手机里的智能体用它：每次都要用户当场同意
        tool("plugin.make", effect(D1),
            Ask.EVERY_TIME, confirm = false, "plugin", Need.OTHERS, For.LOCAL, NOTHING)
        // 本人的另一台手机：命令和结果都会离开这台。结果里实际有什么看那台手机给的标记，见 RemoteMarks
        tool("remote.list", effect(A),
            Ask.TOOL, confirm = false, CORE, Need.OTHERS, For.LOCAL, NOTHING)
        tool("remote.run", effect(E2, net = SEND, holds = ANYTHING, delegates = true),
            Ask.TOOL, confirm = false, CORE, Need.OTHERS, For.LOCAL, NOTHING)
        tool("perm.request", effect(REQUEST),
            Ask.TOOL, confirm = false, CORE, Need.ASKING, For.ALL, NOTHING)
        tool("trust.request", effect(REQUEST),
            Ask.TOOL, confirm = false, CORE, Need.ASKING, For.ALL, NOTHING)
        tool("workspace.request", effect(REQUEST),
            Ask.TOOL, confirm = false, CORE, Need.ASKING, For.ALL, NOTHING)
        // ---- AI 自有社交账号 ----
        tool("social.inbox", effect(E4, P1, net = GET + Effect.READ_NOTIFICATION + Effect.USE_ACCOUNT, holds = NOTIFICATION, account = "social"),
            Ask.TOOL, confirm = true, "social", Need.TOOLS, For.ALL, on(site = Site.URL))
        // 把某个账号标成「AI 的」会改变防护判断，等同调整权限
        tool("social.mark", effect(FORBIDDEN, touchesFds = true),
            Ask.EVERY_TIME, confirm = true, "social", Need.TOOLS, For.ALL, NOTHING)
        tool("social.me", effect(D1, holds = PERSONAL),
            Ask.TOOL, confirm = true, "social", Need.TOOLS, For.ALL, NOTHING)
        tool("social.open", effect(C1, E1, net = GET),
            Ask.TOOL, confirm = true, "social", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        tool("social.post", effect(E4, C1, E2, net = SEND + Effect.USE_ACCOUNT, account = "social"),
            Ask.TOOL, confirm = true, "social", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
        tool("social.reply", effect(E4, E2, E3, net = SEND + Effect.SEND_NOTIFICATION + Effect.USE_ACCOUNT, account = "social"),
            Ask.TOOL, confirm = true, "social", Need.TOOLS, For.ALL, on(app = App.OPENED, site = Site.URL))
    }
}
