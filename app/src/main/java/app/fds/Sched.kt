package app.fds

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.util.Calendar
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

class SchedTask(val id: Int, val hour: Int, val minute: Int, val daily: Boolean, val text: String, val enabled: Boolean, val macroId: Int = 0)

/**
 * 定时任务：到点由 FDS 在后台用 AI 做一件只读的事（查天气、汇总、计算等），把结果用通知告诉你。
 * 后台运行时不能操作手机：屏幕、点击、文件、Root 等工具全部关闭，需要批准的动作一律拒绝。
 * 时间是“大约”：系统为省电可能推迟几分钟。最好把 FDS 设为后台不限制。
 */
object Sched {
    const val MAX = 10
    const val ACTION_RUN = "app.fds.SCHED_RUN"
    private const val CHANNEL = "fds_sched"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun load(c: Context): List<SchedTask> = try {
        (Json.parseToJsonElement(prefs(c).getString("sched", "[]") ?: "[]") as JsonArray).mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            SchedTask(
                (o["id"] as JsonPrimitive).content.toInt(),
                (o["h"] as JsonPrimitive).content.toInt(),
                (o["m"] as JsonPrimitive).content.toInt(),
                (o["daily"] as? JsonPrimitive)?.booleanOrNull ?: true,
                (o["text"] as JsonPrimitive).content,
                (o["on"] as? JsonPrimitive)?.booleanOrNull ?: true,
                (o["mac"] as? JsonPrimitive)?.intOrNull ?: 0
            ).takeIf { t -> t.macroId == 0 } // 旧版本的“回放动作”定时任务，功能已删除，直接丢掉
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(c: Context, list: List<SchedTask>) {
        val arr = JsonArray(list.map {
            buildJsonObject {
                put("id", it.id); put("h", it.hour); put("m", it.minute)
                put("daily", it.daily); put("text", it.text); put("on", it.enabled)
            }
        })
        prefs(c).edit().putString("sched", arr.toString()).apply()
    }

    /** 返回新任务编号；已满或参数不对返回 null。 */
    fun add(c: Context, hour: Int, minute: Int, daily: Boolean, text: String): Int? {
        val list = load(c)
        if (list.size >= MAX || text.isBlank() || hour !in 0..23 || minute !in 0..59) return null
        val id = (list.maxOfOrNull { it.id } ?: 0) + 1
        val t = SchedTask(id, hour, minute, daily, text.trim().take(200), true)
        save(c, list + t)
        schedule(c, t)
        return id
    }

    fun remove(c: Context, id: Int) {
        cancel(c, id)
        save(c, load(c).filter { it.id != id })
    }

    fun setEnabled(c: Context, id: Int, on: Boolean) {
        val list = load(c).map { if (it.id == id) SchedTask(it.id, it.hour, it.minute, it.daily, it.text, on, it.macroId) else it }
        save(c, list)
        list.firstOrNull { it.id == id }?.let { if (on) schedule(c, it) else cancel(c, id) }
    }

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

    private fun setAt(c: Context, id: Int, at: Long) {
        try {
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
                .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, id))
        } catch (e: Exception) {
            // 下次打开 FDS 会重新安排
        }
    }

    fun schedule(c: Context, t: SchedTask) {
        if (t.enabled) setAt(c, t.id, nextTime(t))
    }

    fun cancel(c: Context, id: Int) {
        try {
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c, id))
        } catch (e: Exception) {
        }
    }

    fun rescheduleAll(c: Context) {
        for (t in load(c)) schedule(c, t)
    }

    /** 闹钟响了。在后台线程里调用。 */
    fun fire(app: FdsApp, id: Int) {
        val t = load(app).firstOrNull { it.id == id } ?: return
        if (!t.enabled) return
        if (app.runner.running) {
            setAt(app, id, System.currentTimeMillis() + 10 * 60_000L) // 正在执行别的任务，十分钟后再试
            return
        }
        // 先安排好下一次（每天）或删除（一次），再执行
        if (t.daily) schedule(app, t) else remove(app, id)
        app.log.add("—— 定时任务：" + t.text)
        val wf = if (t.text.startsWith(Workflows.SCHED_TAG)) Workflows.load(app).firstOrNull { it.schedId == id } else null
        if (wf != null) WorkflowRuns.begin(app, wf)
        app.runner.runHeadless(t.text) { answer ->
            if (wf != null) WorkflowRuns.onTaskDone(answer) else notify(app, t, answer)
        }
    }

    private fun notify(app: FdsApp, t: SchedTask, answer: String) {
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
        if (intent.action != Sched.ACTION_RUN) return
        val id = intent.getIntExtra("id", -1)
        if (id < 0) return
        val app = context.applicationContext as FdsApp
        val wl = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fds:sched")
        try { wl.acquire(3 * 60_000L) } catch (e: Exception) { }
        Thread {
            try {
                Sched.fire(app, id)
            } catch (e: Throwable) {
                app.log.add("定时任务出错：" + (e.message ?: e.javaClass.simpleName))
            }
        }.start()
    }
}

/** 开机后重新安排所有定时任务（闹钟会在重启时丢失）。 */
class SchedBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            try { Sched.rescheduleAll(context) } catch (e: Exception) { }
            try { Reminders.rearmAll(context) } catch (e: Exception) { }
            try { app.fds.Later.rearm(context) } catch (e: Exception) { }
            // 更新或开机后：之前开着 AI 连接，就自动连回去，不用再点“刷新状态”
            try { app.fds.relay.pair.PairingHost.sync(context) } catch (e: Exception) { }
        }
    }
}
