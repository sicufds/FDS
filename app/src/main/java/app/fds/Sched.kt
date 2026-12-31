package app.fds

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class SchedTask(val id: Int, val hour: Int, val minute: Int, val daily: Boolean, val text: String, val enabled: Boolean, val macroId: Int = 0,
    /** 该做的时间。因为手机在忙往后推时不变，才看得出晚了多久。0 = 旧记录，还没算过。 */ val at: Long = 0,
    /** 已经开始做的时间；做完清掉。FDS 重新启动时还在，说明上次做到一半进程没了。 */ val begun: Long = 0,
    /** 上一次没做成的原因，显示给用户；做成了是空。 */ val said: String = "")

/**
 * 定时任务：到点由 FDS 在后台用 AI 做一件只读的事（查天气、汇总、计算等），把结果用通知告诉你。
 * 后台运行时不能操作手机：屏幕、点击、文件、Root 等工具全部关闭，需要批准的动作一律拒绝。
 * 时间是“大约”：系统为省电可能推迟几分钟。最好把 FDS 设为后台不限制。
 */
object Sched {
    const val MAX = 10
    const val ACTION_RUN = "app.fds.SCHED_RUN"
    private const val CHANNEL = "fds_sched"

    private const val SOON = 60_000L
    private const val WAIT = 10 * 60_000L
    private const val HOUR = 3_600_000L
    private val lock = Any()
    /** 这个进程里正在做的那一个。 */
    @Volatile private var live = 0

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun load(c: Context): List<SchedTask> = parse(prefs(c).getString("sched", "[]") ?: "[]")

    /** 一条坏了只丢那一条，不连累别的。 */
    internal fun parse(text: String): List<SchedTask> = try {
        (Json.parseToJsonElement(text) as JsonArray).mapNotNull { try {
            val o = it as? JsonObject ?: return@mapNotNull null
            SchedTask(
                (o["id"] as JsonPrimitive).content.toInt(),
                (o["h"] as JsonPrimitive).content.toInt(),
                (o["m"] as JsonPrimitive).content.toInt(),
                (o["daily"] as? JsonPrimitive)?.booleanOrNull ?: true,
                (o["text"] as JsonPrimitive).content,
                (o["on"] as? JsonPrimitive)?.booleanOrNull ?: true,
                (o["mac"] as? JsonPrimitive)?.intOrNull ?: 0,
                (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
                (o["begun"] as? JsonPrimitive)?.longOrNull ?: 0L,
                (o["said"] as? JsonPrimitive)?.contentOrNull ?: ""
            ).takeIf { t -> t.macroId == 0 && t.hour in 0..23 && t.minute in 0..59 } // 旧版本的“回放动作”定时任务，功能已删除，直接丢掉
        } catch (e: Exception) { null } }
    } catch (e: Exception) {
        emptyList()
    }

    internal fun encode(list: List<SchedTask>): String = JsonArray(list.map {
        buildJsonObject {
            put("id", it.id); put("h", it.hour); put("m", it.minute)
            put("daily", it.daily); put("text", it.text); put("on", it.enabled)
            put("at", it.at); put("begun", it.begun); put("said", it.said)
        }
    }).toString()

    /** 所有改动都走这里：界面、智能体和闹钟同时改，不会互相盖掉。写到磁盘上才算数。 */
    private fun edit(c: Context, change: (List<SchedTask>) -> List<SchedTask>): List<SchedTask> = synchronized(lock) {
        val old = load(c); val new = change(old)
        if (new != old) prefs(c).edit().putString("sched", encode(new)).commit()
        new
    }
    private fun editOne(c: Context, id: Int, change: (SchedTask) -> SchedTask?): SchedTask? =
        edit(c) { l -> l.mapNotNull { if (it.id == id) change(it) else it } }.firstOrNull { it.id == id }

    /** 返回新任务编号；已满、参数不对或系统没让设闹钟，返回 null。 */
    fun add(c: Context, hour: Int, minute: Int, daily: Boolean, text: String): Int? {
        if (text.isBlank() || hour !in 0..23 || minute !in 0..59) return null
        var id = 0
        edit(c) { l ->
            if (l.size >= MAX) l else {
                // 工作流还记着的编号不能再用，不然删掉的那条会和新的混在一起
                id = maxOf(l.maxOfOrNull { it.id } ?: 0, Workflows.load(c).maxOfOrNull { it.schedId } ?: 0) + 1
                l + SchedTask(id, hour, minute, daily, text.trim().take(200), true).let { it.copy(at = nextTime(it)) }
            }
        }
        if (id == 0) return null
        if (!arm(c, id)) { remove(c, id); return null }
        return id
    }

    fun remove(c: Context, id: Int) {
        cancel(c, id)
        editOne(c, id) { null }
    }

    fun setEnabled(c: Context, id: Int, on: Boolean) {
        editOne(c, id) { it.copy(enabled = on, said = "", at = nextTime(it)) }
        if (on) arm(c, id) else cancel(c, id)
    }

    // ---- 纯逻辑（有测试） ----

    /** 晚多久还值得做：只做一次的 12 小时内都补，每天的过了 3 小时就等明天。 */
    internal fun tooLate(t: SchedTask, now: Long) = t.at > 0 && now - t.at > (if (t.daily) 3 else 12) * HOUR

    /** 这次没做成。每天的等下一次；只做一次的留在列表里停着，由用户决定要不要再约，不悄悄消失。 */
    internal fun failed(t: SchedTask, why: String, now: Long): SchedTask =
        if (t.daily) t.copy(begun = 0, said = why, at = if (t.at > now) t.at else nextTime(t, now)) else t.copy(begun = 0, said = why, enabled = false)

    /** FDS 重新启动、手机开机时，每一条该变成什么样。 */
    internal fun afterRestart(t: SchedTask, now: Long): SchedTask = when {
        t.begun > 0 -> failed(t, "执行过程中 FDS 被系统关闭，未自动重试", now)
        !t.enabled -> t
        t.at <= 0 -> t.copy(at = nextTime(t, now))
        tooLate(t, now) -> failed(t, "预定时间手机关机或 FDS 未运行，任务未执行", now)
        // 可能换了时区，重新算；马上就到的不动，免得跳到明天
        t.at - now >= SOON -> t.copy(at = nextTime(t, now))
        else -> t
    }

    /** 闹钟该几点响；0 = 不用响。已经过点的一分钟后补上。 */
    internal fun ring(t: SchedTask, now: Long): Long = if (!t.enabled || t.begun > 0) 0 else if (t.at > now) t.at else now + SOON

    fun nextTime(t: SchedTask, now: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, t.hour)
        cal.set(Calendar.MINUTE, t.minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= now + 5_000) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    private fun pending(c: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        c.applicationContext, 4000 + id,
        Intent(c.applicationContext, SchedReceiver::class.java).setAction(ACTION_RUN).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun setAt(c: Context, id: Int, at: Long): Boolean = try {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, id))
        true
    } catch (e: Exception) {
        false // 下次打开 FDS 会重新安排
    }

    private fun arm(c: Context, id: Int): Boolean {
        val at = ring(load(c).firstOrNull { it.id == id } ?: return false, System.currentTimeMillis())
        return at == 0L || setAt(c, id, at)
    }

    fun cancel(c: Context, id: Int) {
        try {
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c, id))
        } catch (e: Exception) {
        }
    }

    fun rescheduleAll(c: Context) {
        try { SocialDuties.rearm(c) } catch (_: Exception) { }
        val now = System.currentTimeMillis(); var before = emptyList<SchedTask>()
        val after = edit(c) { l -> before = l; l.map { if (it.id == live) it else afterRestart(it, now) } }
        for (t in after) if (t.id != live) {
            arm(c, t.id)
            if (t.said.isNotEmpty() && before.none { it.id == t.id && it.said == t.said && it.begun == t.begun }) notify(c, t, t.said)
        }
    }

    /** 闹钟响了。在后台线程里调用。任务记录一直留到真的做完。 */
    fun fire(app: FdsApp, id: Int) {
        val t = load(app).firstOrNull { it.id == id } ?: return
        val now = System.currentTimeMillis()
        if (!t.enabled || t.begun > 0) return
        if (t.at > now + SOON) { arm(app, id); return }
        if (tooLate(t, now)) return miss(app, id, "预定时间后手机持续执行其他任务，未能执行")
        val wf = if (t.text.startsWith(Workflows.SCHED_TAG)) Workflows.load(app).firstOrNull { it.schedId == id } else null
        var answer: String? = null
        val no = try {
            // 工作流用它现在的完整步骤：定时记录里只存了前 200 字
            app.runner.runHeadless(if (wf != null) Workflows.schedText(wf) else t.text, {
                live = id
                editOne(app, id) { it.copy(begun = System.currentTimeMillis(), said = "", at = if (it.daily) nextTime(it) else it.at) }
                cancel(app, id)
                app.log.add("—— 定时任务：" + t.text)
                if (wf != null) WorkflowRuns.begin(app, wf, "sched")
            }) { answer = it }
        } catch (e: Throwable) {
            app.log.add("定时任务出错：" + (e.message ?: e.javaClass.simpleName)); answer = "发生错误，已停止"; null
        }
        if (no != null) {
            if (!no.later) return miss(app, id, no.why)
            app.log.add("定时任务等待中：" + no.why + "，十分钟后再试"); setAt(app, id, now + WAIT)
            return
        }
        val said = answer.orEmpty()
        if (WorkflowRuns.isFailureAnswer(said)) editOne(app, id) { failed(it, "执行失败：" + said.ifBlank { "AI 未返回内容" }.take(80), System.currentTimeMillis()) }
        else editOne(app, id) { if (it.daily) it.copy(begun = 0) else null }
        live = 0; arm(app, id)
        if (wf == null || !WorkflowRuns.onTaskDone(said, "sched")) notify(app, t, said)
    }

    private fun miss(app: FdsApp, id: Int, why: String) {
        val t = editOne(app, id) { failed(it, why, System.currentTimeMillis()) } ?: return
        arm(app, id); app.log.add("定时任务未执行：" + t.text + "（" + why + "）"); notify(app, t, "本次未执行：$why")
    }

    private fun notify(app: Context, t: SchedTask, answer: String) {
        try {
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "定时任务", NotificationManager.IMPORTANCE_DEFAULT))
            val tap = PendingIntent.getActivity(app, 2, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(app, CHANNEL)
                .setContentTitle("定时任务：" + t.text.take(20))
                .setContentText(answer.take(80))
                .setStyle(Notification.BigTextStyle().bigText(answer.take(600)))
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            nm.notify(3000 + t.id, n)
        } catch (e: Exception) {
            // 没有通知权限时结果仍然在日志里
        }
    }
}

/** 闹钟到点。不导出：只有 FDS 自己能触发。 */
class SchedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SocialDuties.ACTION) {
            val dutyId = intent.data?.schemeSpecificPart ?: return
            val host = context.applicationContext as FdsApp
            AwakeHold.go(context) {
                try { SocialDuties.fire(host, dutyId) }
                catch (e: Exception) { host.log.add("账号任务未能启动 " + e.javaClass.simpleName) }
            }
            return
        }
        if (intent.action != Sched.ACTION_RUN) return
        val id = intent.getIntExtra("id", -1)
        if (id < 0) return
        val app = context.applicationContext as FdsApp
        AwakeHold.go(context) {
            try {
                Sched.fire(app, id)
            } catch (e: Throwable) {
                app.log.add("定时任务出错：" + (e.message ?: e.javaClass.simpleName))
            }
        }
    }
}

/** 开机后重新安排所有定时任务（闹钟会在重启时丢失）。 */
class SchedBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 换了时区或改了时间：按新的当地时间重新定，不然早上八点会在别的钟点响
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED || intent.action == Intent.ACTION_TIME_CHANGED) { try { Sched.rescheduleAll(context) } catch (e: Exception) { }; return }
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            try { Sched.rescheduleAll(context) } catch (e: Exception) { }
            try { app.fds.Later.rearm(context) } catch (e: Exception) { }
            // 更新或开机后：之前开着 AI 连接，就自动连回去，不用再点“刷新状态”
            try { app.fds.relay.pair.PairingHost.sync(context) } catch (e: Exception) { }
        }
    }
}
