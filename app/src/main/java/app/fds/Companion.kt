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
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// 陪伴小功能：专注番茄钟、一句话记账、每日早报。数据都只存在本机，番茄钟和记账不调用 AI，不耗 token。

private fun cSchema(props: JsonObject, required: List<String> = emptyList()): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    if (required.isNotEmpty()) put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun cStr(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun cInt(): JsonObject = buildJsonObject { put("type", "integer") }
private fun cNum(): JsonObject = buildJsonObject { put("type", "number") }

private fun cDesc(id: String, name: String, description: String, schema: JsonObject, approval: ApprovalMode, readOnly: Boolean) =
    ToolDescriptor(
        id = id, version = 1, name = name, description = description, inputSchema = schema,
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = approval, timeoutMs = 10_000, readOnly = readOnly
    )

private fun cArg(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull

// ---------------------------------------------------------------------------------------------
// 专注番茄钟
// ---------------------------------------------------------------------------------------------

object Focus {
    private const val CHANNEL = "fds_focus"
    const val ACTION_ALARM = "app.fds.FOCUS_ALARM"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c.applicationContext, 5000,
        Intent(c.applicationContext, FocusReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun arm(c: Context, at: Long) {
        try {
            val am = c.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c))
            }
        } catch (e: Exception) {
            // 打开 FDS 时状态页会按时间显示，只是提醒可能不准
        }
    }

    fun phase(c: Context): String = prefs(c).getString("focus_phase", "") ?: ""

    fun doneToday(c: Context): Int {
        val p = prefs(c)
        return if (p.getString("focus_day", "") == LocalDate.now().toString()) p.getInt("focus_count", 0) else 0
    }

    fun start(c: Context, workMin: Int, restMin: Int): String {
        val w = workMin.coerceIn(5, 120)
        val r = restMin.coerceIn(0, 30)
        val end = System.currentTimeMillis() + w * 60_000L
        prefs(c).edit().putString("focus_phase", "work").putLong("focus_end", end).putInt("focus_rest", r).apply()
        arm(c, end)
        say(c, "开始专注啦，$w 分钟后叫你。", "PROUD")
        return "开始专注 $w 分钟" + (if (r > 0) "，之后休息 $r 分钟" else "")
    }

    fun stop(c: Context) {
        prefs(c).edit().putString("focus_phase", "").apply()
        try {
            (c.applicationContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c))
        } catch (e: Exception) {
        }
    }

    fun status(c: Context): String {
        val p = prefs(c)
        val ph = phase(c)
        val left = ((p.getLong("focus_end", 0L) - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
        val today = doneToday(c)
        val head = when (ph) {
            "work" -> "专注中，还剩约 $left 分钟"
            "break" -> "休息中，还剩约 $left 分钟"
            else -> "现在没有在专注"
        }
        return head + "；今天已完成 $today 个"
    }

    /** 闹钟响了（专注结束或休息结束）。 */
    fun onAlarm(c: Context) {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        when (phase(c)) {
            "work" -> {
                val day = LocalDate.now().toString()
                val n = (if (p.getString("focus_day", "") == day) p.getInt("focus_count", 0) else 0) + 1
                p.edit().putString("focus_day", day).putInt("focus_count", n).apply()
                val rest = p.getInt("focus_rest", 5)
                if (rest > 0) {
                    val end = now + rest * 60_000L
                    p.edit().putString("focus_phase", "break").putLong("focus_end", end).apply()
                    arm(c, end)
                    announce(c, "专注完成，今天第 $n 个", "辛苦啦。休息 $rest 分钟，喝口水、动一动。", "HAPPY")
                } else {
                    p.edit().putString("focus_phase", "").apply()
                    announce(c, "专注完成，今天第 $n 个", "辛苦啦。", "HAPPY")
                }
            }
            "break" -> {
                p.edit().putString("focus_phase", "").apply()
                announce(c, "休息结束", "想再来一轮的话，告诉我一声。", "PROUD")
            }
        }
    }

    private fun announce(c: Context, title: String, text: String, emotion: String) {
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "专注提醒", NotificationManager.IMPORTANCE_DEFAULT))
            val tap = PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(
                5001,
                Notification.Builder(c, CHANNEL).setContentTitle(title).setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_menu_info_details).setContentIntent(tap).setAutoCancel(true).build()
            )
        } catch (e: Exception) {
        }
        say(c, "$title。$text", emotion)
    }

    /** 让悬浮球说一句（悬浮球没在运行就算了）。 */
    private fun say(c: Context, line: String, emotion: String) {
        try {
            c.applicationContext.startService(
                Intent(c.applicationContext, FloatingBallService::class.java)
                    .setAction(FloatingBallService.ACTION_SAY).putExtra("line", line).putExtra("emotion", emotion)
            )
        } catch (e: Exception) {
        }
    }
}

/** 番茄钟闹钟到点。不导出。 */
class FocusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Focus.ACTION_ALARM) Focus.onAlarm(context)
    }
}

class FocusStartTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = cDesc(
        "focus.start", "开始专注", "开始一个番茄钟：minutes 是专注分钟数（默认 25），break_minutes 是之后的休息分钟数（默认 5，0 表示不休息）。" +
            "到点会用通知和悬浮球提醒用户，不用你再做什么。用户说“陪我专注/学习/工作一会儿”时用它。",
        cSchema(props("minutes" to cInt(), "break_minutes" to cInt())), ApprovalMode.NEVER, false
    )

    override fun describeAction(arguments: JsonObject): String = "开始专注 " + (cArg(arguments, "minutes") ?: "25") + " 分钟"

    override fun execute(arguments: JsonObject): JsonObject {
        val m = cArg(arguments, "minutes")?.toIntOrNull() ?: 25
        val b = cArg(arguments, "break_minutes")?.toIntOrNull() ?: 5
        return buildJsonObject { put("started", Focus.start(app, m, b)) }
    }
}

class FocusStopTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = cDesc("focus.stop", "结束专注", "结束当前的番茄钟（专注或休息）。", cSchema(buildJsonObject { }), ApprovalMode.NEVER, false)
    override fun describeAction(arguments: JsonObject): String = "结束专注"
    override fun execute(arguments: JsonObject): JsonObject {
        Focus.stop(app)
        return buildJsonObject { put("stopped", true) }
    }
}

class FocusStatusTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = cDesc("focus.status", "专注状态", "查看现在是否在专注、还剩多久、今天完成了几个番茄钟。", cSchema(buildJsonObject { }), ApprovalMode.NEVER, true)
    override fun describeAction(arguments: JsonObject): String = "查看专注状态"
    override fun execute(arguments: JsonObject): JsonObject = buildJsonObject { put("status", Focus.status(app)) }
}

private fun props(vararg p: Pair<String, JsonObject>): JsonObject = buildJsonObject { for ((k, v) in p) put(k, v) }

// ---------------------------------------------------------------------------------------------
// 一句话记账
// ---------------------------------------------------------------------------------------------

object Ledger {
    class Entry(val index: Int, val date: LocalDate, val income: Boolean, val cents: Long, val category: String, val note: String)

    private const val MAX = 5000
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    private fun clean(s: String, max: Int): String = s.replace("|", " ").replace("\n", " ").trim().take(max)

    fun all(c: Context): List<Entry> =
        (prefs(c).getString("ledger", "") ?: "").lines().mapIndexedNotNull { i, line ->
            val p = line.split("|")
            if (p.size < 5) return@mapIndexedNotNull null
            val d = try { LocalDate.parse(p[0]) } catch (e: Exception) { return@mapIndexedNotNull null }
            val cents = p[2].toLongOrNull() ?: return@mapIndexedNotNull null
            Entry(i, d, p[1] == "i", cents, p[3], p[4])
        }

    private fun rawLines(c: Context): List<String> = (prefs(c).getString("ledger", "") ?: "").lines().filter { it.isNotBlank() }

    /** 返回错误说明，成功返回 null。 */
    fun add(c: Context, amountText: String, income: Boolean, category: String, note: String, dateText: String?): String? {
        val amt = amountText.replace(",", "").trim().toBigDecimalOrNull() ?: return "金额不对"
        if (amt.signum() <= 0 || amt.compareTo(java.math.BigDecimal("1000000000")) > 0) return "金额要大于 0"
        val cents = amt.setScale(2, java.math.RoundingMode.HALF_UP).movePointRight(2).toLong()
        val d = if (dateText.isNullOrBlank()) LocalDate.now() else try { LocalDate.parse(dateText.trim()) } catch (e: Exception) { return "日期格式是 2026-11-12" }
        val cat = clean(category, 8).ifEmpty { "其他" }
        val line = d.toString() + "|" + (if (income) "i" else "e") + "|" + cents + "|" + cat + "|" + clean(note, 30)
        val lines = (rawLines(c) + line).takeLast(MAX)
        prefs(c).edit().putString("ledger", lines.joinToString("\n")).apply()
        return null
    }

    fun removeAt(c: Context, index: Int) {
        val lines = (prefs(c).getString("ledger", "") ?: "").lines().toMutableList()
        if (index in lines.indices) {
            lines.removeAt(index)
            prefs(c).edit().putString("ledger", lines.filter { it.isNotBlank() }.joinToString("\n")).apply()
        }
    }

    fun undoLast(c: Context): String? {
        val list = all(c)
        val last = list.lastOrNull() ?: return null
        removeAt(c, last.index)
        return describe(last)
    }

    fun money(cents: Long): String = (cents / 100).toString() + "." + (cents % 100).toString().padStart(2, '0')

    fun describe(e: Entry): String =
        e.date.monthValue.toString() + "-" + e.date.dayOfMonth + " " + (if (e.income) "收入 " else "") + e.category +
            (if (e.note.isNotEmpty()) "（" + e.note + "）" else "") + " " + money(e.cents)

    private fun inPeriod(e: Entry, period: String, today: LocalDate): Boolean = when {
        period == "today" -> e.date == today
        period == "week" -> !e.date.isBefore(today.minusDays(6)) && !e.date.isAfter(today)
        period == "all" -> true
        period.length == 7 -> YearMonth.from(e.date).toString() == period
        else -> YearMonth.from(e.date) == YearMonth.from(today)
    }

    class Summary(val label: String, val expense: Long, val income: Long, val count: Int, val byCategory: List<Pair<String, Long>>, val recent: List<Entry>)

    fun summary(c: Context, periodRaw: String): Summary {
        val period = periodRaw.trim().lowercase()
        val today = LocalDate.now()
        val list = all(c).filter { inPeriod(it, period, today) }
        val label = when {
            period == "today" -> "今天"
            period == "week" -> "最近 7 天"
            period == "all" -> "全部"
            period.length == 7 -> period
            else -> "本月"
        }
        val byCat = list.filter { !it.income }.groupBy { it.category }.map { it.key to it.value.sumOf { e -> e.cents } }.sortedByDescending { it.second }
        return Summary(
            label, list.filter { !it.income }.sumOf { it.cents }, list.filter { it.income }.sumOf { it.cents },
            list.size, byCat.take(8), list.takeLast(5).reversed()
        )
    }
}

class LedgerAddTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = cDesc(
        "ledger.add", "记一笔账",
        "记一笔收支。用户说“午饭 28”“打车花了 15”“发工资 5000”时用它。amount 是金额（数字，大于 0），kind 是 expense（支出，默认）或 income（收入）；" +
            "category 从 餐饮、交通、购物、娱乐、住房、医疗、学习、工资、其他 里选一个；note 是简短备注；date 默认今天，格式 2026-11-12。数据只存在手机里。",
        cSchema(props("amount" to cNum(), "kind" to cStr(10), "category" to cStr(8), "note" to cStr(30), "date" to cStr(10)), listOf("amount")),
        ApprovalMode.NEVER, false
    )

    override fun describeAction(arguments: JsonObject): String =
        "记账：" + (cArg(arguments, "category") ?: "") + " " + (cArg(arguments, "amount") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val amount = cArg(arguments, "amount") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 amount")
        val income = cArg(arguments, "kind")?.trim()?.lowercase() == "income"
        val err = Ledger.add(app, amount, income, cArg(arguments, "category") ?: "", cArg(arguments, "note") ?: "", cArg(arguments, "date"))
        if (err != null) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, err)
        val s = Ledger.summary(app, "month")
        return buildJsonObject {
            put("saved", true)
            put("month_expense", Ledger.money(s.expense))
            put("month_income", Ledger.money(s.income))
        }
    }
}

class LedgerQueryTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = cDesc(
        "ledger.query", "查账",
        "查账汇总：period 可以是 today（今天）、week（最近 7 天）、month（本月，默认）、all（全部），或 2026-10 这样的某个月。返回支出、收入、按类别的支出和最近几笔。",
        cSchema(props("period" to cStr(8))), ApprovalMode.NEVER, true
    )

    override fun describeAction(arguments: JsonObject): String = "查账：" + (cArg(arguments, "period") ?: "month")

    override fun execute(arguments: JsonObject): JsonObject {
        val s = Ledger.summary(app, cArg(arguments, "period") ?: "month")
        return buildJsonObject {
            put("period", s.label)
            put("expense", Ledger.money(s.expense))
            put("income", Ledger.money(s.income))
            put("count", s.count)
            put("by_category", buildJsonArray { for ((k, v) in s.byCategory) add(k + " " + Ledger.money(v)) })
            put("recent", buildJsonArray { for (e in s.recent) add(Ledger.describe(e)) })
        }
    }
}

class LedgerUndoTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = cDesc("ledger.undo", "撤销上一笔账", "删掉最后记的一笔账（用户说“记错了”“撤销”时用）。", cSchema(buildJsonObject { }), ApprovalMode.ALWAYS, false)
    override fun describeAction(arguments: JsonObject): String = "撤销最后一笔账"
    override fun execute(arguments: JsonObject): JsonObject {
        val gone = Ledger.undoLast(app) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "还没有记过账")
        return buildJsonObject { put("removed", gone) }
    }
}

// ---------------------------------------------------------------------------------------------
// 每日早报：用已有的定时任务，到点后台汇总日程和天气，用通知告诉用户。
// ---------------------------------------------------------------------------------------------

object Briefing {
    const val TAG = "【早报】"
    private const val BODY = "用 calendar.query 查今天的日程，用 web.search 查今天的天气（不知道城市就跳过天气），再用不超过 4 句话、暖心的语气汇总：今天有哪些安排、要注意什么。只读信息，不要操作手机。"

    fun task(c: Context): SchedTask? = Sched.load(c).firstOrNull { it.text.startsWith(TAG) }

    fun enable(c: Context, hour: Int, minute: Int): Boolean {
        disable(c)
        return Sched.add(c, hour, minute, true, TAG + BODY) != null
    }

    fun disable(c: Context) {
        for (t in Sched.load(c)) if (t.text.startsWith(TAG)) Sched.remove(c, t.id)
    }
}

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
