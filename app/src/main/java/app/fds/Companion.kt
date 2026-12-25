package app.fds

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

// ---------------------------------------------------------------------------------------------
// 健康小提醒：喝水、久坐、整点报时。固定台词，不调用 AI，不耗 token；晚上 22 点到早上 8 点不打扰。
// ---------------------------------------------------------------------------------------------

object Reminders {
    const val ACTION = "app.fds.REMIND"
    private const val CHANNEL = "fds_remind"

    class Kind(val id: String, val code: Int, val label: String, val hint: String)

    val KINDS = listOf(
        Kind("water", 5101, "喝水提醒", "每 90 分钟提醒一次"),
        Kind("stand", 5102, "久坐提醒", "每 60 分钟提醒站起来动一动"),
        Kind("chime", 5103, "整点报时", "每个整点让悬浮球报一下时间")
    )

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun enabled(c: Context, k: Kind): Boolean = prefs(c).getBoolean("remind_" + k.id, false)

    fun set(c: Context, k: Kind, on: Boolean) {
        prefs(c).edit().putBoolean("remind_" + k.id, on).apply()
        if (on) arm(c, k) else cancel(c, k)
    }

    /** 开机或打开 App 时，把已经开启的提醒重新安排上。 */
    fun rearmAll(c: Context) {
        for (k in KINDS) if (enabled(c, k)) arm(c, k)
    }

    private fun pending(c: Context, k: Kind): PendingIntent = PendingIntent.getBroadcast(
        c.applicationContext, k.code,
        Intent(c.applicationContext, ReminderReceiver::class.java).setAction(ACTION).putExtra("kind", k.id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun nextAt(k: Kind, now: Long): Long = when (k.id) {
        "water" -> now + 90 * 60_000L
        "stand" -> now + 60 * 60_000L
        else -> {
            val cal = java.util.Calendar.getInstance()
            cal.timeInMillis = now
            cal.set(java.util.Calendar.MINUTE, 0)
            cal.set(java.util.Calendar.SECOND, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            cal.add(java.util.Calendar.HOUR_OF_DAY, 1)
            cal.timeInMillis
        }
    }

    private fun arm(c: Context, k: Kind) {
        try {
            val am = c.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val at = nextAt(k, System.currentTimeMillis())
            if (k.id == "chime" && (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, k))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c, k))
            }
        } catch (e: Exception) {
        }
    }

    private fun cancel(c: Context, k: Kind) {
        try {
            (c.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c, k))
        } catch (e: Exception) {
        }
    }

    fun onAlarm(c: Context, kindId: String) {
        val k = KINDS.firstOrNull { it.id == kindId } ?: return
        if (!enabled(c, k)) return
        arm(c, k) // 先安排下一次
        val hour = java.time.LocalTime.now().hour
        if (hour >= 22 || hour < 8) return // 夜里不打扰
        when (k.id) {
            "water" -> announce(c, k, "喝口水吧", "已经过去一阵子啦，喝几口水，眼睛也休息一下。", "HAPPY", true)
            "stand" -> announce(c, k, "站起来动一动", "坐了好一会儿了，起来走走、伸个懒腰。", "CURIOUS", true)
            else -> announce(c, k, "整点报时", "现在是 $hour 点整。", "HAPPY", false)
        }
    }

    private fun announce(c: Context, k: Kind, title: String, text: String, emotion: String, notify: Boolean) {
        if (notify) {
            try {
                val nm = c.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "健康小提醒", NotificationManager.IMPORTANCE_LOW))
                val tap = PendingIntent.getActivity(c, 4, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                nm.notify(
                    k.code,
                    Notification.Builder(c, CHANNEL).setContentTitle(title).setContentText(text)
                        .setSmallIcon(android.R.drawable.ic_menu_info_details).setContentIntent(tap).setAutoCancel(true).build()
                )
            } catch (e: Exception) {
            }
        }
        try {
            c.applicationContext.startService(
                Intent(c.applicationContext, FloatingBallService::class.java)
                    .setAction(FloatingBallService.ACTION_SAY).putExtra("line", text).putExtra("emotion", emotion)
            )
        } catch (e: Exception) {
        }
    }
}

/** 健康小提醒的闹钟到点。不导出。 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Reminders.ACTION) Reminders.onAlarm(context, intent.getStringExtra("kind").orEmpty())
    }
}
