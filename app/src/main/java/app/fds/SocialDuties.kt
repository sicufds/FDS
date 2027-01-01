package app.fds

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.side.SideScreen
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A personal selection is task-local. It never writes an AI account or changes app ownership. */
internal data class DutyAccount(
    val pkg: String, val label: String, val created: Long, val nick: String, val canComment: Boolean,
    val twin: Boolean, val personal: Boolean
) {
    val id get() = if (personal) "self:$pkg" else SocialAccounts.key(pkg,twin)
    val title get() = label + (if (twin) "（分身）" else "") + (if (nick.isBlank()) "" else " · $nick")
}

/** An assignment is a schedule, never a permission grant. Only the verified settings UI can create one. */
internal object SocialDuties {
    const val ACTION = "app.fds.SOCIAL_DUTY"
    private const val KEY = "social_duties_v1"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun uuid() = UUID.randomUUID().toString()

    private fun ai(c: Context): List<DutyAccount> {
        val p = prefs(c)
        val roles = SocialAccounts.roles(p)
        return AiAccounts.all(p).filter { it.created > 0 && roles[it.id] == SocialAccounts.AI &&
            SocialGuard.isSocial(it.pkg) && !app.fds.tools.screen.ScreenPrivacy.isMoneyApp(it.pkg) }
            .map { DutyAccount(it.pkg,it.label,it.created,it.nick,it.canComment,it.twin,false) }
    }

    private fun personal(c: Context, pkg: String, nick: String): DutyAccount? {
        val p = prefs(c)
        if (!SocialGuard.isSocial(pkg) || app.fds.tools.screen.ScreenPrivacy.isMoneyApp(pkg) ||
            OwnAccounts.isOwn(p,pkg) || AiAccounts.all(p).any { it.pkg == pkg }) return null
        return try {
            val pm = c.packageManager
            val info = pm.getPackageInfo(pkg,0)
            val label = pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
            if (info.firstInstallTime <= 0L || pm.getLaunchIntentForPackage(pkg)?.component?.packageName != pkg) null
            else DutyAccount(pkg,label,info.firstInstallTime,nick,false,false,true)
        } catch (_: Exception) { null }
    }

    fun accounts(c: Context): List<DutyAccount> {
        val own = ai(c)
        val apps = try {
            c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                .map { it.activityInfo.packageName }.distinct().filter { it in SocialGuard.APPS }
                .mapNotNull { personal(c,it,"") }.sortedBy { it.label }
        } catch (_: Exception) { emptyList() }
        return own + apps
    }

    private fun parse(c: Context): List<Duty> {
        val a = JSONArray(prefs(c).getString(KEY, "[]") ?: "[]")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Duty(o.getString("id"), o.getString("role"), o.getString("account"), o.getLong("created"),
                o.getInt("hour"), o.getInt("minute"), o.getString("kinds").split(",").map { name -> DutyKind.valueOf(name) }.toSet(),
                DutyReply.valueOf(o.getString("reply")), o.getString("note"), o.getBoolean("enabled"),
                o.getLong("next"), o.getLong("last"), o.getString("status"), o.getString("rev"), o.getString("nick"), o.getString("day"))
        }.also { l -> require(l.size <= 32 && l.distinctBy { it.id }.size == l.size) }
    }

    fun list(c: Context) = try { parse(c) } catch (_: Exception) { emptyList() }

    private fun store(c: Context, items: List<Duty>): Boolean {
        val array = JSONArray()
        for (t in items) array.put(JSONObject().put("id",t.id).put("role",t.role).put("account",t.account)
            .put("created",t.created).put("hour",t.hour).put("minute",t.minute)
            .put("kinds",t.kinds.joinToString(",") { it.name }).put("reply",t.reply.name)
            .put("note",t.note).put("enabled",t.enabled).put("next",t.next).put("last",t.last)
            .put("status",t.status).put("rev",t.revision).put("nick",t.nick).put("day",t.day))
        return prefs(c).edit().putString(KEY, array.toString()).commit()
    }

    private fun alarm(c: Context, t: Duty, at: Long = t.next): Boolean = try {
        val intent = Intent(c, SchedReceiver::class.java).setAction(ACTION)
            .setData(Uri.fromParts("fds-duty", t.id, null))
        val pi = PendingIntent.getBroadcast(c, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val mgr = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (!t.enabled || at == 0L) mgr.cancel(pi)
        else mgr.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        true
    } catch (_: Exception) { false }

    fun target(c: Context, t: Duty): DutyAccount? {
        if (t.account.startsWith("self:")) {
            val pkg = t.account.removePrefix("self:")
            if (pkg !in SocialGuard.APPS) return null
            return personal(c,pkg,t.nick)?.takeIf { it.id == t.account && it.created == t.created }
        }
        return ai(c).singleOrNull { it.id == t.account && it.created == t.created }
    }

    fun warning(c: Context, t: Duty): String? {
        val p = prefs(c)
        if (t.role !in Characters.ids(p)) return "智能体已删除"
        if (!app.fds.launcher.BuiltInShell.supported) return "后台执行需要安卓 12 或以上版本"
        val a = target(c, t) ?: return "账号已变更，请重新选择"
        if (t.revision.isNotBlank() && !DutyRules.match(t, a.id, a.created, a.nick)) return "账号资料已变更，请重新核对并保存"
        if (a.nick.isBlank()) return "请先登记平台主页显示的昵称"
        if (a.personal && t.reply == DutyReply.REPLY) return "个人账号仅可汇总或拟回复"
        if (OwnAccounts.isOwn(p,a.pkg) == a.personal || a.twin || AppLaunch.hasTwin(c,a.pkg) ||
            (!a.personal && AiAccounts.all(p).count { it.pkg == a.pkg } != 1))
            return "无法确认原版与分身归属，暂不执行此账号的任务"
        if (t.reply == DutyReply.REPLY && (!a.canComment || a.nick.isBlank())) return "允许回复需要登记昵称并开启该账号的评论与回复权限"
        if (CageAccess.effective(c, Principals.localId(t.role)) == Level.CHAT) return "该智能体仅可对话，请先核对智能体权限"
        if (t.reply == DutyReply.REPLY && OwnAccounts.left(p) <= 0) return "今日互动额度已用完"
        return null
    }

    @Synchronized fun save(c: Context, draft: Duty, original: Duty?): String? {
        val items = try { parse(c) } catch (_: Exception) { return "无法读取原任务，未覆盖" }
        if (draft.role !in Characters.ids(prefs(c))) return "智能体已删除"
        if (original != null && (original.role != draft.role || original.id != draft.id || original !in items))
            return "任务已变化，请重新打开"
        if (original == null && draft.id.isNotBlank()) return "任务编号无效"
        val a = target(c, draft) ?: return "账号已变更，请重新选择"
        if (a.nick.isBlank() || a.nick.length > 60 || a.nick.any { it.isISOControl() }) return "请核对平台昵称，限 60 字"
        if (a.personal && draft.reply == DutyReply.REPLY) return "个人账号仅可汇总或拟回复"
        if (draft.nick != a.nick) return "账号昵称已变化，请重新确认"
        if (draft.reply == DutyReply.REPLY && (!a.canComment || a.nick.isBlank())) return "请先登记昵称并开启回复权限"
        DutyRules.conflict(items, draft)?.let { return it }
        val fresh = draft.copy(id = draft.id.ifEmpty { uuid() }, revision = uuid(), note = draft.note.trim(),
            nick = a.nick, status = "", last = 0, day = original?.day.orEmpty())
        val t = fresh.copy(next = if (fresh.enabled) DutyRules.next(fresh, System.currentTimeMillis()) else 0)
        if (!alarm(c, t)) return "系统未能登记闹钟，未保存"
        if (!store(c, items.filterNot { it.id == t.id } + t)) {
            alarm(c, original ?: t.copy(enabled = false))
            return "保存失败，请检查存储空间"
        }
        return null
    }

    @Synchronized private fun change(c: Context, t: Duty, next: Duty?): Boolean {
        val all = list(c)
        if (t !in all) return false
        if (!store(c, all.mapNotNull { if (it.id == t.id) next else it })) return false
        return true
    }
    private fun stop(c: Context, t: Duty, forget: Boolean): String? {
        if (!change(c,t,if (forget) null else t.copy(enabled=false,next=0,status="已暂停",revision=uuid())))
            return "任务已变化，请重新打开"
        alarm(c,t,0)
        return null
    }
    @Synchronized fun pause(c: Context, t: Duty) = stop(c,t,false)
    @Synchronized fun remove(c: Context, t: Duty) = stop(c,t,true)
    @Synchronized fun drop(c: Context, role: String) {
        for (t in list(c).filter { it.role == role }) remove(c,t)
    }

    /** 任务只在后台屏幕上做，用户的屏幕留给用户。返回现在开不了后台屏幕的原因。会查服务和窗口，不要在界面线程调用。 */
    private fun stage(c: Context, t: Duty, pkg: String): String? = when {
        !CageAccess.has(c, Principals.localId(t.role), app.fds.core.cage.Feature.ADVANCED) -> "该智能体的「系统命令」已禁止，无法在后台执行"
        CageAccess.enforcementRecord(c, Principals.localId(t.role))?.let { it.modes[app.fds.core.cage.Cls.C2] == app.fds.core.cage.ToolEffects.Rule.DENY || Ability.banned(it, app.fds.core.cage.Cls.C2) } != false -> "该智能体被禁止使用系统命令，无法在后台执行"
        !app.fds.launcher.BuiltInShell.ready() -> "高级权限服务未运行，无法在后台执行"
        SideScreen.userHas(pkg) -> "您正在使用该应用"
        else -> null
    }

    private fun usable(c: Context) = try {
        (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive &&
            !(c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    } catch (_: Exception) { false }

    private fun rearmOne(c: Context, old: Duty, next: Duty, at: Long = next.next) {
        if (change(c,old,next) && !alarm(c,next,at))
            change(c,next,next.copy(enabled=false,next=0,status="系统未能安排下次执行，请恢复任务"))
    }
    @Synchronized fun rearm(c: Context) {
        val now = System.currentTimeMillis()
        for (t in list(c)) {
            if (t.role !in Characters.ids(prefs(c))) { remove(c,t); continue }
            if (!t.enabled) continue
            val overdue = t.next in 1..now
            val late = overdue && DutyRules.expired(t,now)
            val note = when {
                late -> "错过本次时段，已跳过"
                t.status == RUNNING && DutyFence.active?.id != t.id -> "上次执行中断，未重复处理"
                else -> t.status
            }
            val due = if (overdue && !late) t.next else DutyRules.next(t,now)
            rearmOne(c,t,t.copy(next=due,status=note),maxOf(now+2000,due))
        }
    }

    private const val RUNNING = "执行中"
    private fun postpone(c: Context, t: Duty, now: Long, reason: String) {
        val retry = now + DutyRules.RETRY
        if (DutyRules.expired(t,retry)) {
            rearmOne(c,t,t.copy(next=DutyRules.next(t,now),last=now,status="$reason，已跳过本次"))
        } else rearmOne(c,t,t.copy(status="$reason，稍后再试"),retry)
    }

    /** Receiver dispatch runs off the UI thread. Claim a slot before handing it to the agent. */
    @Synchronized fun fire(app: FdsApp, id: String) {
        val t = list(app).singleOrNull { it.id == id && it.enabled } ?: return
        val now = System.currentTimeMillis()
        if (now < t.next) { alarm(app,t); return }
        if (DutyRules.expired(t,now)) {
            rearmOne(app,t,t.copy(next=DutyRules.next(t,now),last=now,status="错过本次时段，已跳过"))
            return
        }
        val p = prefs(app)
        if (t.role !in Characters.ids(p)) { remove(app,t); return }
        val why = warning(app,t)
        if (why != null) {
            rearmOne(app,t,t.copy(next=DutyRules.next(t,now),last=now,status=why))
            return
        }
        if (!usable(app)) return postpone(app,t,now,"手机未解锁或已熄屏")
        if (app.runner.taskBusy || GroupRun.busy != null || restoring || DutyFence.active != null)
            return postpone(app,t,now,"智能体正在忙碌")
        val acct = target(app,t) ?: return postpone(app,t,now,"账号不可用")
        val ambiguous = runCatching {
            AppLaunch.inventory(app, includeClones = true, pkg = acct.pkg) { it == acct.pkg }.any { it.twin }
        }.getOrDefault(true)
        if (ambiguous) {
            rearmOne(app,t,t.copy(next=DutyRules.next(t,now),last=now,status="应用分身归属不明确，已跳过"))
            return
        }
        stage(app,t,acct.pkg)?.let { return postpone(app,t,now,it) }
        val me = Principals.localId(t.role)
        val side = try {
            SideScreen.close(me)   // 上次留下的不接着用
            SideScreen.open(app,me,Characters.nameOf(app,t.role))
        } catch (_: Exception) { return postpone(app,t,now,"未能打开后台屏幕") }
        // 只关这一次开的那块，不会误关后来新开的
        fun leave() = Thread({ if (SideScreen.of(me) === side) SideScreen.close(me) }, "fds-duty-close").start()
        val back = Characters.activeId(p)
        val moved = t.role != back
        if (moved && !Characters.switch(app,t.role)) { leave(); return postpone(app,t,now,"智能体正在忙碌") }
        val claim = t.copy(day=DutyRules.day(now), last=now, status=RUNNING)
        val booked = claim.copy(next=DutyRules.next(claim,now))
        var sent = false
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish(result: String) {
            if (!finished.compareAndSet(false,true)) return
            try {
                synchronized(this) {
                    val current = list(app).firstOrNull { it.id == booked.id }
                    if (current != null && DutyRules.same(booked,current) && current.last == now)
                        change(app,current,current.copy(status=result))
                }
            } finally { leave(); if (moved) restore(app,t.role,back) }
        }
        try {
            if (!change(app,t,booked)) return
            if (!alarm(app,booked)) {
                change(app,booked,booked.copy(next=0,enabled=false,status="闹钟安排失败，任务已暂停"))
                return
            }
            if (!usable(app) || warning(app,booked)!=null || Characters.activeId(p)!=booked.role) return
            val prompt = DutyFence.goal(booked,acct)
            sent = app.runner.startDuty(booked,prompt) { result ->
                finish(when {
                    result.startsWith("已停止") -> "已停止"
                    result.isBlank() || WorkflowRuns.isFailureAnswer(result) -> "未完成，详情见该智能体的对话"
                    !DutyFence.matched(booked) -> "未能核对主页昵称，详情见该智能体的对话"
                    else -> "本轮已结束，详情见该智能体的对话"
                })
            }
        } catch (_: Exception) {
            finish("启动失败，请检查模型和权限")
        } finally { if (!sent) finish("未能开始，请检查模型和权限") }
    }

    @Volatile private var restoring = false
    private fun restore(app: FdsApp, from: String, back: String, attempt: Int = 0) {
        restoring = true
        Handler(Looper.getMainLooper()).postDelayed({
            val p = prefs(app)
            val retry = Characters.activeId(p) == from && back in Characters.ids(p) &&
                !Characters.switch(app,back) && attempt < 20
            if (retry) restore(app,from,back,attempt+1) else restoring=false
        },500)
    }

    fun valid(c: Context,t: Duty) = usable(c) && Characters.activeId(prefs(c))==t.role &&
        DutyRules.same(t,list(c).singleOrNull { it.id == t.id }) && warning(c,t)==null
}
