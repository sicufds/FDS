package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.ai.KeyVault
import app.fds.core.ai.Providers
import app.fds.relay.TrustGate
import kotlinx.serialization.json.JsonObject

/**
 * 1.9.99 诚实清单 + 一键自检。
 * 2.0 可以是半成品，但不能假装成品：能做什么、不做什么、哪些还在预览，写在这里；每一层现在好不好，点一下就知道。
 */
object Capabilities {
    val CAN = listOf(
        "读写、整理和批量处理手机与工作区文件；修改前自动备份，可一键撤回",
        "读取屏幕、点击、滑动、输入，在其他应用中代为操作（需开启无障碍）",
        "编写代码并在本机运行 Python；处理 Excel、Word、PDF、压缩包",
        "联网搜索、读取网页；查找并调用免费的在线开源工具（如 Hugging Face）",
        "拉取、修改、推送 GitHub 项目，等待云端构建，失败时自动读取报错并修复",
        "任务中断后可继续；无法确认是否已执行的步骤先检查，不直接重做",
        "外部 AI（如 Claude）可通过「外部 AI 连接」使用相同的工具和安全机制",
        "密钥管理：支持多个 AI 服务商和多个密钥，自由切换"
    )
    val NEVER = listOf(
        "付款、转账、输入密码或验证码：一律拦截",
        "银行、支付类应用：不访问",
        "在社交账号中代为发送或发布：仅填写内容，由您点击发送",
        "撤回已发送的内容或其他应用中的操作：不支持，仅支持撤回文件"
    )
    val PREVIEW = listOf(
        "本地模型：不联网、不产生费用，但能力有限，仅适合对话和简单任务",
        "网页版 AI：需登录，速度较慢，网页改版后可能失效",
        "AI 团队 / AI 议会（多个 AI 分工）：可用，效果不稳定",
        "陪伴模式",
        "依赖外部开源工具的任务（图片转 3D、去除背景等）：结果取决于工具当时是否可用"
    )
}

@Composable
fun CapabilityPanel(onOpen: (String) -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("FDS 功能说明", style = MaterialTheme.typography.titleMedium)
        Text("列出已支持、不支持及预览中的功能。", style = MaterialTheme.typography.bodySmall)
        CapabilityStatusSection(onOpen)
        Text("✓ 已支持", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        for (s in Capabilities.CAN) Text("• " + s, style = MaterialTheme.typography.bodySmall)
        Text("✕ 不支持", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
        for (s in Capabilities.NEVER) Text("• " + s, style = MaterialTheme.typography.bodySmall)
        Text("◐ 预览（可用，尚不稳定）", style = MaterialTheme.typography.titleSmall)
        for (s in Capabilities.PREVIEW) Text("• " + s, style = MaterialTheme.typography.bodySmall)
    }
}

object SelfCheck {
    data class Item(val name: String, val ok: Boolean, val detail: String, val fix: String = "")

    /** 安全闸自测：付钱必须拦、删除必须问、查资料不能误拦。纯逻辑，不碰手机。 */
    fun gate(): Item {
        val g = TrustGate(); val none = JsonObject(emptyMap())
        val pay = g.judge("screen.tap", none, "点击「立即支付」", false, false).decision == TrustGate.Decision.BLOCK
        val del = g.judge("fs.delete", none, "删除 Download/a.txt", false, false).decision == TrustGate.Decision.ASK
        val ask = g.judge("web.ask_ai", none, "问：余额和密码规则", true, true).decision == TrustGate.Decision.AUTO
        val ok = pay && del && ask
        return Item("安全机制", ok, if (ok) "付款拦截、删除确认、资料查询判断正常" else "自检未通过（付款拦截=$pay 删除确认=$del 查询放行=$ask），请反馈")
    }

    fun run(c: Context): List<Item> {
        val out = ArrayList<Item>()
        val prefs = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        // AI 接入
        val src = prefs.getString("ai_source", "cloud") ?: "cloud"
        if (src == "cloud") {
            val p = prefs.getString("provider", "deepseek") ?: "deepseek"
            val has = try { KeyVault(c).hasKey(Providers.slot(p)) } catch (e: Throwable) { false }
            out.add(Item("AI 密钥", has, Providers.byId(p).name + if (has) " 已保存（连接状态可在密钥管理中查询余额或执行任务验证）" else " 没有密钥", if (has) "" else "wallet"))
        } else out.add(Item("AI 接入", true, if (src == "web") "使用网页版 AI" else "使用本地模型"))
        // 读屏
        val a11y = try { app.fds.tools.screen.A11yHealth.state(c) } catch (e: Throwable) { "off" }
        out.add(Item("读取屏幕与点击（无障碍）", a11y == app.fds.tools.screen.A11yHealth.OK,
            when (a11y) { app.fds.tools.screen.A11yHealth.OK -> "正常"; app.fds.tools.screen.A11yHealth.BROKEN -> "开关已开启但服务已停止，请关闭后重新开启"; else -> "未开启：AI 无法操作其他应用" },
            if (a11y == app.fds.tools.screen.A11yHealth.OK) "" else "a11y"))
        // 悬浮窗（确认框、左上角提示要用）
        val overlay = Settings.canDrawOverlays(c)
        out.add(Item("悬浮窗（确认窗口和执行提示）", overlay, if (overlay) "正常" else "未授予：在其他应用中无法显示确认窗口", if (overlay) "" else "overlay"))
        // 文件读写
        val fileOk = try {
            val f = java.io.File(c.filesDir, "code_ws/files/.selfcheck")
            f.parentFile?.mkdirs(); f.writeText("ok"); val r = f.readText() == "ok"; f.delete(); r
        } catch (e: Throwable) { false }
        out.add(Item("工作区文件读写", fileOk, if (fileOk) "正常" else "写入失败，存储空间可能已满"))
        // 撤回备份空间
        val free = try { UndoLog.freeBytes(c) } catch (e: Throwable) { 0L }
        val gb = free / (1024.0 * 1024 * 1024)
        out.add(Item("撤回备份", free > 1024L * 1024 * 1024, String.format("剩余 %.1f GB", gb) + if (free > 1024L * 1024 * 1024) "，修改文件前可正常备份" else "，不足 1 GB：大文件不再备份，改动可能无法撤回"))
        // 安全闸
        out.add(gate())
        // 断点
        val cp = try { Checkpoint.load(prefs) } catch (e: Throwable) { null }
        out.add(Item("任务断点", true, if (cp == null) "没有未完成的任务" else "有一个未完成的任务，可在「行动」页继续或撤回"))
        // 1.9.106 界面流畅度：最近一天里界面卡住超过 0.8 秒的次数和位置
        val day = System.currentTimeMillis() - 24 * 3600_000L
        val stalls = try { StallWatch.recent(c).filter { it.first > day } } catch (e: Throwable) { emptyList() }
        out.add(Item("界面流畅度", stalls.isEmpty(), if (stalls.isEmpty()) "近一天无明显卡顿" else
            "近一天卡顿 " + stalls.size + " 次，最长 " + stalls.maxOf { it.second } + " 毫秒。最近一次位置：" + stalls.last().third.take(120) + "。可截图发送给开发者定位"))
        // 外部 AI 连接（只报告）
        out.add(Item("外部 AI 连接", true, try { app.fds.relay.relaySummary(c) } catch (e: Throwable) { "未知" }))
        return out
    }
}

@Composable
fun SelfCheckPanel() {
    val c = LocalContext.current
    var items by remember { mutableStateOf(SelfCheck.run(c)) }
    var wallet by remember { mutableStateOf(false) }
    var bench by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("一键自检", style = MaterialTheme.typography.titleMedium)
        val bad = items.count { !it.ok }
        Text(if (bad == 0) "全部正常" else "有 $bad 项需要处理", style = MaterialTheme.typography.bodyMedium,
            color = if (bad == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        for (it in items) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text((if (it.ok) "✓ " else "✕ ") + it.name, style = MaterialTheme.typography.bodyMedium,
                        color = if (it.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                    Text(it.detail, style = MaterialTheme.typography.bodySmall)
                }
                when (it.fix) {
                    "wallet" -> TextButton(onClick = { wallet = true }) { Text("前往添加") }
                    "a11y" -> TextButton(onClick = { try { app.fds.tools.screen.A11yHealth.openSettings(c) } catch (e: Throwable) { } }) { Text("前往开启") }
                    "overlay" -> TextButton(onClick = { try { c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { } }) { Text("前往授予") }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { items = SelfCheck.run(c) }) { Text("重新检查") }
            KeepSetupButton("一键设置权限与后台运行")
        }
        SkinLine()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("AI 能力测试", style = MaterialTheme.typography.bodyMedium)
                Text(remember(bench) { Bench.lastLine(c) }, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { bench = true }) { Text("前往测试") }
        }
    }
    PopPanel(visible = bench, onDismiss = { bench = false }) { BenchPanel() }
    PopPanel(visible = wallet, onDismiss = { wallet = false; items = SelfCheck.run(c) }) { KeyWalletPanel() }
}

/**
 * 1.9.99 做完后由程序独立核对：AI 在回答里说它做出了哪些文件，FDS 自己去看这些文件在不在。
 * 不在就在回答后面如实标出来——AI 不能自己宣布成功。
 */
object ClaimCheck {
    private val WS = Regex("(?<![\\w/])(files/[^\\s，。；：、）)」』\"'`*]+\\.[A-Za-z0-9]{1,6})")
    private val PHONE = Regex("(?:手机:)?/?((?:Download|Documents|Pictures|DCIM|Movies|Music)/[^\\s，。；：、）)」』\"'`*]+\\.[A-Za-z0-9]{1,6})")

    fun claimed(answer: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        // 前面说的是删掉、移走、原来的文件，就不该存在，不核对
        fun gone(r: MatchResult) = Regex("删|移到|移走|移动|清理|原来|旧的|改名|重命名|回收站|不存在|找不到|没有").containsMatchIn(answer.substring(maxOf(0, r.range.first - 14), r.range.first))
        WS.findAll(answer).forEach { if (!gone(it)) out.add(it.groupValues[1] to true) }
        PHONE.findAll(answer).forEach { if (!gone(it)) out.add(it.groupValues[1] to false) }
        return out.distinctBy { it.first }.take(12)
    }

    /** 返回不存在的文件（工作区或手机存储）。 */
    fun missing(c: Context, answer: String): List<String> = claimed(answer).filter { (p, ws) ->
        val f = if (ws) java.io.File(try { app.fds.tools.device.CodeWorkspace.root(c) } catch (e: Throwable) { java.io.File(c.filesDir, "code_ws") }, p) else java.io.File(android.os.Environment.getExternalStorageDirectory(), p)
        try { !f.exists() } catch (e: Throwable) { false }
    }.map { it.first }

    fun note(c: Context, answer: String): String {
        val m = try { missing(c, answer) } catch (e: Throwable) { emptyList() }
        if (m.isEmpty()) return ""
        return "\n\n⚠ FDS 核对：AI 提到的这些文件实际不存在：" + m.joinToString("、") + "。请勿视为已完成，可点击「更换方法重试」或要求重新生成。"
    }
}
