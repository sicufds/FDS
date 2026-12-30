package app.fds

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Calendar

/**
 * “过一会儿再回来接着做”：要等很久的事（下载、生成、构建、等人回复），AI 不用干等，
 * 定一个时间，到点 FDS 先发通知，再让 AI 回来接着把事做完（可以操作手机）。
 * 有上限：同时最多 3 个、每天最多 10 次、最长 12 小时后；夜里 11 点到早上 7 点不回来，挪到早上 7:30。
 */
object Later {
    const val ACTION = "app.fds.LATER"
    const val TAG = "【回来接着做】"
    const val MAX_PENDING = 3
    const val MAX_PER_DAY = 10
    private const val KEY_LIST = "later_list"
    private const val KEY_DAY = "later_day"
    private const val KEY_COUNT = "later_count"

    data class Item(val id: Int, val at: Long, val note: String, val goal: String, val tries: Int = 0,
        /** 定下它的那个任务来自手机外面。旧数据没写的按来自外面算。 */ val far: Boolean = true,
        /** 约下它的智能体，到点仍由它接着做。旧数据没有，用当时的。 */ val role: String = "")

    // ---------- 纯逻辑，方便测试 ----------

    /** 能不能再定一个；不能时返回原因。 */
    fun refuse(pending: Int, usedToday: Int, minutes: Int): String? = when {
        minutes !in 1..720 -> "minutes 要在 1 到 720 之间（最长 12 小时后）"
        pending >= MAX_PENDING -> "已约了 $MAX_PENDING 个“回来接着做”，先等它们做完"
        usedToday >= MAX_PER_DAY -> "今天已约了 $MAX_PER_DAY 次，明天再约"
        else -> null
    }

    /** 夜里 11 点到早上 7 点不回来打扰人：挪到早上 7:30。 */
    fun awake(at: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val h = c.get(Calendar.HOUR_OF_DAY)
        if (h in 7..22) return at
        if (h >= 23) c.add(Calendar.DAY_OF_YEAR, 1)
        c.set(Calendar.HOUR_OF_DAY, 7); c.set(Calendar.MINUTE, 30); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    fun goal(item: Item, now: Long): String =
        TAG + "你之前约好现在（" + TimeSense.now(now) + "）回来接着做：" + item.note +
            (if (item.goal.isNotBlank()) "\n原来的任务：" + Checkpoint.whole(item.goal) else "") +
            "\n先看看现在的情况（比如 screen.read、读文件），再接着把事做完；做完简单告诉用户结果。"

    fun encode(items: List<Item>): String = buildJsonArray {
        for (i in items) add(buildJsonObject { put("id", i.id); put("at", i.at); put("note", i.note); put("goal", i.goal); put("tries", i.tries); put("far", i.far); put("role", i.role) })
    }.toString()

    fun parse(s: String?): List<Item> = try {
        (Json.parseToJsonElement(s ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
            Item((o["id"] as? JsonPrimitive)?.intOrNull ?: 0, (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L, str("note"), str("goal"),
                (o["tries"] as? JsonPrimitive)?.intOrNull ?: 0, str("far") != "false", str("role"))
        }
    } catch (e: Exception) { emptyList() }

    // ---------- 存取、闹钟 ----------

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    fun list(c: Context): List<Item> = parse(prefs(c).getString(KEY_LIST, "[]"))
    private fun saveList(c: Context, items: List<Item>) { prefs(c).edit().putString(KEY_LIST, encode(items)).apply() }

    private fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
    private fun usedToday(c: Context): Int = if (prefs(c).getString(KEY_DAY, "") == today()) prefs(c).getInt(KEY_COUNT, 0) else 0

    private fun pending(c: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        c, 7400 + id % 50,
        Intent(c, app.fds.LaterReceiver::class.java).setAction(ACTION).putExtra("id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** 系统收下了闹钟返回 true。 */
    private fun arm(c: Context, item: Item): Boolean = try {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.at, pending(c, item.id)); true
    } catch (e: Exception) { false }

    /** 改期后重新定闹钟。系统没收下就告诉用户：到点不会自己回来，打开 FDS 时会再定一次。 */
    private fun alarm(c: Context, item: Item) { if (arm(c, item)) return
        try { (c.applicationContext as? FdsApp)?.log?.add("【延时继续】系统未能登记闹钟，打开 FDS 后将重试：" + item.note) } catch (_: Exception) { }
        notify(c, item, "延时任务未能重新安排，打开 FDS 后将重试") }

    /** 开机、更新、FDS 重新打开后重新定好闹钟：被强行停止时，系统会把闹钟一起删掉。已经过点的一分钟后补上。 */
    fun rearm(c: Context) {
        val soon = System.currentTimeMillis() + 60_000L
        // 补上的也不在夜里回来
        for (i in list(c)) { val n = if (i.at >= soon) i else i.copy(at = awake(soon)); if (n != i) put(c, i.id, n); alarm(c, n) }
    }

    @Synchronized
    fun schedule(c: Context, minutes: Int, note: String, goal: String, far: Boolean, role: String = ""): Item {
        val items = list(c)
        refuse(items.size, usedToday(c), minutes)?.let { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, it) }
        val id = ((items.maxOfOrNull { it.id } ?: 0) + 1) % 10_000
        val item = Item(id, awake(System.currentTimeMillis() + minutes * 60_000L), note.take(300), Checkpoint.whole(goal), far = far, role = role)
        // 闹钟没登记上就不算约好：以前照样回「已安排」，到点却没人叫
        if (!arm(c, item)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "系统未能登记闹钟，本次未约定。请稍后重试，或告诉用户到时再来叫你")
        saveList(c, items + item)
        prefs(c).edit().putString(KEY_DAY, today()).putInt(KEY_COUNT, usedToday(c) + 1).apply()
        return item
    }

    fun cancel(c: Context, id: Int) {
        put(c, id, null)
        try { (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c, id)) } catch (e: Exception) { }
    }

    @Synchronized
    private fun put(c: Context, id: Int, next: Item?) = saveList(c, list(c).mapNotNull { if (it.id == id) next else it })

    /** 到点了：没开始成（AI 忙着、正在更新）就过 3 分钟再来，最多 5 次；真的接上了才从列表里去掉。返回有没有接上。 */
    fun fire(c: Context, id: Int): Boolean {
        val app = c.applicationContext as? FdsApp ?: return false
        val item = list(c).firstOrNull { it.id == id } ?: return false
        // 系统可能推迟闹钟，重试也可能拖到夜里：真要开始前再看一次
        val now = System.currentTimeMillis()
        if (awake(now) != now) { val n = item.copy(at = awake(now)); put(c, id, n); alarm(c, n); return false }
        var why = "AI 持续忙碌"
        // 谁约的还由谁接着做：工作区和权限都是它的。它不在了就停下告诉用户，不换别人
        val prefs = prefs(c); val back = Characters.activeId(prefs)
        if (item.role.isNotEmpty() && item.role !in Characters.ids(prefs)) {
            cancel(c, id); notify(c, item, "未恢复执行：约定该任务的智能体已删除")
            try { app.log.add("【延时继续】约定的智能体已删除，未执行：" + item.note) } catch (e: Exception) { }
            return false
        }
        val free = !app.runner.running && GroupRun.busy == null
        val moved = free && item.role.isNotEmpty() && item.role != back
        val ready = free && (!moved || Characters.switch(app, item.role))
        val started = java.util.concurrent.atomic.AtomicBoolean(); val over = java.util.concurrent.atomic.AtomicBoolean()
        if (ready && app.runner.comeBack(goal(item, now), item.far) { why = it; over.set(true); if (moved && started.get()) restore(app, item.role, back) }) {
            started.set(true); if (moved && over.get()) restore(app, item.role, back)
            put(c, id, null)
            notify(c, item, "AI 已恢复执行任务")
            try { app.log.add("【回来接着做】" + item.note) } catch (e: Exception) { }
            return true
        }
        if (moved && ready) Characters.switch(app, back)
        if (item.tries >= 5) {
            cancel(c, id); notify(c, item, "未能恢复执行：" + why.take(60))
            try { app.log.add("【延时继续】未能恢复执行，已放弃（" + why.take(60) + "）：" + item.note) } catch (e: Exception) { }
        } else {
            val next = item.copy(at = awake(System.currentTimeMillis() + 3 * 60_000L), tries = item.tries + 1)
            put(c, id, next); alarm(c, next)
        }
        return false
    }

    /** 做完换回用户原来开着的智能体。任务收尾要一点时间，没换成就再试；期间用户自己换过就不动。 */
    private fun restore(app: FdsApp, from: String, back: String, turn: Int = 0) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (Characters.activeId(prefs(app)) == from && !Characters.switch(app, back) && turn < 20) restore(app, from, back, turn + 1)
        }, 500)
    }

    private fun notify(c: Context, item: Item, title: String) {
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("fds_later", "AI 延时任务", NotificationManager.IMPORTANCE_DEFAULT))
            val tap = PendingIntent.getActivity(c, 7460, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(7460 + item.id % 50, Notification.Builder(c, "fds_later")
                .setContentTitle(title)
                .setContentText(item.note)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentIntent(tap).setAutoCancel(true).build())
        } catch (e: Exception) { }
    }
}

/** task.later：AI 约一个时间回来接着做。 */
class LaterTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "task.later", version = 1, name = "延时继续执行",
        description = "要等很久的事（下载、生成、构建、等他人回复）不用干等：约 minutes 分钟后（1~720）回来接着做，note 写清回来要做什么、看什么。" +
            "到点 FDS 会发通知并让你接着做（可以操作手机）。只适用于 FDS 手机中的 AI；通过连接接入的外部 AI 请用自己平台的定时功能。约好后就结束这次任务，告诉用户几点回来。同时最多 3 个，每天最多 10 次；夜里会挪到早上 7:30。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("minutes", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 720) })
                put("note", buildJsonObject { put("type", "string"); put("maxLength", 300) })
            })
            put("required", buildJsonArray { add("minutes"); add("note") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 5_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "已安排在 " + ((arguments["minutes"] as? JsonPrimitive)?.contentOrNull ?: "?") + " 分钟后继续：" + ((arguments["note"] as? JsonPrimitive)?.contentOrNull ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val minutes = (arguments["minutes"] as? JsonPrimitive)?.intOrNull ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 minutes")
        val note = (arguments["note"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (note.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "note 要写清回来做什么")
        // 外部 AI（通过连接调用）：FDS 叫不醒它，到点醒来的会是手机里的 AI。别让它以为能自己回来。
        if (RemoteCaller.active) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "task.later 只能叫醒 FDS 手机中的 AI，叫不醒通过连接接入的你。请用你自己平台的定时/稍后提醒功能；没有的话，如实告诉用户到时需要他来叫你。")
        val goal = (appContext as? FdsApp)?.runner?.currentGoal.orEmpty().removePrefix(Later.TAG)
        val item = Later.schedule(appContext, minutes, note, goal, (appContext as? FdsApp)?.runner?.far != false,
            (appContext as? FdsApp)?.runner?.roleId ?: Characters.activeId(appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)))
        return buildJsonObject {
            put("scheduled", true)
            put("back_at", TimeSense.now(item.at))
            put("hint", "约好了。现在结束这次任务，告诉用户你几点回来接着做。")
        }
    }
}
