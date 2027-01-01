package app.fds

import android.content.Context
import android.content.Intent
import app.fds.core.cage.*
import app.fds.core.cage.CageNetworkPolicy.Account
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.ToolDescriptor
import app.fds.tools.screen.FdsAccessibilityService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 把手机上的实际情况（前台窗口、链接去向、权限记录）交给 [CageGate]。Core 在提交时、批准后、执行前各调用一次，不缓存。
 * holder：「本次任务」授权挂在谁身上——本地任务的身份快照，或外部智能体的这次连接；它没了，授权就没了。
 */
internal object CageRuntime {
    private data class Held(val grant: Grant, val level: Level, val subject: String, val generation: Long)
    private val held = java.util.WeakHashMap<Any, MutableSet<Held>>()

    /** 只在用户于本机弹窗选了「本次任务」之后调用。级别变化后不再有效。 */
    fun allowTask(c: Context, subject: String, holder: Any, decision: CageGate.Decision) = synchronized(held) {
        val level = CageAccess.effective(c, subject)
        if (level == decision.level && decision.generation == CageAccess.generation(subject))
            held.getOrPut(holder) { HashSet() }.addAll(decision.grants.map { Held(it, level, subject, decision.generation) })
    }
    /** 用户在申请弹窗里同意「仅授权本次任务」：只放行写明的对象。权限代次变了就不记。 */
    fun allowTask(c: Context, subject: String, holder: Any, grants: Set<Grant>, generation: Long): Boolean = synchronized(held) {
        val level = CageAccess.effective(c, subject)
        if (level == Level.CHAT || generation != CageAccess.generation(subject)) return false
        held.getOrPut(holder) { HashSet() }.addAll(grants.map { Held(it, level, subject, generation) })
        true
    }

    /** 正在执行的这个工具是谁调用的。由 Core 在执行线程上设置，工具参数改不了。 */
    class Caller(val subject: String, val holder: Any)
    private val calling = ThreadLocal<Caller>()
    fun caller(): Caller? = calling.get()
    fun <T> calledBy(subject: String, holder: Any?, block: () -> T): T {
        val old = calling.get()
        if (holder == null) calling.remove() else calling.set(Caller(subject, holder))
        return try { app.fds.tools.files.FsScope.on(subject, block) } finally { if (old == null) calling.remove() else calling.set(old) }
    }

    private fun granted(subject: String, holder: Any?, level: Level): Set<Grant> = if (holder == null) emptySet() else
        synchronized(held) { held[holder]?.filter { it.level == level && it.subject == subject && it.generation == CageAccess.generation(subject) }?.map { it.grant }?.toSet() ?: emptySet() }

    /** 正在显示的应用窗口。读不出某个窗口属于谁时返回空，按「判断不了」处理。 */
    fun visibleApps(): Set<String>? {
        // 切换界面的一瞬间，新窗口可能还读不出内容；稍等再看，仍读不出才算判断不了
        repeat(3) { i -> windowsNow()?.let { return it }; if (i < 2) try { Thread.sleep(80) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return null } }
        return null
    }

    private fun windowsNow(): Set<String>? = try {
        val s = FdsAccessibilityService.instance
        val own = s?.packageName
        val names = s?.let { TouchTarget.front(panes(it), own, OwnScreens.visible()) }
        if (s != null && names != null && names.isEmpty())
            s.rootInActiveWindow?.packageName?.toString()?.takeIf { it != own || OwnScreens.visible() }?.let { setOf(it) }
        else names
    } catch (_: Exception) { null }

    private fun panes(s: FdsAccessibilityService): List<Pane> {
        val screen = app.fds.side.SideScreen.realMetrics(s)
        val area = (screen.widthPixels.toFloat() * screen.heightPixels).coerceAtLeast(1f)
        return s.windows.map { w ->
            val r = android.graphics.Rect().also { w.getBoundsInScreen(it) }
            // Android 13 起能拿到真正接住触摸的区域，更早的只有外框
            val region = if (android.os.Build.VERSION.SDK_INT >= 33) android.graphics.Region().also { w.getRegionInScreen(it) } else null
            Pane(w.type, try { w.root?.packageName?.toString() } catch (_: Exception) { null }, w.layer,
                r.width().toFloat() * r.height() / area, w.isActive, region != null) { x, y -> region?.contains(x, y) ?: r.contains(x, y) }
        }
    }

    /**
     * 桌面、系统界面、FDS 自己：操作应用时必然经过，不要求列入名单。
     * 系统设置里有一个备用桌面，没有默认桌面时会解析到它；设置绝不能因此算作桌面。
     */
    internal fun infrastructure(c: Context): (String) -> Boolean {
        val home = try { c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
            ?.takeIf { it != "android" && !app.fds.tools.screen.ScreenPrivacy.settingsPackage(it) && !app.fds.tools.screen.ScreenPrivacy.isMoneyApp(it) } } catch (_: Exception) { null }
        return { it == home || it == c.packageName || it == "com.android.systemui" }
    }

    /** 链接最终交给哪个应用；要用户选择或查不到时返回空。 */
    private fun opens(c: Context, id: String, a: JsonObject): String? {
        val url = (a["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (url.isEmpty() || id !in setOf("device.open_url", "device.open_link", "social.open")) return null
        return try { c.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)), 0)?.activityInfo?.packageName?.takeIf { it != "android" } } catch (_: Exception) { null }
    }

    /** AI 自有账号以本机登记的为准，不看工具参数里的名字。只有一个，或每个都已特授时才能确定。 */
    private fun account(c: Context, subject: String, e: ToolEffect?, a: JsonObject, allowed: Set<Account>): Account? {
        val service = e?.accountService ?: return null
        val pkg = (a["package"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val list = AiAccounts.all(c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)).filter { pkg.isEmpty() || it.pkg == pkg }
            .map { Account(subject, service, it.id) }
        return if (list.size == 1) list.first() else list.firstOrNull { it !in allowed } ?: list.firstOrNull()
    }

    private fun remembered(c: Context, subject: String, id: String, a: JsonObject): Boolean {
        fun s(k: String) = (a[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val key = app.fds.relay.Remember.key(id, s("url"), s("upload").isNotBlank()) ?: return false
        if (!Principals.remote(subject)) return false
        return AgentGrants.has(c, subject, key)
    }

    /** 外部 AI 可能正替另一个智能体办事时，按两者中更严的判断，见 [OnBehalf]。 */
    fun decide(c: Context, subject: String, holder: Any?, d: ToolDescriptor, a: JsonObject): CageGate.Decision {
        val own = alone(c, subject, holder, d, a)
        if (own.verdict == CageGate.Verdict.DENY) return own
        // 智能体启动的插件：问不问用户按插件自己的级别，但那个智能体做不了的事，不能借插件做成
        app.fds.plugin.PluginLanes.starter(subject)?.let { who ->
            val asker = alone(c, who, null, d, a, subject)
            if (asker.verdict == CageGate.Verdict.DENY) return CageGate.both(own, asker, "启动这个插件的「" + (OnBehalf.name(c, who) ?: "智能体") + "」不能做这一步：")
        }
        if (!subject.startsWith("ext:")) return own
        return try {
            OnBehalf.askers(c, subject).fold(own) { now, who ->
                CageGate.both(now, alone(c, who, null, d, a, subject), "「" + (OnBehalf.name(c, who) ?: "另一个智能体") + "」刚请求过该 AI 协助，本步骤可能由其代为执行，按两者中更严格的权限判断。")
            }
        } catch (_: Exception) { CageGate.Decision(CageGate.Verdict.DENY, "权限判断出错，为了安全先不执行。") }
    }

    /** 浏览器里的每一步都算在它现在所在的网站头上；参数里没有网址，由这里补，智能体改不了。 */
    private fun placed(subject: String, id: String, a: JsonObject): JsonObject = if (!id.startsWith("browser.") || id == "browser.open") a
        else JsonObject(a + ("url" to kotlinx.serialization.json.JsonPrimitive(app.fds.browse.Browser.urlOf(subject))))

    /** seat：真正在动手的是谁。替别人再判断一次时，浏览器开着哪个网站要看动手的那一个。 */
    private fun alone(c: Context, subject: String, holder: Any?, d: ToolDescriptor, raw: JsonObject, seat: String = subject): CageGate.Decision = try {
        val a = placed(seat, d.id, raw)
        // 还没有打开网页：这一步只会得到「先打开」，没有可问的
        val e = if (d.id.startsWith("browser.") && d.id != "browser.open" && app.fds.browse.Browser.urlOf(seat).isEmpty()) ToolEffects.of("browser.close") { "" } else ToolEffects.of(d.id) { ToolEffects.arg(d.id, a, it) }
        val generation = CageAccess.generation(subject)
        val snap = CageAccess.snapshot(c, subject)
        // 插件是别人写的代码，虽然跑在手机里，也按外部智能体那一套更严的规则判断
        val local = subject.startsWith("local:") && !app.fds.plugin.Plugins.isRole(subject.removePrefix("local:"))
        val targets = if (e == null) Targets() else CageTarget.of(d.id, e, a, if (Cls.B in e.classes) visibleApps() else null, opens(c, d.id, a))
        val infra = infrastructure(c)
        CageGate.decide(CageGate.Query(
            d.id, e, targets,
            local, CageAccess.enforcementRecord(c, subject), snap, CageAccess.clock(c),
            strict = d.approval == ApprovalMode.ALWAYS || d.risk == RiskLevel.HIGH,
            sharedWorkspace = !local && Workspaces.assigned(c, Workspaces.REMOTE) == null,
            jsIsolated = d.id == "code.js" && app.fds.core.isolation.JsBox.supported,
            infrastructure = infra, granted = granted(subject, holder, snap.effectiveLevel),
            remembered = remembered(c, subject, d.id, a), account = account(c, subject, e, a, snap.e4), shared = CageAccess.commonBans(c).orEmpty(), declined = CageAccess.declined(c), needs = Feature.of(d),
            lends = !local && e?.delegates == true && CageAccess.lends(c, subject)
        )).copy(apps = targets.known[Kind.APP].orEmpty(), level = snap.effectiveLevel, generation = generation)
            .let { app.fds.tools.files.FsScope.on(subject) { RemotePictures.careful(c, e, raw, it) } }
            .takeIf { generation == CageAccess.generation(subject) } ?: CageGate.Decision(CageGate.Verdict.DENY, "权限已变化")
    } catch (_: Exception) { CageGate.Decision(CageGate.Verdict.DENY, "权限判断出错，为了安全先不执行。") }

    /**
     * 弹窗关掉后画面要一点时间才稳定。在限定时间内反复核对，稳定下来且没有扩大就算数。
     * 返回空 = 仍然有效；否则是说明，写明变了什么。
     */
    fun settle(expected: CageGate.Decision, maxMs: Long, name: (String) -> String = { it }, now: () -> CageGate.Decision): String? {
        val end = android.os.SystemClock.elapsedRealtime() + maxMs
        while (true) {
            val v = now()
            if (expected.stillCovers(v)) return null
            if (v.generation != expected.generation || v.verdict == CageGate.Verdict.DENY || android.os.SystemClock.elapsedRealtime() >= end) return expected.difference(v, name)
            try { Thread.sleep(120) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return "已停止" }
        }
    }

    /** 执行期间仍要遵守的应用范围，挂在执行线程上，由点击、输入的最终出口核对。 */
    class Scope(private val bans: Set<String>, private val declined: Set<String>, private val only: ((String) -> Boolean)?) {
        constructor(bans: Set<String>, only: ((String) -> Boolean)?) : this(bans, emptySet(), only)
        val strict: Boolean get() = bans.isNotEmpty()
        /** 除了默认不操作的那些应用，没有别的限制：认不出窗口属于谁时照常执行。 */
        val loose: Boolean get() = bans.isEmpty() && only == null
        /** 接住点击的那个窗口。状态栏和导航栏随时都在，只受禁令限制。 */
        fun permits(pkg: String): Boolean = bans.none { it.equals(pkg, true) } && pkg !in declined && (only == null || TouchTarget.systemUi(pkg) || only.invoke(pkg))
        /** front：窗口列表里有读不出来的窗口时，退而看前台应用；设了应用禁令时不退让。 */
        fun allows(apps: Set<String>?, front: String? = null): Boolean = when {
            apps.isNullOrEmpty() -> front !in declined && (loose || bans.isEmpty() && !front.isNullOrBlank() && only?.invoke(front) == true)
            else -> apps.none { p -> p in declined || bans.any { it.equals(p, true) } } && (only == null || apps.all(only))
        }
    }
    private val scope = ThreadLocal<Scope>()
    /** 这一步获准的范围。按住不放的手指要带着它，直到松开。 */
    internal fun held(): Scope? = scope.get()

    /** 执行时要守的禁令：自己的，加上启动它的那个智能体的。记录读不出来返回空。 */
    private fun bansOf(c: Context, subject: String): Set<Ban>? {
        val own = CageAccess.enforcementRecord(c, subject)?.bans ?: return null
        val who = app.fds.plugin.PluginLanes.starter(subject) ?: return own
        return own + (CageAccess.enforcementRecord(c, who)?.bans ?: return null)
    }

    /** Direct and approved actions both keep the exact inspected application set. */
    fun scopeFor(c: Context, subject: String, d: ToolDescriptor, apps: Set<String>): Scope? {
        val all = bansOf(c, subject) ?: return Scope(emptySet()) { false }
        val declined = CageAccess.declined(c)
        val e = ToolEffects.of(d.id) { "" }
        if (e == null || Cls.B !in e.classes || CageTarget.stepped(d.id) || CageTarget.leaving(d.id)) return null
        val bans = all.filter { it.kind == Kind.APP && it.covers(Cls.B) }.map { it.value }.toSet()
        // 上网页版、派给别的应用这类工具会自己切换应用，只核对禁令
        // 判断时就读不出有哪些应用（部分机型、游戏）：没有应用禁令时按原有规则执行，否则会什么都点不了
        if (d.id.startsWith("screen.")) return if (apps.isEmpty() && bans.isEmpty()) Scope(bans, declined, null) else Scope(bans, declined) { it in apps }
        return Scope(bans, declined, null)
    }

    fun <T> within(s: Scope?, block: () -> T): T {
        val old = scope.get()
        if (s == null) scope.remove() else scope.set(s)
        return try { block() } finally { if (old == null) scope.remove() else scope.set(old) }
    }

    /** 点击、滑动、输入落下前的最后一次核对。 */
    fun touchAllowed(): Boolean = scope.get()?.allows(visibleApps(), try { FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }) ?: true
    /** 直接操作控件时，控件必须属于允许的应用。 */
    fun nodeAllowed(pkg: String?): Boolean = scope.get()?.let { s -> if (pkg.isNullOrBlank()) !s.strict else s.permits(pkg) } ?: true
    /** 手势落下前核对落点：最上面那个窗口也得在允许范围内。返回空 = 可以点；否则说明挡着什么。 */
    fun covered(c: Context, points: List<Pair<Int, Int>>): String? {
        val s = scope.get() ?: return null
        val service = FdsAccessibilityService.instance ?: return "无障碍服务未运行"
        val panes = try { panes(service) } catch (_: Exception) { return if (s.strict) "无法识别该位置的窗口" else null }
        return covered(c, s, panes, points)
    }
    /** 看过一遍的窗口布局。按住的手指一段接一段地走，同一个画面里 100 毫秒内不用每段都重新读一遍所有窗口。 */
    internal class Sight(private val c: Context, private val s: Scope?, private val panes: List<app.fds.core.cage.Pane>?, private val generation: Long, private val at: Long) {
        val fresh get() = BridgeForeground.generation() == generation && System.nanoTime() - at < 100_000_000L
        fun covered(points: List<Pair<Int, Int>>): String? = if (s == null) null else if (panes == null) (if (s.strict) "无法识别该位置的窗口" else null) else covered(c, s, panes, points)
    }
    /** 现在的窗口布局；空 = 前面的应用不在允许范围内。 */
    internal fun sight(service: FdsAccessibilityService): Sight? {
        val g = BridgeForeground.generation(); val t = System.nanoTime(); if (!touchAllowed()) return null
        val s = scope.get(); return Sight(service, s, if (s == null) null else try { panes(service) } catch (_: Exception) { null }, g, t)
    }
    private fun covered(c: Context, s: Scope, panes: List<app.fds.core.cage.Pane>, points: List<Pair<Int, Int>>): String? {
        for ((x, y) in points) {
            val pkg = TouchTarget.blocker(panes, x, y, c.packageName, s.strict, s::permits) ?: continue
            if (pkg.isEmpty() && s.loose) continue
            return when (pkg) {
                "" -> "无法识别该位置所属的应用窗口"
                c.packageName -> "该位置被 FDS 悬浮窗遮挡"
                else -> "落点上盖着「" + appName(c, pkg) + "」的窗口，不在这次允许的范围内"
            }
        }
        return null
    }
    /** 网页跳转的每一站都按网站禁令再查。没有主体（用户自己操作）时不限制。 */
    fun siteAllowed(host: String): Boolean = sites.get()?.none { CageTarget.within(Kind.SITE, host.lowercase().trimEnd('.'), it) } ?: true
    private val sites = ThreadLocal<Set<String>>()
    /** 正在用的这个智能体不能去的网站。 */
    fun sitesNow(): Set<String> = sites.get().orEmpty()
    /** 通知按来源应用过滤。 */
    fun sourceAllowed(pkg: String): Boolean = sources.get()?.none { it.equals(pkg, true) } ?: true
    private val sources = ThreadLocal<Set<String>>()
    fun <T> withSources(c: Context, subject: String, block: () -> T): T {
        val bans = requireNotNull(bansOf(c, subject))
        sources.set(bans.filter { it.kind == Kind.APP }.map { it.value }.toSet())
        sites.set(bans.filter { it.kind == Kind.SITE && (it.covers(Cls.E1) || it.covers(Cls.E2)) }.map { it.value }.toSet())
        return try { block() } finally { sources.remove(); sites.remove() }
    }

    fun appName(c: Context, pkg: String): String = try {
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }
}
