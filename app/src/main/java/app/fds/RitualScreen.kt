package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 每日抽签：一天只抽一次，结果只存在本机。签文是内置的，不联网、不耗 token。 */
object Fortune {
    private val LEVELS = listOf("大吉", "中吉", "小吉", "吉", "末吉", "平")
    private val LINES = listOf(
        "今天适合把拖了很久的小事做掉一件。",
        "慢一点也没关系，方向对就好。",
        "会有一句让你开心的话在路上等你。",
        "多喝点水，多伸个懒腰。",
        "别人的夸奖，今天可以大方收下。",
        "整理一下桌面，心情会跟着变清爽。",
        "今天适合早点休息，明天的你会感谢现在的你。",
        "遇到卡住的事，换个角度试试。",
        "去晒五分钟太阳，会有小惊喜。",
        "不用事事完美，做完就是赢。",
        "今天的好运藏在一件很小的事里。",
        "给想念的人发一句问候吧。"
    )
    private val COLORS = listOf("薰衣草紫", "月光银", "天空蓝", "奶油黄", "樱花粉", "薄荷绿", "暖橙色")

    class Result(val level: String, val line: String, val color: String, val number: Int)

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    /** 今天已经抽过就返回当天结果，没抽过返回 null。 */
    fun today(c: Context): Result? {
        val p = prefs(c)
        if (p.getString("fortune_day", "") != LocalDate.now().toString()) return null
        return Result(
            p.getString("fortune_level", "") ?: "", p.getString("fortune_line", "") ?: "",
            p.getString("fortune_color", "") ?: "", p.getInt("fortune_num", 0)
        )
    }

    fun draw(c: Context): Result {
        today(c)?.let { return it }
        val r = Result(LEVELS.random(), LINES.random(), COLORS.random(), (1..99).random())
        prefs(c).edit().putString("fortune_day", LocalDate.now().toString())
            .putString("fortune_level", r.level).putString("fortune_line", r.line)
            .putString("fortune_color", r.color).putInt("fortune_num", r.number).apply()
        return r
    }
}

/** 纪念日：每行“名字|yyyy-MM-dd”，存在本机。 */
object Anniversaries {
    class Item(val name: String, val date: LocalDate)

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun load(c: Context): List<Item> =
        (prefs(c).getString("anniversaries", "") ?: "").lines().mapNotNull { line ->
            val i = line.lastIndexOf('|')
            if (i <= 0) return@mapNotNull null
            val d = try { LocalDate.parse(line.substring(i + 1).trim()) } catch (e: Exception) { return@mapNotNull null }
            Item(line.substring(0, i).trim(), d)
        }

    private fun save(c: Context, items: List<Item>) {
        prefs(c).edit().putString("anniversaries", items.joinToString("\n") { it.name + "|" + it.date }).apply()
    }

    /** 返回错误提示，成功返回 null。 */
    fun add(c: Context, name: String, dateText: String): String? {
        val n = name.trim().replace("|", " ").replace("\n", " ")
        if (n.isEmpty()) return "先写个名字。"
        val d = try { LocalDate.parse(dateText.trim()) } catch (e: Exception) { return "日期格式是 2026-12-25 这样。" }
        val all = load(c)
        if (all.size >= 30) return "最多存 30 个。"
        save(c, all + Item(n, d))
        return null
    }

    fun remove(c: Context, index: Int) {
        val all = load(c).toMutableList()
        if (index in all.indices) { all.removeAt(index); save(c, all) }
    }

    /** 离今天几天：未来的日期说“还有 N 天”，过去的说“已经 N 天”；每年重复的纪念日算下一次。 */
    fun describe(item: Item): String {
        val today = LocalDate.now()
        if (item.date.isAfter(today)) return "还有 " + ChronoUnit.DAYS.between(today, item.date) + " 天"
        val passed = ChronoUnit.DAYS.between(item.date, today)
        var next = item.date.withYear(today.year)
        if (next.isBefore(today)) next = next.plusYears(1)
        val untilNext = ChronoUnit.DAYS.between(today, next)
        return "已经 $passed 天；下个周年" + (if (untilNext == 0L) "就是今天！" else "还有 $untilNext 天")
    }
}

/**
 * 每日小仪式。需要 AI 的几项通过 [onAsk] 把一句话交给主 AI（和你在首页打字一样）。
 * [canAsk] 为 false（没配好模型，或 AI 正忙）时这些按钮不可点。
 */
@Composable
fun RitualScreen(canAsk: Boolean, onAsk: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var fortune by remember { mutableStateOf(Fortune.today(context)) }
    var items by remember { mutableStateOf(Anniversaries.load(context)) }
    var name by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var focusText by remember { mutableStateOf(Focus.status(context)) }
    var ledgerTick by remember { mutableStateOf(0) }
    var brief by remember { mutableStateOf(Briefing.task(context)) }
    var briefH by remember { mutableStateOf("8") }
    var briefM by remember { mutableStateOf("00") }
    var briefMsg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            focusText = Focus.status(context)
            delay(15_000)
        }
    }
    val noTools = "（这是聊天，不要调用任何工具，不要操作手机。）"

    Column(
        modifier = Modifier
            .systemBarsPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("每日陪伴", style = MaterialTheme.typography.headlineSmall)
        Button(onClick = onBack) { Text("返回") }
        if (!canAsk) Text("提示：要先在「模型」里配好 AI，并且 AI 现在不忙，下面需要 AI 的按钮才能点。", style = MaterialTheme.typography.bodySmall)

        TitleHint("今日抽签", "一天一签，签文是内置的，不耗 token。")
        val f = fortune
        if (f == null) {
            Button(onClick = { fortune = Fortune.draw(context) }) { Text("抽一签") }
        } else {
            Text("【" + f.level + "】" + f.line, style = MaterialTheme.typography.bodyLarge)
            Text("幸运色：" + f.color + "　幸运数字：" + f.number, style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = canAsk, onClick = {
                onAsk("我今天抽到【" + f.level + "】：" + f.line + " 幸运色" + f.color + "，幸运数字" + f.number +
                    "。请用${PersonaStore.shown}的口吻给我解一下签，温柔一点、两三句话，再给一个今天可以做的小行动。$noTools")
            }) { Text("让${PersonaStore.shown}解签") }
        }

        Text("睡前故事", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((label, theme) in listOf("星空" to "星空和月亮", "森林" to "安静的森林", "小猫" to "一只迷路的小猫")) {
                TextButton(enabled = canAsk, onClick = {
                    onAsk("请讲一个大约 3 分钟能读完的睡前小故事，主题是$theme，语气轻柔、节奏慢，结尾让人安心想睡。$noTools")
                }) { Text(label) }
            }
        }

        TitleHint("今日日记", "${PersonaStore.shown}会问你几个小问题（一次一个），再帮你写成一小段日记。")
        TextButton(enabled = canAsk, onClick = {
            onAsk("请帮我写今天的日记：先在聊天里问我 2 到 3 个关于今天的小问题（一次只问一个，等我回答再问下一个），" +
                "然后把我的回答写成一段 150 字以内、第一人称、温暖的日记。$noTools")
        }) { Text("开始写日记") }

        TitleHint("纪念日", "只存在这部手机上。日期写成 2026-12-25 这样。")
        for ((i, a) in items.withIndex()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(a.name + "　" + a.date, style = MaterialTheme.typography.bodyMedium)
                    Text(Anniversaries.describe(a), style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { Anniversaries.remove(context, i); items = Anniversaries.load(context) }) { Text("删除") }
            }
        }
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名字，比如：认识的第一天") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = date, onValueChange = { date = it }, label = { Text("日期 2026-12-25") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            val err = Anniversaries.add(context, name, date)
            msg = err ?: ""
            if (err == null) { name = ""; date = ""; items = Anniversaries.load(context) }
        }) { Text("添加纪念日") }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)

        TitleHint("健康小提醒", "固定台词，不耗 token；晚上 10 点到早上 8 点不打扰。喝水和久坐会发通知，整点报时只让悬浮球说一声。")
        for (k in Reminders.KINDS) {
            var on by remember { mutableStateOf(Reminders.enabled(context, k)) }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(k.label, style = MaterialTheme.typography.bodyMedium)
                    Text(k.hint, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { on = !on; Reminders.set(context, k, on) }) { Text(if (on) "已开启，点一下关闭" else "点一下开启") }
            }
        }

        TitleHint("记账", "对 AI 说“午饭 28”就能记一笔，说“这个月花了多少”就能汇总。账只存在这部手机上。")
        val tick = ledgerTick
        val sum = remember(tick) { Ledger.summary(context, "month") }
        Text("本月 支出 " + Ledger.money(sum.expense) + "　收入 " + Ledger.money(sum.income) + "　共 " + sum.count + " 笔", style = MaterialTheme.typography.bodyMedium)
        for (e in remember(tick) { Ledger.all(context).takeLast(5).reversed() }) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(Ledger.describe(e), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { Ledger.removeAt(context, e.index); ledgerTick++ }) { Text("删除") }
            }
        }

        TitleHint("每日早报", "每天固定时间，后台汇总今天的日程和天气，用通知告诉你。要先配好云端 AI；每天会用一点 token。")
        val bt = brief
        if (bt != null) {
            Text("已开启：每天 " + bt.hour + ":" + bt.minute.toString().padStart(2, '0'), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { Briefing.disable(context); brief = Briefing.task(context) }) { Text("关闭早报") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = briefH, onValueChange = { briefH = it.take(2) }, label = { Text("时") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = briefM, onValueChange = { briefM = it.take(2) }, label = { Text("分") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Button(onClick = {
                val h = briefH.trim().toIntOrNull()
                val m = briefM.trim().toIntOrNull()
                if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                    briefMsg = "时间要写成数字，比如 8 和 00。"
                } else if (!Briefing.enable(context, h, m)) {
                    briefMsg = "没能开启：定时任务已满，先去删掉一些。"
                } else {
                    briefMsg = ""
                    brief = Briefing.task(context)
                }
            }) { Text("开启早报") }
            if (briefMsg.isNotEmpty()) Text(briefMsg, style = MaterialTheme.typography.bodySmall)
        }
    }
}
