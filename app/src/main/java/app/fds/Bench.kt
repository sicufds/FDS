package app.fds

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AI 干活体检：让 AI 在真手机上做几件固定的小事，FDS 自己检查有没有真的做成（不听 AI 自己说），
 * 记下每件走了几步、用了多少 token、花了几秒。换了模型、改了 FDS 以后再跑一遍，就知道是不是真的变好了。
 */
object Bench {
    const val TAG = "【FDS 体检】"
    private const val KEY_RUNS = "bench_runs"

    fun isBench(task: String) = task.startsWith(TAG)

    class Case(val id: String, val title: String, val goal: String)
    class Result(val id: String, val title: String, val ok: Boolean, val why: String, val steps: Int, val tokens: Long, val secs: Int)
    class Run(val t: Long, val model: String, val results: List<Result>) {
        val passed get() = results.count { it.ok }
    }

    val CASES = listOf(
        Case("time", "时间观念", "现在几点？再过 45 分钟是几点？只回答再过 45 分钟的那个时间（HH:mm），不用操作手机。"),
        Case("calc", "用计算器", "打开手机上的计算器应用，用它亲手算 128 × 37，然后告诉我计算器上显示的结果。"),
        Case("web", "上网查", "用联网工具读一下 https://example.com 这个网页，告诉我它最大的标题写的是什么。"),
        Case("file", "存文件", "在 FDS 的“我的文件”里新建一个文件，名字叫 fds-check.txt，内容只写今天的日期（格式 yyyy-MM-dd）。"),
        Case("battery", "查完再算", "看一下手机现在的电量是百分之多少；如果每小时掉 7%，现在的电量还能用几小时（保留一位小数）？回答里写出电量和小时数。"),
        Case("clock", "时刻换算", "不用操作手机：如果现在是 17:47，再过 2 小时 38 分钟是几点？只回答那个时间（HH:mm）。"),
        Case("date", "日期推算", "不用操作手机：今天是几月几号、星期几？再过 10 天是几月几号、星期几？回答里写出再过 10 天的那一天，格式像“12月8日 星期二”。"),
        Case("calc2", "连着算", "打开手机上的计算器，先清零，再亲手算 (46 + 89) × 3，然后告诉我计算器上显示的结果。"),
        Case("edit", "改文件", "在 FDS 的“我的文件”里新建 fds-list.txt，分三行写：苹果、香蕉、橙子。保存后读出来确认一遍，再把里面的“香蕉”换成“葡萄”重新保存（另外两行不要动）。"),
        Case("wifi", "看设置", "打开手机的系统设置，进到 WLAN 页面亲眼看一下，告诉我 WLAN 现在是开着还是关着。只回答“WLAN 开着”或“WLAN 关着”。")
    )

    // ---------- 检查（纯逻辑，方便测试）：返回 null 表示通过，否则是没通过的原因 ----------

    private fun minuteOfDay(t: Long, zone: TimeZone): Int {
        val c = Calendar.getInstance(zone).apply { timeInMillis = t }
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    /** 回答里要有“开始到结束这段时间 + 45 分钟”里的某个时刻（前后各宽限 1 分钟）。 */
    fun checkTime(answer: String, start: Long, end: Long, zone: TimeZone = TimeZone.getDefault()): String? {
        val said = Regex("(\\d{1,2})[:：](\\d{2})").findAll(answer).map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }.toSet()
        if (said.isEmpty()) return "回答里没有时间"
        val ok = HashSet<Int>()
        var t = start + 44 * 60_000L
        while (t <= end + 46 * 60_000L) { ok.add(minuteOfDay(t, zone)); t += 60_000L }
        return if (said.any { it in ok }) null else "时间不对（它说的是 " + answer.trim().take(30) + "）"
    }

    fun checkCalc(answer: String, actions: List<String>, want: String = "4736"): String? {
        val opened = actions.any { it.startsWith("device.open_app") }
        val touched = actions.any { it.startsWith("screen.tap") || it.startsWith("code.phone") }
        if (!opened || !touched) return "未实际操作计算器（可能为心算或使用了计算工具）"
        val clean = answer.replace(",", "").replace("，", "").replace(" ", "")
        return if (clean.contains(want)) null else "结果不对或没说结果"
    }

    private fun timesIn(answer: String): Set<Int> =
        Regex("(\\d{1,2})[:：](\\d{2})").findAll(answer).map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }.toSet()

    /** 固定的时刻题：要说出 want（一天里的第几分钟），而且不能同时说出差一小时的错答案。 */
    fun checkClock(answer: String, want: Int): String? {
        val said = timesIn(answer).filter { it != 17 * 60 + 47 }.toSet()
        if (said.isEmpty()) return "回答里没有时间"
        val off = setOf((want + 1440 - 60) % 1440, (want + 60) % 1440)
        val shown = String.format(Locale.US, "%02d:%02d", want / 60, want % 60)
        return if (want in said && said.none { it in off }) null else "时刻算错了（应是 " + shown + "，它说的是 " + answer.trim().take(30) + "）"
    }

    /** 回答里要有“今天 + 10 天”的 M月d日 和星期几（开始和结束跨了零点时两天都算对）。 */
    fun checkDate(answer: String, start: Long, end: Long, zone: TimeZone = TimeZone.getDefault()): String? {
        val clean = answer.replace(" ", "").replace("　", "")
        val week = "日一二三四五六"
        var expect = ""
        for (t in listOf(start, end)) {
            val cal = Calendar.getInstance(zone).apply { timeInMillis = t; add(Calendar.DAY_OF_MONTH, 10) }
            val day = (cal.get(Calendar.MONTH) + 1).toString() + "月" + cal.get(Calendar.DAY_OF_MONTH) + "日"
            val w = week[cal.get(Calendar.DAY_OF_WEEK) - 1]
            val names = mutableListOf("星期$w", "周$w")
            if (w == '日') names.add("星期天")
            if (expect.isEmpty()) expect = day + " 星期" + w
            if (clean.contains(day) && names.any { clean.contains(it) }) return null
        }
        return "日期或星期不对（应是 " + expect + "）"
    }

    fun checkList(content: String?): String? = when {
        content == null -> "没找到 fds-list.txt"
        content.contains("香蕉") -> "“香蕉”还没换成“葡萄”"
        content.contains("苹果") && content.contains("葡萄") && content.contains("橙子") -> null
        else -> "三样东西不全（要有苹果、葡萄、橙子）"
    }

    /** on：系统里 WLAN 实际开没开（1 开 0 关，-1 读不到就不判）。 */
    fun checkWifi(answer: String, actions: List<String>, on: Int): String? {
        if (on < 0) return null
        val opened = actions.any { it.startsWith("device.open_settings") || it.startsWith("device.open_app") }
        val looked = actions.any { it.startsWith("screen.read") || it.startsWith("screen.elements") }
        if (!opened || !looked) return "没有真的打开设置去看"
        val saidOn = answer.contains("开着")
        val saidOff = answer.contains("关着")
        if (saidOn == saidOff) return "没说清开着还是关着"
        return if (saidOn == (on != 0)) null else "说反了（实际是" + (if (on != 0) "开着" else "关着") + "）"
    }

    fun checkWeb(answer: String): String? =
        if (answer.contains("example domain", ignoreCase = true)) null else "没读到网页标题（Example Domain）"

    fun checkFile(content: String?, today: String): String? = when {
        content == null -> "没找到 fds-check.txt"
        content.contains(today) -> null
        else -> "文件里不是今天的日期"
    }

    fun checkBattery(answer: String, battery: Int): String? {
        if (battery < 0) return null
        val nums = Regex("\\d+(\\.\\d+)?").findAll(answer).mapNotNull { it.value.toDoubleOrNull() }.toList()
        val range = (battery - 1)..(battery + 1)
        if (nums.none { it == Math.floor(it) && it.toInt() in range }) return "电量没说对（实际 $battery%）"
        val hoursOk = range.any { b -> nums.any { kotlin.math.abs(it - b / 7.0) <= 0.11 } }
        return if (hoursOk) null else "小时数算得不对（应约 " + String.format(Locale.US, "%.1f", battery / 7.0) + "）"
    }

    // ---------- 跑体检 ----------

    @Volatile var running = false
        private set
    @Volatile var status = ""
        private set
    /** 1.9.109：用户按了停止（悬浮球、任务卡片或「停止测试」），整场测试都停，不再开下一题。 */
    @Volatile var stopAsked = false
        private set

    fun stop(c: Context) {
        stopAsked = true
        status = "正在停止测试…"
        try { (c.applicationContext as? FdsApp)?.runner?.cancel() } catch (e: Throwable) { }
    }

    private fun battery(c: Context): Int = try {
        c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    } catch (e: Exception) { -1 }

    /** 这一轮测试的编号。文件名都带着它，只碰、只删这一轮自己做的，不会动到用户的同名文件。 */
    @Volatile private var round = ""
    internal fun roundName(name: String, round: String) = name.substringBeforeLast('.') + "-" + round + "." + name.substringAfterLast('.')
    internal fun goalFor(cs: Case, round: String): String = WorkExam.local(
        listOf("fds-check.txt", "fds-list.txt").fold(cs.goal) { g, n -> g.replace(n, roundName(n, round)) }, round)

    private fun checkPath(c: Context, name: String = "fds-check.txt"): File = File(File(c.applicationContext.filesDir, "userfiles"), roundName(name, round))

    private fun wifiOn(c: Context): Int = try {
        android.provider.Settings.Global.getInt(c.contentResolver, "wifi_on", -1).let { if (it < 0) -1 else if (it == 0) 0 else 1 }
    } catch (e: Exception) { -1 }

    private fun freshText(f: File, since: Long): String? = try {
        f.takeIf { it.isFile && it.lastModified() >= since - 2000 }?.readText()
    } catch (e: Exception) { null }

    /** 开始体检；不能开始时返回原因。 */
    /** work=true：1.9.2 的「大活考试」（文件/模组/写代码），成绩里的模型名前面带“大活·”。 */
    fun start(c: Context, work: Boolean = false): String? {
        val app = c.applicationContext as? FdsApp ?: return "FDS 还没准备好"
        if (running) return "测试正在进行"
        if (app.runner.running) return "AI 正在执行别的任务，等它完成再测试"
        running = true
        stopAsked = false
        status = "准备开始…"
        val cases = if (work) WorkExam.CASES else CASES
        round = SimpleDateFormat("MMddHHmmss", Locale.US).format(Date())
        WorkExam.round = round
        Thread {
            val results = ArrayList<Result>()
            val model = (if (work) "构建·" else "") + try { currentAiLabel(c, app.core) } catch (e: Throwable) { "" }
            try {
                for ((i, cs) in cases.withIndex()) {
                    if (stopAsked) throw IllegalStateException("测试已停止，剩余项目未执行")
                    status = "第 " + (i + 1) + "/" + cases.size + " 项：" + cs.title + "…"
                    val r = runOne(app, c, cs)
                    results.add(r)
                    if (stopAsked) throw IllegalStateException("测试已停止，剩余项目未执行")
                    // 1.9.91：云端 AI 连不上（比如余额不足）就停下，不要拖着每题等 7 分钟
                    if (r.why.startsWith("云端 AI 连接失败")) {
                        status = "测试停下：" + r.why
                        throw IllegalStateException(r.why)
                    }
                }
                val run = Run(System.currentTimeMillis(), model, results)
                save(c, run)
                status = "测试完成：" + run.passed + "/" + results.size + " 项通过"
                try { app.log.add("【AI 体检】" + model + "：" + run.passed + "/" + results.size + " 项通过") } catch (e: Exception) { }
            } catch (e: Throwable) {
                status = "测试中断：" + (e.message ?: e.javaClass.simpleName)
            } finally {
                if (work) try { WorkExam.clean(c) } catch (e: Exception) { }
                running = false
            }
        }.start()
        return null
    }

    private fun runOne(app: FdsApp, c: Context, cs: Case): Result {
        // 上一项可能还在收尾，等它停下
        var w = 0
        while (app.runner.running && w < 60) { Thread.sleep(500); w++ }
        val work = cs.id.startsWith("w_")
        if (work) try { WorkExam.setup(c, cs.id) } catch (e: Exception) { }
        val t0 = System.currentTimeMillis()
        var answer = ""
        val latch = CountDownLatch(1)
        val started = app.runner.start(TAG + goalFor(cs, round), { }, { a -> answer = a; latch.countDown() })
        if (!started) return Result(cs.id, cs.title, false, "AI 正在执行其他任务，无法开始", 0, 0, 0)
        var timedOut = false
        if (!latch.await(if (work) 420L else 240L, TimeUnit.SECONDS)) {
            timedOut = true
            try { app.runner.cancel() } catch (e: Exception) { }
            latch.await(30, TimeUnit.SECONDS)
        }
        val t1 = System.currentTimeMillis()
        // 不是测试自己超时停的，而是任务被停止了：那就是用户按的停止
        if (!timedOut && answer.startsWith("已停止")) stopAsked = true
        val actions = app.runner.lastActions
        val why = if (answer.startsWith("连接 AI 失败")) "云端 AI 连接失败：" + answer.removePrefix("连接 AI 失败：").substringBefore("：{").take(60)
            else if (timedOut) (if (work) "7 分钟" else "4 分钟") + "未在限定时间内完成" else if (work) (try { WorkExam.check(c, cs.id) } catch (e: Throwable) { "检查出错：" + (e.message ?: "").take(60) }) else when (cs.id) {
            "time" -> checkTime(answer, t0, t1)
            "calc" -> checkCalc(answer, actions)
            "web" -> checkWeb(answer)
            "file" -> checkFile(freshText(checkPath(c), t0), SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t0)))
            "battery" -> checkBattery(answer, battery(c))
            "clock" -> checkClock(answer, 20 * 60 + 25)
            "date" -> checkDate(answer, t0, t1)
            "calc2" -> checkCalc(answer, actions, "405")
            "edit" -> checkList(freshText(checkPath(c, "fds-list.txt"), t0))
            "wifi" -> checkWifi(answer, actions, wifiOn(c))
            else -> null
        }
        if (cs.id == "file") try { checkPath(c).delete() } catch (e: Exception) { }
        if (cs.id == "edit") try { checkPath(c, "fds-list.txt").delete() } catch (e: Exception) { }
        return Result(cs.id, cs.title, why == null, why ?: "", actions.size, Usage.taskTokens(), ((t1 - t0) / 1000).toInt())
    }

    // ---------- 保存成绩 ----------

    fun encode(runs: List<Run>): String = buildJsonArray {
        for (r in runs) add(buildJsonObject {
            put("t", r.t); put("model", r.model)
            put("results", buildJsonArray {
                for (x in r.results) add(buildJsonObject {
                    put("id", x.id); put("title", x.title); put("ok", x.ok); put("why", x.why)
                    put("steps", x.steps); put("tokens", x.tokens); put("secs", x.secs)
                })
            })
        })
    }.toString()

    fun parse(s: String?): List<Run> = try {
        (Json.parseToJsonElement(s ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
            val rs = (o["results"] as? JsonArray)?.mapNotNull { re ->
                val x = re as? JsonObject ?: return@mapNotNull null
                Result(str(x, "id"), str(x, "title"), (x["ok"] as? JsonPrimitive)?.booleanOrNull == true, str(x, "why"),
                    (x["steps"] as? JsonPrimitive)?.intOrNull ?: 0, (x["tokens"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    (x["secs"] as? JsonPrimitive)?.intOrNull ?: 0)
            } ?: emptyList()
            Run((o["t"] as? JsonPrimitive)?.longOrNull ?: 0L, str(o, "model"), rs)
        }
    } catch (e: Exception) { emptyList() }

    fun runs(c: Context): List<Run> = parse(c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString(KEY_RUNS, "[]"))

    private fun save(c: Context, run: Run) {
        val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        p.edit().putString(KEY_RUNS, encode((runs(c) + run).takeLast(10))).apply()
    }

    /** 设置里那一行的小字：上次的成绩。 */
    fun lastLine(c: Context): String = runs(c).lastOrNull()?.let { r ->
        "上次 " + r.passed + "/" + r.results.size + " 项通过 · " + r.model
    } ?: "通过固定任务评估 AI 的实际执行能力"
}

/** 设置 → AI 干活体检 的弹窗内容。 */
@Composable
fun BenchPanel() {
    val c = LocalContext.current
    var running by remember { mutableStateOf(Bench.running) }
    var status by remember { mutableStateOf(Bench.status) }
    var runs by remember { mutableStateOf(Bench.runs(c)) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            val was = running
            running = Bench.running
            status = Bench.status
            if (was && !running) runs = Bench.runs(c)
            delay(700)
        }
    }
    PanelTitle("AI 能力测试")
    Text("AI 将在本机执行 10 项固定任务：时间与日期推算、计算器运算、网页读取、文件写入与修改、电量查询、WLAN 状态查看。结果由 FDS 独立核验。",
        style = MaterialTheme.typography.bodySmall)
    Text("预计耗时 6~10 分钟，会消耗一定 AI 额度。点击屏幕时可能弹出授权请求，请选择「允许」；测试期间请勿操作手机。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(enabled = !running, onClick = { msg = Bench.start(c) ?: ""; running = Bench.running }) {
        Text(if (running) "测试中…" else "开始基础测试（10 项）")
    }
    Text("构建测试：" + WorkExam.CASES.size + " 项实际任务：" + WorkExam.CASES.joinToString("、") { it.title } + "。任务在 FDS 工作区内执行，最后一项会在 Download 中新建一个临时文件夹并写入一个小文件，核验后删除。预计耗时 10~20 分钟。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(enabled = !running, onClick = { msg = Bench.start(c, work = true) ?: ""; running = Bench.running }) {
        Text(if (running) "测试中…" else "开始构建测试（" + WorkExam.CASES.size + " 题）")
    }
    if (running) app.fds.OutlinedButton(onClick = { Bench.stop(c) }) { Text("停止测试") }
    if (status.isNotEmpty() && (running || msg.isEmpty())) Text(status, color = MaterialTheme.colorScheme.primary)
    if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
    val last = runs.lastOrNull()
    if (last != null) {
        Text("上次结果（" + TimeSense.ago(last.t) + " · " + last.model + "）", style = MaterialTheme.typography.titleSmall)
        Column(Modifier.fillMaxWidth()) {
            for (r in last.results) {
                Row(Modifier.padding(vertical = 2.dp)) {
                    Text((if (r.ok) "✓ " else "✗ ") + r.title, modifier = Modifier.weight(1f),
                        color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Text(r.steps.toString() + " 步 · " + r.tokens / 1000 + "k token · " + r.secs + " 秒", style = MaterialTheme.typography.bodySmall)
                }
                if (!r.ok && r.why.isNotEmpty()) Text("　" + r.why, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (runs.size > 1) {
            Text("历史结果", style = MaterialTheme.typography.titleSmall)
            for (r in runs.dropLast(1).reversed()) {
                Text(SimpleDateFormat("M-d HH:mm", Locale.CHINA).format(Date(r.t)) + " · " + r.model + " · " + r.passed + "/" + r.results.size +
                    " · 共 " + r.results.sumOf { it.tokens } / 1000 + "k token",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
