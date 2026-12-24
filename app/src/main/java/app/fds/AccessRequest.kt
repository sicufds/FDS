package app.fds

import android.content.Context
import app.fds.core.cage.AccessAsk
import app.fds.core.cage.CageGate
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageTarget
import app.fds.core.cage.Kind
import app.fds.core.cage.Lists
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * trust.request：智能体一次说清要用什么，用户点一次。手机里的角色和外部智能体共用。
 * 不写 level = 临时，只在本次任务（外部：本次连接）内有效；写了 level = 申请长期权限，用户可以只给本次任务。
 * 智能体只能申请：DPM 不能申请，禁令不能申请解除，长期申请被拒绝后同一个任务里不再弹窗。
 */
internal object AccessRequest {
    class Outcome(val granted: Boolean, val note: String)

    private val refused = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, Boolean>())
    /** 已确认、等任务结束再生效的长期权限，跟着申请它的那个任务。只在内存里，FDS 被关掉就作废。 */
    private val later = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, () -> String>())

    /** 解析不了或不允许申请的对象，整次不申请，并说明是哪一个。 */
    fun parse(a: JsonObject, findApp: ((String) -> String?)? = null): Pair<AccessAsk?, String> {
        fun list(k: String) = when (val v = a[k]) {
            null -> emptyList()
            is JsonArray -> v.map { (it as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() }
            else -> listOf("")
        }
        var lists = Lists()
        for ((key, kind) in listOf("apps" to Kind.APP, "folders" to Kind.FOLDER, "repos" to Kind.REPO, "sites" to Kind.SITE)) {
            val raw = list(key)
            if (raw.size > 20) return null to "$key 一次最多 20 个"
            // 智能体常常只知道应用的名字。能在手机上唯一对应到一个应用就用它，否则说清楚，不拿不存在的应用去问用户
            val ok = raw.map { if (kind == Kind.APP && findApp != null) findApp(it) ?: return null to "手机上没有找到唯一对应的应用：${it.take(60)}。先用 device.list_apps 查包名，再申请一次" else it }
                .map { CageTarget.normal(kind, it) ?: return null to "$key 里有写法不对的一项：${it.take(60).ifEmpty { "（空）" }}" }
            if (kind == Kind.APP) ok.firstOrNull { ScreenPrivacy.isMoneyApp(it) || ScreenPrivacy.settingsPackage(it) || it.startsWith("app.fds.") }
                ?.let { return null to "不能申请这个应用：$it" }
            lists = lists.with(kind, ok.toSet())
        }
        val l = (a["level"] as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase().orEmpty()
        val level = if (l.isEmpty()) null else Level.values().firstOrNull { it.name == l } ?: return null to "level 只能是 G 或 T"
        val h = (a["hours"] as? JsonPrimitive)?.intOrNull ?: AccessAsk.DEFAULT_HOURS
        return AccessAsk(level, lists, h.takeIf { it != 0 }) to ""
    }

    private fun findApp(c: Context, raw: String): String? {
        val apps = try {
            c.packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
                .map { it.loadLabel(c.packageManager).toString() to it.activityInfo.packageName }.distinctBy { it.second }
        } catch (_: Exception) { return raw }
        return appNamed(apps, raw)
    }

    /** 包名完全一致，或名字完全一致且只有一个，或名字里包含且只有一个。apps：名字 to 包名。 */
    internal fun appNamed(apps: List<Pair<String, String>>, raw: String): String? {
        val s = raw.trim(); if (s.isEmpty()) return null
        apps.firstOrNull { it.second.equals(s, true) }?.let { return it.second }
        val same = apps.filter { it.first.trim().equals(s, true) }
        return (same.ifEmpty { apps.filter { it.first.contains(s, true) } }).singleOrNull()?.second
    }

    /** 弹窗并等用户决定，只能在后台线程调用。holder：任务或连接，它结束授权就没了。live：调用方还在不在。 */
    fun run(c: Context, subject: String, name: String, holder: Any, args: JsonObject, live: () -> Boolean): Outcome {
        val (ask, wrong) = parse(args) { findApp(c, it) }
        if (ask == null) return Outcome(false, "没有弹窗，用户还不知道：$wrong。")
        val record = CageAccess.enforcementRecord(c, subject) ?: return Outcome(false, "权限记录无法读取，不能申请。请用户在权限管理中检查。")
        val current = CageAccess.effective(c, subject)
        ask.problem(record, current, CageAccess.snapshot(c, subject).blocked, CageAccess.declined(c))?.let { return Outcome(false, "没有弹窗：$it") }
        if (ask.longTerm && refused[holder] == true) return Outcome(false, "用户在这次任务里已经拒绝过长期权限，不要再申请。需要时逐步操作，由用户逐次确认。")
        val generation = CageAccess.generation(subject)
        val external = subject.startsWith("ext:")
        val here = if (external) "本次连接" else "本次任务"
        val reason = (args["reason"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().filter { !it.isISOControl() }.take(200)
        val names = Kind.values().filter { ask.lists.of(it).isNotEmpty() }.joinToString("\n") { k ->
            k.label + "：" + ask.lists.of(k).sorted().joinToString("、") { if (k == Kind.APP) CageRuntime.appName(c, it) else it } }
        val target = maxOf(ask.level ?: current, current)
        val hours = when (val h = ask.hours) { null -> "不限时"; in 1..47 -> "$h 小时"; else -> "${h / 24} 天" + if (h % 24 > 0) " ${h % 24} 小时" else "" }
        val body = (if (reason.isNotEmpty()) "用途：$reason\n" else "") + names + "\n删除仍会询问；支付、密码和 FDS 自身权限始终不可用。"
        val role = subject.removePrefix("local:").takeIf { !external }
        val picked = (c.applicationContext as FdsApp).approver.show(
            if (!ask.longTerm) ApprovalCard.Spec(ApprovalCard.TEMP, name, "${here}内使用以下内容", body, avatarKey = role, level = current)
            else ApprovalCard.Spec(ApprovalCard.LONG, name, if (target > current) "升级信任级别" else "加入长期名单", body, avatarKey = role, level = current,
                change = if (target > current) current to target else null, check = "仅授权$here", checked = true,
                noteOn = "只放行上面列出的内容，${here}结束后失效，级别不变。",
                noteOff = (if (target > current) "$hours" + (if (ask.hours != null) "，到期后降级" else "") else "一直有效，可在权限管理中移除") +
                    (if (external) "。" else "。本次任务先放行上面列出的内容，任务结束后生效。") + "下一步需要你本人确认。"))
        if (picked == ApprovalCard.DENY) {
            if (ask.longTerm) refused[holder] = true
            return Outcome(false, "用户没有同意（或 60 秒没回应）。不要再申请，请逐步操作或直接问用户。")
        }
        if (!live()) return Outcome(false, "任务或连接已结束，没有授权。")
        fun task() = CageRuntime.allowTask(c, subject, holder, ask.taskGrants(), generation)
        if (!ask.longTerm || picked == ApprovalCard.ALLOW_CHECKED)
            return if (task()) Outcome(true, if (ask.longTerm) "用户没有给长期权限，只同意${here}使用列出的内容；${here}结束就失效，下次还会询问。告诉用户时照实说，不要说长期权限已生效。" else "用户只授权了$here：列出的内容可以直接用，其余仍会询问。") else Outcome(false, "权限刚刚被改动，没有授权。")

        val answer = CompletableFuture<Pair<Boolean, String>>()
        // 0 等确认，1 用户已确认，2 不等了。等不到结果时已经告诉智能体没有保存，之后再点确认也不能生效
        val turn = java.util.concurrent.atomic.AtomicInteger(0)
        CageAccess.saveFromRequest(c, subject, name, ask, generation,
            if (external) null else { act -> later[holder] = act }, { live() && turn.compareAndSet(0, 1) }) { ok, msg -> answer.complete(ok to msg) }
        val (ok, msg) = try { answer.get(125, TimeUnit.SECONDS) } catch (_: Exception) {
            if (turn.compareAndSet(0, 2)) false to "用户没有完成确认"
            else try { answer.get(10, TimeUnit.SECONDS) } catch (_: Exception) { false to "确认的结果不明，请用户在权限管理中查看" } }
        if (!ok) { refused[holder] = true; return Outcome(false, "长期权限没有保存：$msg。不要再申请，请逐步操作或直接问用户。") }
        if (external) return Outcome(true, "用户已同意长期权限，现在生效。")
        task()
        return Outcome(true, "用户已同意长期权限，任务结束后生效。本次任务内，列出的内容可以直接用，其余仍会询问。")
    }

    /** 任务结束时由 AgentRunner 调用。返回这次有没有长期权限要生效。 */
    fun taskEnded(holder: Any, log: (String) -> Unit): Boolean {
        val act = later.remove(holder) ?: return false
        log("【权限】" + act()); return true
    }
}
