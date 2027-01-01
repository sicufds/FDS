package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Account
import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.tool.Target.App
import app.fds.core.tool.Target.Folder
import app.fds.core.tool.Target.Repo
import app.fds.core.tool.Target.Site
import app.fds.core.cage.ToolEffects.Rule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 一次调用碰到的对象种类。 */
enum class Kind(val label: String) { APP("应用"), FOLDER("文件夹"), REPO("仓库"), SITE("网站") }

/**
 * 用户禁令：高于一切级别，AI 不能申请解除，命中时不弹窗。
 * scope：ALL，或类别字母（B、C、D、E、F、P），或具体小类（C2、E2…）。kind 为空 = 这一类全部。
 */
internal data class Ban(val scope: String, val kind: Kind?, val value: String) {
    val valid: Boolean get() = scope in SCOPES && (if (kind == null) value.isEmpty() && scope != ALL else CageTarget.normal(kind, value) == value)
    fun covers(c: Cls): Boolean = scope == ALL || scope == c.name || (scope.length == 1 && c.name.startsWith(scope) && c != Cls.FORBIDDEN && c.name.length <= 2)

    companion object {
        const val ALL = "ALL"
        val SCOPES = setOf(ALL, "B", "C", "D", "E", "F", "P") + Cls.values().filter { it.name.length == 2 }.map { it.name }
    }
}

/** 用户点过「本次任务」的一项：某一类 × 某个对象。对象为空时 value 是工具名，只对这个工具有效。 */
data class Grant(val cls: Cls, val kind: Kind?, val value: String)

/** 一次性申请得到的临时范围。只补足「名单」，不改变级别，到期或重启即失效。 */
internal data class Temp(val boot: Int, val deadline: Long, val lists: Lists) {
    fun live(now: CageClock) = now.boot >= 0 && now.boot == boot && now.elapsed >= 0 && now.elapsed < deadline
}

internal data class Lists(val apps: Set<String> = emptySet(), val folders: Set<String> = emptySet(),
                          val repos: Set<String> = emptySet(), val sites: Set<String> = emptySet()) {
    fun of(k: Kind) = when (k) { Kind.APP -> apps; Kind.FOLDER -> folders; Kind.REPO -> repos; Kind.SITE -> sites }
    fun with(k: Kind, v: Set<String>) = when (k) {
        Kind.APP -> copy(apps = v); Kind.FOLDER -> copy(folders = v); Kind.REPO -> copy(repos = v); Kind.SITE -> copy(sites = v) }
    operator fun plus(o: Lists) = Lists(apps + o.apps, folders + o.folders, repos + o.repos, sites + o.sites)
    val empty get() = Kind.values().all { of(it).isEmpty() }
    val valid get() = Kind.values().all { k -> of(k).let { s -> s.size <= 200 && s.all { CageTarget.normal(k, it) == it } } }
}

/** known：已确定的对象。unknown：这一步会碰到这种对象，但判断不了是哪个。 */
internal data class Targets(val known: Map<Kind, Set<String>> = emptyMap(), val unknown: Set<Kind> = emptySet())

internal object CageTarget {
    /** 规范写法；不合规返回 null。文件夹相对于手机存储根目录。 */
    fun normal(k: Kind, raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 300 || s.any { it.isISOControl() }) return null
        return when (k) {
            Kind.APP -> s.takeIf { it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) }
            Kind.REPO -> s.trim('/').takeIf { it.matches(Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9_.-]{1,100}")) && !it.endsWith("..") }?.lowercase()
            Kind.SITE -> s.lowercase().trimEnd('.').takeIf { it.contains('.') && it.matches(Regex("[a-z0-9.-]{3,253}")) && !it.startsWith('.') }
            Kind.FOLDER -> folder(s)?.takeIf { it.isNotEmpty() }
        }
    }

    /** 空串 = 存储根目录；含 ..、盘外绝对路径返回 null。 */
    fun folder(raw: String): String? {
        var s = raw.trim().replace('\\', '/')
        for (p in listOf("/storage/emulated/0", "/sdcard", "/storage/self/primary"))
            if (s == p || s.startsWith("$p/")) { s = s.removePrefix(p); break }
        if (raw.trim().startsWith("/") && s == raw.trim() && s != "/") return null
        val parts = s.split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." }
        return if (parts.any { it == ".." }) null else parts.joinToString("/")
    }

    fun host(url: String): String? = try {
        val u = java.net.URI(url.trim())
        u.host?.takeIf { u.scheme.equals("https", true) || u.scheme.equals("http", true) }?.let { normal(Kind.SITE, it) }
    } catch (_: Exception) { null }

    /** 读取类请求可以跟随的跳转：只认网页地址，不带账号，不从加密降到明文。去往哪个网站由调用方按禁令再查。 */
    fun hop(from: java.net.URL, to: java.net.URL): Boolean =
        from.protocol in setOf("https", "http") && to.protocol in setOf("https", "http") &&
            !(from.protocol == "https" && to.protocol == "http") && to.userInfo == null && host(to.toExternalForm()) != null

    /** item 是否落在 rule 之内。 */
    fun within(k: Kind, item: String, rule: String): Boolean = when (k) {
        Kind.APP -> item.equals(rule, true)
        // code.* 只知道仓库的文件夹名，没有所有者
        Kind.REPO -> item.equals(rule, true)
        Kind.SITE -> item == rule || item.endsWith(".$rule")
        Kind.FOLDER -> item.equals(rule, true) || item.startsWith("$rule/", true)
    }

    /** 路径只经过通用参数名识别；没有路径参数的文件工具在登记时写明。 */
    private val PATHS = listOf("path", "from", "to", "out", "dir", "folder", "file", "src", "dst", "paths", "files", "folders", "save_to")
    private fun target(id: String) = app.fds.core.tool.ToolBook[id]?.target
    /** 里面的每一步单独判断。 */
    fun stepped(id: String) = target(id)?.app == App.EACH_STEP
    /** 离开当前应用：任何应用里都允许，免得困在禁用的应用里。 */
    fun leaving(id: String) = target(id)?.app == App.LEAVING

    /** visible：正在显示的应用窗口（空 = 判断不了）。opens：链接最终会交给哪个应用（空 = 判断不了）。 */
    fun of(id: String, e: ToolEffect, args: JsonObject, visible: Set<String>?, opens: String?): Targets {
        val known = HashMap<Kind, MutableSet<String>>(); val unknown = HashSet<Kind>()
        fun s(k: String) = (args[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        fun add(k: Kind, v: String?) { if (v == null) unknown.add(k) else known.getOrPut(k) { HashSet() }.add(v) }

        val on = target(id) ?: return Targets(known, Kind.values().toSet())
        when (on.app) {
            App.COMMAND -> {
                // 对不上写法的会被工具拒绝；这里先当成不知道对象
                val op = try { app.fds.core.command.SystemCommand.parse(s("command")) } catch (_: app.fds.core.command.SystemCommand.No) { null }
                if (op == null) unknown.add(Kind.APP) else op.app?.let { add(Kind.APP, normal(Kind.APP, it)) }
            }
            App.DATA_FOLDER -> {
                // 按应用算：同意读一个应用的文件夹，不等于能读别的应用的
                val pkg = s("package"); add(Kind.APP, normal(Kind.APP, pkg)); add(Kind.FOLDER, if (pkg.isEmpty()) null else "Android/" + s("area").ifEmpty { "data" }.lowercase() + "/" + pkg)
            }
            // 目录和文本始终归于请求的包，不会启动应用，也没有链接解析目标
            App.PACKAGE -> add(Kind.APP, normal(Kind.APP, s("package")))
            App.OPENED -> add(Kind.APP, opens?.let { normal(Kind.APP, it) })
            App.OPENED_OR_PACKAGE -> add(Kind.APP, opens?.let { normal(Kind.APP, it) } ?: normal(Kind.APP, s("package")))
            App.VISIBLE -> if (visible.isNullOrEmpty()) unknown.add(Kind.APP) else visible.forEach { add(Kind.APP, normal(Kind.APP, it)) }
            App.NONE, App.EACH_STEP, App.LEAVING -> {}
        }
        if (Cls.D2 in e.classes && on.folder != Folder.NONE) {
            val raw = if (on.folder == Folder.PYTHON) app.fds.core.pytask.PyTasks.phoneSources(id, args) else PATHS.flatMap { k -> when (val v = args[k]) {
                is JsonPrimitive -> listOfNotNull(v.takeIf { it.isString }?.content)
                is JsonArray -> v.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: "\u0000" }
                else -> emptyList()
            } }.filter { it.isNotBlank() && !(on.folder == Folder.PHONE_SIDE && app.fds.tools.game.Game.inWorkspace(it)) }   // 一头在手机、一头在工作区时，只有手机那头算手机文件夹
            if (raw.isEmpty()) unknown.add(Kind.FOLDER) else raw.forEach { r -> add(Kind.FOLDER, folder(r)?.takeIf { f -> f.none { it.isISOControl() } }) }
        }
        when (on.repo) {
            Repo.ARGUMENT -> add(Kind.REPO, normal(Kind.REPO, s("repo")))
            Repo.PATH -> s("path").split('/').let { if (it.size >= 2 && it[0] == "repos" && it[1].isNotBlank()) add(Kind.REPO, it[1]) }
            Repo.NONE -> {}
        }
        if (Effect.NETWORK in e.network) when (on.site) {
            Site.GITHUB -> add(Kind.SITE, "github.com")
            Site.SEARCH -> add(Kind.SITE, "cn.bing.com")
            Site.SERVICE -> add(Kind.SITE, app.fds.mcp.McpBook.host(s("server"))?.let { normal(Kind.SITE, it) })
            Site.URL, Site.URL_REQUIRED -> if (!args.containsKey("url")) unknown.add(Kind.SITE)
                else { val h = host(s("url")); if (h != null || Cls.E2 in e.classes || on.site == Site.URL_REQUIRED) add(Kind.SITE, h) }
            // 目的地是用户自己配对的手机，不是网站
            Site.NONE -> {}
        }
        return Targets(known, unknown)
    }

    fun hits(id: String, k: Kind, item: String, rule: String): Boolean =
        within(k, item, rule) || (k == Kind.REPO && !item.contains('/') && rule.substringAfter('/').equals(item, true)) || (k == Kind.FOLDER && target(id)?.deep == true && (item.isEmpty() || rule.startsWith("$item/", true)))

    /** 这一类操作的对象是哪一种；没有对象的返回 null。 */
    fun kindOf(c: Cls, id: String): Kind? = when (c) {
        Cls.B, Cls.C1, Cls.C2 -> Kind.APP
        Cls.D2 -> Kind.FOLDER
        Cls.F -> Kind.REPO
        Cls.E1, Cls.E2 -> if (target(id)?.repo == Repo.ARGUMENT || target(id)?.site == Site.GITHUB) Kind.REPO else Kind.SITE
        else -> null
    }
}

/**
 * 唯一的判断入口：一次调用 → 直接、询问、拒绝。纯逻辑，调用方不能传入「已允许」。
 * 顺序固定，前面的拒绝不会被后面的允许推翻：停用与仅对话 → 未归类与禁用 → 用户禁令 → 联网、通知、E3、E4 → 级别与名单。
 * 付款、密码、金融应用、FDS 权限页由 HardPolicy 另行拦截，任何结果都不能放宽。
 */
internal object CageGate {
    enum class Verdict { DIRECT, ASK, DENY }

    data class Decision(val verdict: Verdict, val reason: String = "", val asks: Set<Cls> = emptySet(),
                        /** 用户选「本次任务」时记下的范围；空 = 这一步只能逐次确认。 */
                        val grants: Set<Grant> = emptySet(),
                        /** 判断时看到的应用（不含桌面和系统界面），用来核对批准之后有没有换了应用。 */
                        val apps: Set<String> = emptySet(), val level: Level? = null, val generation: Long = 0L,
                        /** 能不能提供「以后都允许」。不能兑现的不给用户看这个选项。 */
                        val rememberable: Boolean = false,
                        /** 弹窗里要多告诉用户的一句：这一步可能是替谁做的。 */
                        val note: String = "") {
        /**
         * 执行前重新算出的 now 是否仍在当初的决定之内。级别或权限代次变了一律不算；
         * 直接执行的以新的判断为准；用户同意过的，应用和类别只能更少，不能更多。
         */
        fun stillCovers(now: Decision): Boolean = now.level == level && now.generation == generation && when (verdict) {
            Verdict.DENY -> now == this
            Verdict.DIRECT -> now.verdict == Verdict.DIRECT
            Verdict.ASK -> apps.containsAll(now.apps) && (now.verdict == Verdict.DIRECT || (now.verdict == Verdict.ASK && asks.containsAll(now.asks)))
        }

        /** 给用户和智能体看的说明：到底是什么变了。 */
        fun difference(now: Decision, name: (String) -> String): String = when {
            now.verdict == Verdict.DENY -> now.reason.ifEmpty { "权限不允许" }
            now.level != level || now.generation != generation -> "权限刚被改动"
            !apps.containsAll(now.apps) -> "同意时显示的是" + apps.map(name).sorted().joinToString("、").ifEmpty { "（无法读取）" } + "，现在是" + now.apps.map(name).sorted().joinToString("、")
            else -> "这一步现在需要更多权限"
        }
    }

    class Query(
        val id: String, val effect: ToolEffect?, val targets: Targets,
        /** true = 手机里的角色，false = 外部智能体。 */
        val local: Boolean,
        val record: CageRecord?, val snapshot: CageNetworkPolicy.Snapshot, val now: CageClock,
        /** 工具作者标了「必须确认」或高风险。 */
        val strict: Boolean = false,
        /** 与其他智能体共用同一个工作区。 */
        val sharedWorkspace: Boolean = true,
        /** 桌面、系统界面、输入法、FDS 自己：操作应用时必然经过。 */
        val infrastructure: (String) -> Boolean = { false },
        val granted: Set<Grant> = emptySet(),
        /** 用户勾过「以后都允许」。 */
        val remembered: Boolean = false,
        val account: Account? = null,
        /** 全局禁令，已经并在 record 里；对谁都一样，委托给别的角色也照样有效。 */
        val shared: Set<Ban> = emptySet(),
        /** 默认不替用户操作的应用，见 [Declined]。只在认得出对象时拦。 */
        val declined: Set<String> = emptySet(),
        /** 这台手机有没有 JavaScript 隔离环境。没有时 code.js 跑在网页内核里，不算隔离。 */
        val jsIsolated: Boolean = false,
        /** 这个工具要用到哪些功能，由工具的登记换算，见 [Feature.of]。 */
        val needs: Set<Feature> = emptySet(),
        /** 接手委托的那个角色，有本主体没有的能力：委托会绕过本主体的限制。 */
        val lends: Boolean = false
    )

    /** 任何级别都逐次确认：删除、系统级改动、联系他人。 */
    private val ONCE get() = app.fds.relay.Remember.ONCE
    /** 更新源和配对服务：改动会影响所有用户的安装包。 */
    private val CRITICAL_REPOS = setOf("sicufds/fds-releases", "sicufds/fds-relay")
    /** 本身不在应用里点或看：返回、切换页面、查操作路线。 */
    private val FREE = setOf("screen.back", "screen.nav", "playbook")
    /** 只会发往用户在设置里配置的识图、生图服务。 */
    private val FIXED_SERVICE = setOf("vision.look", "vision.detect", "image.gen")
    /** 会读出用户安排的本机工具；对外部智能体不直接开放。 */
    private val LOCAL_INFO = setOf("schedule.list", "notes.read", "task.steps", "fds.task_result")

    fun acceptsTemp(record: CageRecord, add: Lists): Boolean {
        if (record.suspended || !record.valid || !add.valid || add.empty) return false
        fun shut(c: Cls) = record.modes[c] == Rule.DENY
        if (add.apps.isNotEmpty() && shut(Cls.B) || add.folders.isNotEmpty() && shut(Cls.D2) || add.repos.isNotEmpty() && shut(Cls.F) || add.sites.isNotEmpty() && shut(Cls.E2)) return false
        record.inside?.mapNotNull { CageTarget.folder(it) }?.let { rules -> if (add.folders.any { f -> rules.none { CageTarget.within(Kind.FOLDER, f, it) } }) return false }
        return record.bans.none { ban ->
            val kind = ban.kind
            if (kind == null) when {
                ban.covers(Cls.B) || ban.covers(Cls.C1) -> add.apps.isNotEmpty()
                ban.covers(Cls.D2) -> add.folders.isNotEmpty()
                ban.covers(Cls.F) || ban.covers(Cls.E2) -> add.repos.isNotEmpty() || add.sites.isNotEmpty()
                else -> false
            } else add.of(kind).any { within ->
                CageTarget.within(kind, within, ban.value) || CageTarget.within(kind, ban.value, within)
            }
        }
    }

    fun alwaysAsk(id: String, t: Targets) = id in ONCE ||
        (id in setOf("gh.push", "gh.dispatch", "dev.ship") && (Kind.REPO in t.unknown || t.known[Kind.REPO].orEmpty().any { it.lowercase() in CRITICAL_REPOS }))

    fun decide(q: Query): Decision {
        val r = q.record ?: return deny("该智能体的权限记录无法读取，已停止操作。请用户在权限管理中检查。")
        val s = q.snapshot; val level = s.effectiveLevel
        if (r.suspended) return deny("该智能体已被用户暂停。")
        if (level == Level.CHAT) return deny("该智能体是 C 级（仅对话），不能操作设备。如需操作，请用户在「设置 → AI 权限 → 权限管理」中调整。")
        if (s.blocked) return deny("该智能体的权限不可用。")
        if (!r.valid) return deny("权限记录无效")
        // 没有级别的记录不该走到这里：换算在 CageAccess.enforcementRecord 里完成
        if (r.level == null) return deny("该智能体暂无信任级别。请用户在权限管理中选择。")
        val e = q.effect ?: return deny("这个工具尚未归入权限类别，不能使用。")
        if (!q.local && app.fds.core.tool.ToolBook[q.id]?.who == app.fds.core.tool.For.LOCAL) return deny(when {
            q.id.startsWith("remote.") -> "仅手机中的智能体可以控制另一台手机。"
            q.id.startsWith("plugin.") -> "只有手机中的智能体能运行插件。"
            q.id == "mcp.call" -> "只有手机中的智能体能用用户接进来的外部服务。"
            else -> "仅手机中的智能体可以使用这个工具。"
        })
        if (Cls.FORBIDDEN in e.classes) return deny("任何级别都不提供这个操作。")

        banned(q.id, e, q.targets, r.bans)?.let { return deny(it) }
        q.needs.firstOrNull { it in r.off }?.let { return deny("用户已对该智能体关闭「${it.label}」。不要换其他方式，也不要申请重新开启。") }
        e.classes.firstOrNull { r.modes[it] == Rule.DENY }?.let { return deny("用户已禁止该智能体进行「${label(it)}」操作。不要换其他方式，也不要申请重新开启。") }
        r.inside?.let { PhoneScope.refuse(q.id, e, q.targets, it) }?.let { return deny(it) }
        if (Cls.B in e.classes) q.targets.known[Kind.APP].orEmpty().firstOrNull { it in q.declined }?.let { return deny(Declined.why(it, q.id)) }

        if (!s.network && e.network.any { it != Effect.READ_NOTIFICATION }) return deny("用户已关闭该智能体的联网，不要申请重新开启。")
        if (!s.readNotifications && Effect.READ_NOTIFICATION in e.network) return deny("用户已关闭该智能体读取通知，不要申请重新开启。")

        if (e.network.isNotEmpty()) when (CageNetworkPolicy.check(s.copy(uploadApproved = true), e.network, q.account)) {
            CageNetworkPolicy.Decision.PASS_TO_CORE -> {}
            CageNetworkPolicy.Decision.LOCAL_E3_REQUIRED, CageNetworkPolicy.Decision.LOCAL_E3_CLOUD_REQUIRED ->
                return deny("需要用户在权限管理中特别授予「发送通知」，不能在这里申请。")
            CageNetworkPolicy.Decision.LOCAL_E4_REQUIRED -> return deny("需要用户在权限管理中把这个 AI 自有账号特别授予该智能体，不能在这里申请。")
            CageNetworkPolicy.Decision.DENY -> return deny(when {
                Effect.USE_ACCOUNT in e.network && q.account == null -> "无法确认要使用哪个 AI 自有账号，不能执行。"
                Effect.SEND_NOTIFICATION in e.network -> "当前级别不能代为发送消息。"
                else -> "当前级别不允许这个操作。"
            })
        }

        // Delegates run under another local principal. No remembered or temporary grant
        // can authorize borrowing that principal across a restriction.
        if (!q.local && e.delegates && ((r.bans - q.shared).isNotEmpty() || !s.network || !s.readNotifications || q.lends))
            return deny("当前限制不能传递给受托角色，已拒绝委托。")
        if (!q.local && e.delegates && level < Level.T)
            return Decision(Verdict.ASK, asks = setOf(e.main))
        // 用户在弹窗里明确勾过「以后都允许」的工具照办；Remember 清单已排除删除等高风险工具，委托不在内
        val rememberable = !(e.delegates && !q.local)

        if (q.id == "code.phone" && (!s.network || !s.readNotifications || r.bans.isNotEmpty()))
            return deny("旧脚本环境不能落实当前限制，请使用逐步检查的计划。")
        // 专用设备上的系统命令不逐次问（创始人 2026-12-24）；删文件、发短信、打电话照旧
        val once = alwaysAsk(q.id, q.targets) && !(level == Level.DPM && e.main == Cls.C2)
        val rules = e.classes.associateWith { r.mode(level, it) }
        if (Rule.DENY in rules.values) return deny("当前级别（${level.name}）不提供系统命令。")
        val asks = HashSet<Cls>()
        for ((c, rule) in rules) {
            val ok = when (rule) {
                Rule.DIRECT -> c != e.main || quiet(q, e, if (r.modes[c] == Rule.DIRECT && r.level == level) Level.T else level)
                Rule.LISTED -> listed(q, c, r.lists) || tempCovers(q, c)
                // 用户已同意操控某个应用时，离开它不再问
                Rule.ASK -> tempCovers(q, c) || (c == Cls.B && q.id in FREE && q.granted.any { it.cls == Cls.B })
                Rule.SPECIAL -> true
                Rule.DENY -> return deny("当前级别（${level.name}）不提供这个操作。")
            }
            if (!ok) asks.add(c)
        }
        if (once) return Decision(Verdict.ASK, asks = asks + e.main)
        if (asks.isEmpty() || (q.remembered && rememberable && asks.none { r.modes[it] == Rule.ASK })) return Decision(Verdict.DIRECT)
        val grants = asks.map { grantsFor(q, it) }
        if (grants.all { g -> g != null && g.all { x -> has(x, q.granted) } }) return Decision(Verdict.DIRECT)
        return Decision(Verdict.ASK, asks = asks, grants = if (grants.any { it == null }) emptySet() else grants.flatMap { it!! }.toSet(), rememberable = rememberable)
    }

    /**
     * 可能在替另一个智能体办事：两个身份都允许才行。对方被禁止的就禁止；对方要问用户的就每次都问，不提供「本次连接不再询问」。
     * 身份、级别和应用仍是执行者自己的，执行前照样重新核对。
     */
    fun both(own: Decision, asker: Decision, why: String): Decision = when {
        own.verdict == Verdict.DENY -> own
        asker.verdict == Verdict.DENY -> own.copy(verdict = Verdict.DENY, reason = why + asker.reason, asks = emptySet(), grants = emptySet(), rememberable = false, note = "")
        asker.verdict == Verdict.ASK -> own.copy(verdict = Verdict.ASK, asks = own.asks + asker.asks, grants = emptySet(), rememberable = false, note = listOf(own.note, why).filter { it.isNotEmpty() }.joinToString("\n"))
        else -> own
    }

    private fun deny(why: String) = Decision(Verdict.DENY, why)

    /** 命中返回理由。判断不了对象时按命中处理。 */
    private fun banned(id: String, e: ToolEffect, t: Targets, bans: Set<Ban>): String? {
        for (b in bans) {
            if (e.classes.none { b.covers(it) }) continue
            if (b.kind == null) return "用户禁止该智能体进行这一类操作。不要换其他方式，也不要申请解除。"
            if (t.known[b.kind].orEmpty().any { CageTarget.hits(id, b.kind, it, b.value) })
                return "用户禁止该智能体操作「${b.value}」。不要换其他方式，也不要申请解除。"
            if (b.kind in t.unknown) return "用户对部分${b.kind.label}设有禁令，这一步无法确认对象，不能执行。请改用能写明对象的工具。"
        }
        return null
    }

    private fun loose(q: Query) = q.id in ToolEffects.UNISOLATED || (q.id == "code.js" && !q.jsIsolated)

    /** 表里写「直接」的那些类，在 Z 级或对外部智能体时是否真的可以不问。 */
    private fun quiet(q: Query, e: ToolEffect, level: Level): Boolean {
        // 派出去的任务用的是手机里角色的权限，不能让外部智能体借此绕开自己的限制
        if (!q.local && level < Level.T && (Holds.PERSONAL in e.holds || q.id in LOCAL_INFO || loose(q) ||
            (q.sharedWorkspace && (Cls.D1 in e.classes || Holds.FILE in e.holds)))) return false
        return level > Level.Z || calm(q, e)
    }

    /** Z 级不问的范围：基础工具、自己的工作区、普通联网、读取通知。 */
    private fun calm(q: Query, e: ToolEffect): Boolean {
        if (Cls.REQUEST in e.classes) return true
        if (q.strict || q.id == "code.run") return false
        if (q.local) return true
        return !e.delegates && Holds.PERSONAL !in e.holds && q.id !in LOCAL_INFO && !loose(q) &&
            !(q.sharedWorkspace && (Cls.D1 in e.classes || Holds.FILE in e.holds))
    }

    private fun inLists(q: Query, c: Cls, l: Lists): Boolean {
        val k = CageTarget.kindOf(c, q.id) ?: return false
        val items = q.targets.known[k].orEmpty()
        if (k in q.targets.unknown || items.isEmpty()) return false
        val rest = if (k == Kind.APP) items.filterNot(q.infrastructure) else items.toList()
        return rest.all { i -> l.of(k).any { CageTarget.within(k, i, it) } }
    }

    private fun listed(q: Query, c: Cls, l: Lists): Boolean =
        (c == Cls.B && (q.id in FREE || q.id == "plan.run")) || inLists(q, c, l)

    private fun tempCovers(q: Query, c: Cls): Boolean {
        // 临时范围只补名单：操控、打开应用、文件、提交、开发。系统命令和个人信息不在内
        if (c != Cls.B && c != Cls.C1 && c != Cls.D2 && c != Cls.E2 && c != Cls.F) return false
        val t = q.record?.temp?.takeIf { it.live(q.now) } ?: return false
        return (c == Cls.B && q.id in FREE) || inLists(q, c, t.lists)
    }

    /** 「本次任务」能记住的范围；对象不明返回 null。 */
    private fun grantsFor(q: Query, c: Cls): List<Grant>? {
        if (q.id == "remote.run") return listOf(Grant(c, null, q.id))
        val k = CageTarget.kindOf(c, q.id) ?: return listOf(Grant(c, null, q.id))
        val items = q.targets.known[k].orEmpty()
        // 发往用户自己配置的固定服务，目的地不会变；其余不知道发往哪里的，逐次确认
        if (k in q.targets.unknown) return if (k == Kind.SITE && q.id in FIXED_SERVICE) listOf(Grant(c, null, q.id)) else null
        // 本来就没有对象的工具（手电筒、音量、闹钟、返回）只记这一个工具
        if (items.isEmpty()) return if ((c == Cls.C1 || c == Cls.C2 || c == Cls.F) && !CageTarget.stepped(q.id) || q.id in FREE) listOf(Grant(c, null, q.id)) else null
        val rest = if (k == Kind.APP) items.filterNot(q.infrastructure) else items.toList()
        if (rest.isEmpty()) return listOf(Grant(c, null, "桌面与系统界面"))
        if (k == Kind.FOLDER && q.id !in app.fds.tools.files.AppDataPath.IDS && rest.any { it.isEmpty() || !it.contains('/') && it.contains('.') }) return null
        return rest.map { Grant(c, k, if (k == Kind.FOLDER && q.id !in app.fds.tools.files.AppDataPath.IDS) parent(it) else it) }
    }

    private fun parent(path: String) = if (path.substringAfterLast('/').contains('.')) path.substringBeforeLast('/', path) else path

    private fun has(want: Grant, have: Set<Grant>) = have.any { it.cls == want.cls && it.kind == want.kind &&
        (if (want.kind == null) it.value == want.value else CageTarget.within(want.kind, want.value, it.value)) }

    fun label(c: Cls) = when (c) {
        Cls.A -> "基础工具"; Cls.B -> "操控"; Cls.C1 -> "打开应用、改设置"; Cls.C2 -> "系统命令"; Cls.D1 -> "工作区"; Cls.D2 -> "手机文件"
        Cls.E1 -> "联网"; Cls.E2 -> "提交与上传"; Cls.E3 -> "发送消息"; Cls.E4 -> "AI 自有账号"; Cls.F -> "开发"; Cls.P1 -> "读取通知"
        Cls.P2 -> "联系人、日历、剪贴板"; Cls.REQUEST -> "申请"; Cls.FORBIDDEN -> "禁用"
    }

    /** 弹窗里写给用户看的范围，例如「操控：微信」。 */
    fun describe(grants: Set<Grant>, tool: String, appName: (String) -> String): String =
        grants.groupBy { it.cls }.entries.joinToString("；") { (c, g) ->
            label(c) + "：" + g.joinToString("、") { if (it.kind == Kind.APP) appName(it.value) else if (it.kind == null && it.value == tool) "这个工具" else it.value } }
}
