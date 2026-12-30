package app.fds

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 一步的进度。status：todo / doing / done / failed / skipped；结束时仍没有报告结果的是 unknown。 */
data class WfStep(val text: String, val status: String = "todo", val note: String = "")

/** 一次工作流运行：每步进度 + 最后的汇总。finishedAt = 0 表示还没结束。 */
data class WfRun(
    val name: String,
    val steps: List<WfStep>,
    val startedAt: Long,
    val finishedAt: Long = 0L,
    val summary: String = "",
    val ok: Boolean = true,
    /** 结果存成的文件（相对手机存储根目录），没存就是空。 */
    val file: String = ""
) {
    val finished: Boolean get() = finishedAt > 0L
}

/**
 * 工作流的运行记录（只保留最近一次）。AI 用 workflow 工具的 step / finish 报进度和汇总；
 * 如果 AI 忘了报，任务结束时自动收尾，用它的最后一句回复当汇总。结束时默认发一条通知。
 */
object WorkflowRuns {
    const val MAX_SUMMARY = 1500
    private const val CHANNEL = "fds_workflow"
    val STATUSES = setOf("todo", "doing", "done", "failed", "skipped")
    private val lock = Any()

    /** 点了通知打开 FDS：界面据此弹出汇总。 */
    val pendingOpen = androidx.compose.runtime.mutableStateOf(false)

    /** 当前有一次运行正由某个任务驱动。 */
    @Volatile private var live = false
    /** 是哪个任务在驱动：run:编号 = 前台任务，sched = 定时任务，ext = 外部 AI。别的任务的结果不能写到它头上。 */
    @Volatile private var owner = ""
    /** 用户点了「运行」、任务还没真正开始的模板。被拒绝时，正在跑的那条记录不受影响。 */
    @Volatile private var want: Workflow? = null
    fun prepare(w: Workflow) { want = w }
    /** 任务真的开始了：是刚才点的那个模板，才新建记录。 */
    fun started(c: Context, task: String, by: String) { val w = want; want = null; if (w != null && Workflows.toPrompt(w) in task) begin(c, w, by) }

    /** 新的能不能换掉正在跑的。前台任务一次只有一个，外部 AI 可能中途就不来了，这两种可以换。纯逻辑。 */
    internal fun mayReplace(live: Boolean, now: String, by: String) = !live || now == by || now.startsWith("ext") || now.startsWith("run:") && by.startsWith("run:")
    @Volatile private var ctx: Context? = null

    // ---------- 纯逻辑（单元测试用） ----------

    fun newRun(w: Workflow, now: Long): WfRun = WfRun(w.name, w.steps.map { WfStep(it) }, now)

    fun withStep(run: WfRun, index: Int, status: String, note: String): WfRun {
        if (index !in 1..run.steps.size) return run
        // 认不出的结果不能当成做完了，保留上一次的
        if (status !in STATUSES) return run
        val steps = run.steps.toMutableList()
        steps[index - 1] = steps[index - 1].copy(status = status, note = note.trim().take(200))
        return run.copy(steps = steps)
    }

    fun completed(run: WfRun, summary: String, ok: Boolean, now: Long): WfRun {
        // 没报告过的步骤不能当成做完了：以前一律改成「已完成」，第一步失败也写「完成」
        val steps = run.steps.map {
            if (it.status == "todo" || it.status == "doing") it.copy(status = if (ok) "unknown" else "skipped") else it
        }
        return run.copy(steps = steps, finishedAt = now, summary = summary.trim().take(MAX_SUMMARY), ok = ok && steps.all { it.status == "done" })
    }

    /** 还没有报告结果的步骤编号。 */
    fun open(run: WfRun): List<Int> = run.steps.mapIndexedNotNull { i, s -> if (s.status == "todo" || s.status == "doing") i + 1 else null }

    /** 一句话说清结果：全部完成，或几步完成、几步失败、几步没报告。 */
    fun state(r: WfRun): String {
        if (r.ok) return "已完成"
        fun n(s: String) = r.steps.count { it.status == s }
        val parts = listOf("done" to "完成", "failed" to "失败", "skipped" to "跳过", "unknown" to "未报告结果").mapNotNull { (k, t) -> n(k).takeIf { it > 0 }?.let { "$it 步$t" } }
        return "未全部完成" + if (parts.isEmpty()) "" else "（" + parts.joinToString("，") + "）"
    }
    fun icon(status: String) = when (status) { "done" -> "✅"; "doing" -> "⏳"; "failed" -> "❌"; "skipped" -> "⏭"; "unknown" -> "❔"; else -> "⚪" }

    fun openSteps(c: Context): List<Int> = synchronized(lock) { load(c)?.takeIf { !it.finished }?.let(::open).orEmpty() }

    /** 任务的最后一句回复是不是“停了/出错了”这类。 */
    fun isFailureAnswer(answer: String): Boolean {
        val t = answer.trim()
        // 到这里的可能是原话，也可能是已经换成露米口吻的话（Lines.dress），两种都要认得
        return t.isEmpty() || t == "已停止" || FAILED.any { t.startsWith(it) } || HALTED.containsMatchIn(t) || Lines.isTrouble(t) || Lines.isStopped(t)
    }
    /** FDS 自己给出的「没做成」。改这些话的时候这里也要改。 */
    private val FAILED = listOf("发生错误", "连接 AI 失败", "已有任务", "网页 AI 未响应", "已停止。", "已停止：", "任务已停止", "任务授权不可用", "任务中止", "正在安装更新，",
        "已取消：", "任务未执行", "本次未完成", "执行过程中发生错误", "该方案未完成", "您未批准该", "未取得执行授权", "清单在批准后发生变化", "（AI 未返回内容）")
    private val HALTED = Regex("^(已执行.{1,20}，您选择不继续|已完成 \\d+ 条，随后停止)")

    /** 存成文件的内容：标题、时间、每一步结果、汇总。 */
    fun reportText(r: WfRun, whenText: String): String {
        val sb = StringBuilder()
        sb.append("《").append(r.name).append("》工作流结果\n")
        sb.append("时间：").append(whenText).append('\n')
        sb.append("状态：").append(state(r)).append("\n\n步骤\n")
        r.steps.forEachIndexed { i, s ->
            sb.append(i + 1).append(". ").append(icon(s.status)).append(' ').append(s.text)
            if (s.note.isNotBlank()) sb.append(" — ").append(s.note)
            sb.append('\n')
        }
        sb.append("\n汇总\n").append(r.summary.ifBlank { "（无汇总内容）" }).append('\n')
        return sb.toString()
    }

    /** 文件名里不能有的字符换成下划线。 */
    fun safeFileName(name: String, stamp: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifEmpty { "工作流" }.take(40) + "_" + stamp + ".txt"

    fun toJson(r: WfRun): String = buildJsonObject {
        put("name", r.name)
        put("start", r.startedAt)
        put("end", r.finishedAt)
        put("summary", r.summary)
        put("ok", r.ok)
        put("file", r.file)
        put("steps", JsonArray(r.steps.map {
            buildJsonObject { put("t", it.text); put("s", it.status); put("n", it.note) }
        }))
    }.toString()

    fun parse(text: String): WfRun? {
        val o = Json.parseToJsonElement(text) as? JsonObject ?: return null
        val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: return null
        val steps = ((o["steps"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull {
            val s = it as? JsonObject ?: return@mapNotNull null
            WfStep(
                (s["t"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
                (s["s"] as? JsonPrimitive)?.contentOrNull ?: "todo",
                (s["n"] as? JsonPrimitive)?.contentOrNull ?: ""
            )
        }
        return WfRun(
            name, steps,
            (o["start"] as? JsonPrimitive)?.longOrNull ?: 0L,
            (o["end"] as? JsonPrimitive)?.longOrNull ?: 0L,
            (o["summary"] as? JsonPrimitive)?.contentOrNull ?: "",
            (o["ok"] as? JsonPrimitive)?.booleanOrNull ?: true,
            (o["file"] as? JsonPrimitive)?.contentOrNull ?: ""
        )
    }

    // ---------- 读写与通知 ----------

    private fun file(c: Context) = File(c.applicationContext.filesDir, "workflow_run.json")

    fun load(c: Context): WfRun? = synchronized(lock) {
        try { file(c).takeIf { it.exists() }?.readText()?.let { parse(it) } } catch (e: Exception) { null }
    }

    private fun save(c: Context, r: WfRun) {
        try { SafeWrite.text(file(c), toJson(r)) } catch (e: Exception) { }
    }

    fun clear(c: Context) = synchronized(lock) {
        try { file(c).delete() } catch (e: Exception) { }
        live = false
    }

    /** 没结束、但现在也没有任务在驱动它（比如 FDS 被系统杀过）。 */
    fun isInterrupted(r: WfRun): Boolean = !r.finished && !live

    fun saveEnabled(c: Context): Boolean =
        c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean("wf_save_file", true)

    fun setSaveEnabled(c: Context, on: Boolean) {
        c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean("wf_save_file", on).apply()
    }

    /** 把结果存进“文档/FDS工作流”文件夹（Android 10 以上不需要额外权限）。成功返回相对路径，失败返回空。 */
    private fun saveFile(c: Context, r: WfRun): String {
        return try {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.getDefault()).format(java.util.Date(r.finishedAt))
            val shown = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(r.finishedAt))
            val name = safeFileName(r.name, stamp)
            val bytes = reportText(r, shown).toByteArray(Charsets.UTF_8)
            val rel = "Documents/FDS工作流"
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, rel)
                }
                val uri = c.contentResolver.insert(android.provider.MediaStore.Files.getContentUri("external"), v) ?: return ""
                c.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return ""
            } else {
                val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS), "FDS工作流")
                dir.mkdirs()
                File(dir, name).writeBytes(bytes)
            }
            "$rel/$name"
        } catch (e: Exception) {
            ""
        }
    }

    fun notifyEnabled(c: Context): Boolean =
        c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean("wf_notify", true)

    fun setNotifyEnabled(c: Context, on: Boolean) {
        c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean("wf_notify", on).apply()
    }

    /** 开始一次运行（运行按钮、AI 取模板、定时触发时调用）。 */
    fun begin(c: Context, w: Workflow, by: String): Boolean = synchronized(lock) {
        if (!mayReplace(live, owner, by)) return@synchronized false
        ctx = c.applicationContext
        live = true; owner = by
        save(c, newRun(w, System.currentTimeMillis())); true
    }
    /** 这条记录是不是 by 里某一个任务的。FDS 重新打开后接着做的，认作它的。 */
    private fun mine(by: List<String>): Boolean { if (!live) { live = true; owner = by.firstOrNull().orEmpty(); return true }; return owner in by }

    fun step(c: Context, index: Int, status: String, note: String, by: List<String>): Boolean = synchronized(lock) {
        val r = load(c)
        if (r == null || r.finished || index !in 1..r.steps.size || status !in STATUSES || !mine(by)) {
            false
        } else {
            save(c, withStep(r, index, status, note))
            true
        }
    }

    /** 结束并发通知。已经结束的不会重复处理。 */
    fun finish(c: Context, summary: String, ok: Boolean, by: List<String>): Boolean {
        val finished: WfRun = synchronized(lock) {
            val r = load(c)
            if (r == null || r.finished) {
                if (owner in by) live = false
                null
            } else if (!mine(by)) null else {
                val d = completed(r, summary, ok, System.currentTimeMillis())
                save(c, d)
                live = false
                d
            }
        } ?: return false
        var done = finished
        if (saveEnabled(c)) {
            val path = saveFile(c, finished)
            if (path.isNotEmpty()) {
                done = finished.copy(file = path)
                synchronized(lock) { if (load(c)?.startedAt == done.startedAt) save(c, done) }   // 存文件时又开始了新的一次，就不写回去
            }
        }
        if (notifyEnabled(c)) notify(c, done)
        return true
    }

    /** 任务结束时调用：AI 没自己收尾的话，用它最后一句回复当汇总。 */
    fun onTaskDone(answer: String, by: String): Boolean {
        val c = ctx ?: return false
        if (!live || owner != by) return false
        return finish(c, answer, !isFailureAnswer(answer), listOf(by))
    }

    private fun notify(c: Context, r: WfRun) {
        try {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "工作流结果", NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(c, MainActivity::class.java).putExtra("wf_open", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val tap = PendingIntent.getActivity(c, 7, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val head = "工作流《${r.name}》" + state(r)
            val body = r.summary.ifBlank { "无汇总内容，请打开 FDS 查看详情。" } + (if (r.file.isNotEmpty()) "\n\n已保存至：" + r.file else "")
            val n = Notification.Builder(c, CHANNEL)
                .setContentTitle(head)
                .setContentText(body.take(80))
                .setStyle(Notification.BigTextStyle().bigText(body.take(800)))
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            nm.notify(4100, n)
        } catch (e: Exception) {
            // 没有通知权限时，汇总仍然显示在「定时任务」页里
        }
    }
}
