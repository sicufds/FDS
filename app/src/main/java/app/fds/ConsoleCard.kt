package app.fds

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.dp

/** 等待回复的一行字：真实的“已等 N 秒”，超过 30 秒会明说。 */
fun waitLine(s: TaskConsole.Snap, now: Long): String {
    if (s.waiting.isEmpty()) return ""
    val sec = ((now - s.waitSince) / 1000).coerceAtLeast(0)
    return "⏳ 正在等待 " + s.waiting + " 响应 · 已等待 " + sec + " 秒" +
        (if (sec >= 30) "（超过 30 秒未响应，可停止任务后重试，或更换模型）" else "")
}

/** 首页/任务页用的实况条：此刻真的在发生什么（等回复多久 / 在做哪一步 / 等你确认 / 出了什么问题）。 */
@Composable
fun LiveStatusLine(toolNames: Map<String, String>) {
    var snap by remember { mutableStateOf(TaskConsole.snapshot()) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            snap = TaskConsole.snapshot()
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    val s = snap
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (s.problem.isNotEmpty()) { Text("⚠ " + s.problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error); ProblemFix(s.problem) }
        val w = waitLine(s, now)
        val p = s.pending
        val c = s.current
        when {
            p != null -> Text("⏸ 等待确认：" + p.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            w.isNotEmpty() -> {
                Text(w, style = MaterialTheme.typography.bodyMedium)
                if (s.partial.isNotEmpty()) Text("✍ " + s.partial, style = MaterialTheme.typography.bodySmall, maxLines = 6)
            }
            c != null -> Text("▶ 正在执行：" + (toolNames[c.tool] ?: c.tool) + (if (c.text.isNotEmpty() && !c.text.startsWith("{")) "（" + c.text + "）" else ""), style = MaterialTheme.typography.bodyMedium)
            else -> Text("… 正在规划下一步（暂无新进展）", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** 任务为什么没做成，用大白话说：(一句话结论, 怎么办, 是不是模型/连接的问题)。没失败返回 null。stuck = 最后一个出错的步骤。 */
fun failureHelp(answer: String, stuck: String?): Triple<String, String, Boolean>? {
    val a = answer.trim()
    if (app.fds.core.ai.Review.isOne(a)) return Triple(app.fds.core.ai.Review.HEAD + "。", "内容被判定为敏感。请更换表述后重试，或在「模型」页更换其他 AI。", true)
    val conn = a.startsWith("连接 AI 失败") || a.startsWith("本地模型发生错误")
    if (conn) {
        val hint = when {
            a.contains("余额不足") || a.contains("402") -> "账户余额不足：请点击「打开密钥管理更换」，或前往服务商充值。"
            a.contains("401") || a.contains("403") -> "密钥错误或已失效：请点击「打开密钥管理更换」。"
            a.contains("429") -> "请求过于频繁，请在 1~2 分钟后重试。"
            a.contains("404") -> "模型名称或地址错误，请在「模型」页检查。"
            a.contains("超时") || a.contains("timeout", true) -> "AI 响应超时：网络异常或服务商繁忙，请稍后重试或更换模型。"
            else -> "请先重试；如仍失败，请在「模型」页检查或更换模型。"
        }
        return Triple("AI 连接失败。", hint, true)
    }
    val where = if (stuck.isNullOrBlank()) "" else "中断位置：" + stuck.take(80) + "。"
    return when {
        a.startsWith("任务跑了太久") -> Triple("任务超时，已自动停止。" + where, "可点击「更换方法重试」，或将任务拆分后执行。", false)
        a.startsWith("已达到最大步数") -> Triple("已达步数上限，任务未完成。" + where, "点击「更换方法重试」，AI 将获知上次的中断位置并改用其他方式。", false)
        a == "（AI 未返回内容）" -> Triple("AI 未返回内容。", "模型可能不稳定，请重试，或在「模型」页更换模型。", true)
        else -> null
    }
}

/** “换个方法再试”发给 AI 的话：告诉它上次怎么没成。 */
fun retryPrompt(goal: String, answer: String, stuck: String?): String =
    goal.substringBefore("\n\n【上次未完成】").trim() + "\n\n【上次未完成】" + answer.trim().take(200) + (if (stuck.isNullOrBlank()) "" else "；卡在：" + stuck.take(200)) +
        "。这次先想想为什么没成，换一种办法（换入口、换工具、先读屏幕确认在哪一页），不要照原样重复。"

/** 任务失败时的提示和下一步按钮：一句大白话说卡在哪，再给几个能点的办法。 */
@Composable
fun FailureNotice(answer: String, onModel: () -> Unit, onRetry: () -> Unit, goal: String = "", onRun: ((String) -> Unit)? = null) {
    val stuck = remember(answer) {
        TaskConsole.snapshot().recent.lastOrNull { it.kind == "err" }?.let { it.tool + "：" + it.text }
    }
    val help = failureHelp(answer, stuck) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("✗ " + help.first, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Text(help.second, style = MaterialTheme.typography.bodySmall)
        Text("原话：" + answer.take(120), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (help.third) ProblemFix(answer)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!help.third && onRun != null && goal.isNotBlank()) TextButton(onClick = { onRun(retryPrompt(goal, answer, stuck)) }) { Text("更换方法重试") }
            TextButton(onClick = onRetry) { Text("重试") }
            if (help.third) TextButton(onClick = onModel) { Text("前往「模型」页") }
            TextButton(onClick = { terminalOpen.value = true }) { Text("查看终端") }
        }
    }
}

/** 「任务」页里的任务控制台：AI 现在在做什么，一眼看清，能暂停、继续、停止。 */
@Composable
fun TaskConsoleCard(runner: AgentRunner, toolNames: Map<String, String>) {
    var snap by remember { mutableStateOf(TaskConsole.snapshot()) }
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        // 只在这个页面显示时刷新；没任务在跑就 3 秒看一次，在跑才每秒
        while (true) {
            snap = TaskConsole.snapshot()
            kotlinx.coroutines.delay(if (runner.running) 1000 else 3000)
        }
    }
    val s = snap
    if (s.goal.isEmpty()) return
    val name = { id: String -> toolNames[id] ?: id }
    val status = when {
        s.pending != null && runner.running -> "等待确认"
        runner.running && runner.paused -> "已暂停"
        runner.running -> "进行中"
        s.finished -> "已结束"
        else -> "已停止"
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("任务控制台", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (runner.running && !runner.paused) BreathingDot(7.dp)
                    Text(status + (if (s.by.isNotEmpty()) " · " + s.by else ""), color = MaterialTheme.colorScheme.primary)
                }
            }
            Text("目标：" + s.goal.take(300) + if (s.goal.length > 300) "…" else "", style = MaterialTheme.typography.bodyMedium)
            if (s.problem.isNotEmpty()) { Text("⚠ " + s.problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error); ProblemFix(s.problem) }
            if (runner.running) { val w = waitLine(s, System.currentTimeMillis()); if (w.isNotEmpty()) Text(w, style = MaterialTheme.typography.bodyMedium) }
            if (s.stage.isNotEmpty()) Text("阶段：" + s.stage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (s.plan.isNotEmpty()) {
                Text("方案", style = MaterialTheme.typography.labelLarge)
                Text(if (expanded) s.plan else s.plan.take(160) + (if (s.plan.length > 160) "…" else ""), style = MaterialTheme.typography.bodySmall)
                if (s.plan.length > 160) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起方案" else "展开方案") }
            }
            s.pending?.let {
                Text("⏸ 等待确认：" + it.text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                Text("确认窗口位于屏幕上方，请在该处选择允许或拒绝", style = MaterialTheme.typography.bodySmall)
            }
            s.current?.let {
                if (s.pending == null) Text("▶ 正在执行：" + name(it.tool) + (if (it.text.isNotEmpty()) "（" + it.text + "）" else ""), style = MaterialTheme.typography.bodyMedium)
            }
            if (s.errors > 0) Text("出错或被拒绝 " + s.errors + " 次，下方以 ✗ 标记", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (s.finished && s.result.isNotEmpty()) Text("结果：" + s.result, style = MaterialTheme.typography.bodySmall)
            val shown = s.recent.filter { it.kind == "ok" || it.kind == "err" }.takeLast(8).reversed()
            if (shown.isNotEmpty()) {
                Text("最近步骤", style = MaterialTheme.typography.labelLarge)
                for (st in shown) {
                    Text(
                        (if (st.kind == "err") "✗ " else "✓ ") + name(st.tool) + "：" + st.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (st.kind == "err") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (runner.running) {
                    TextButton(onClick = { runner.paused = !runner.paused; snap = TaskConsole.snapshot() }) { Text(if (runner.paused) "继续" else "暂停") }
                    TextButton(onClick = { draft = s.goal; editing = true }) { Text("修改目标") }
                    TextButton(onClick = { runner.cancel() }) { Text("终止") }
                }
                TextButton(onClick = { terminalOpen.value = true }) { Text("终端") }
            }
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (editing) {
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("修改目标") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已完成的步骤将保留，不会重复执行。当前步骤完成后，AI 将按新目标调整后续步骤。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = draft, onValueChange = { draft = it.take(Checkpoint.GOAL) }, maxLines = 8, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    note = if (runner.changeGoal(draft)) "目标已修改，将在下一步生效" else "无法修改：任务已结束或目标为空"
                    editing = false
                    snap = TaskConsole.snapshot()
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } }
        )
    }
}
