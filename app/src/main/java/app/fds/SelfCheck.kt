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
        "读写、整理、批量处理手机和工作区里的文件；改之前自动备份，可一键撤回",
        "读屏幕、点按、滑动、输入，在别的 App 里替你操作（需要开启无障碍）",
        "写代码并在手机上运行 Python；处理 Excel、Word、PDF、压缩包",
        "联网搜索、读网页；自己去找并调用网上免费的开源工具（如 Hugging Face）",
        "拉取、修改、推送 GitHub 项目，等云端构建，失败自己读报错修",
        "任务中断后续做；不确定是否已执行的步骤先检查、不直接重做",
        "外部 AI（如 Claude）通过「外部 AI 连接」使用同一套工具和安全闸",
        "钥匙钱包：多家 AI、多把钥匙，自己选用哪把"
    )
    val NEVER = listOf(
        "付款、转账、输入密码或验证码：安全闸一律拦下",
        "银行、支付类 App：不碰",
        "替你在社交账号上发送或发布：只填好内容，发送键由你按",
        "撤回已经发出去的内容、在别的 App 里已完成的操作：做不到，撤回只管文件"
    )
    val PREVIEW = listOf(
        "手机本地模型：不联网不花钱，但能力弱，只适合闲聊和简单事",
        "网页版 AI 当大脑：要登录，速度慢，网页改版就可能失效",
        "AI 团队 / AI 议会（多家 AI 分工）：能用，效果不稳定",
        "陪伴模式",
        "依赖外部开源工具的任务（图片转 3D、去背景等）：成败取决于工具当天是否在线"
    )
}

@Composable
fun CapabilityPanel(onOpen: (String) -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("FDS 能做什么", style = MaterialTheme.typography.titleMedium)
        Text("如实写：做得到的、不会做的、还在预览的。", style = MaterialTheme.typography.bodySmall)
        CapabilityStatusSection(onOpen)
        Text("✓ 能做", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        for (s in Capabilities.CAN) Text("• " + s, style = MaterialTheme.typography.bodySmall)
        Text("✕ 不做 / 做不到", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
        for (s in Capabilities.NEVER) Text("• " + s, style = MaterialTheme.typography.bodySmall)
        Text("◐ 预览（能用，但还不稳）", style = MaterialTheme.typography.titleSmall)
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
        return Item("安全闸", ok, if (ok) "付钱会拦、删除会问、查资料不误拦" else "自测没通过（付钱拦截=$pay 删除询问=$del 查资料放行=$ask），请反馈")
    }

    fun run(c: Context): List<Item> {
        val out = ArrayList<Item>()
        val prefs = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        // AI 接入
        val src = prefs.getString("ai_source", "cloud") ?: "cloud"
        if (src == "cloud") {
            val p = prefs.getString("provider", "deepseek") ?: "deepseek"
            val has = try { KeyVault(c).hasKey(Providers.slot(p)) } catch (e: Throwable) { false }
            out.add(Item("AI 钥匙", has, Providers.byId(p).name + if (has) " 已保存（能否连通请在钱包里查余额或跑一次任务）" else " 还没有钥匙", if (has) "" else "wallet"))
        } else out.add(Item("AI 接入", true, if (src == "web") "用的是网页版 AI" else "用的是手机本地模型"))
        // 读屏
        val a11y = try { app.fds.tools.screen.A11yHealth.state(c) } catch (e: Throwable) { "off" }
        out.add(Item("读屏幕与点按（无障碍）", a11y == app.fds.tools.screen.A11yHealth.OK,
            when (a11y) { app.fds.tools.screen.A11yHealth.OK -> "正常"; app.fds.tools.screen.A11yHealth.BROKEN -> "开关开着但服务停了，关掉再打开"; else -> "没开启：AI 不能操作别的 App" },
            if (a11y == app.fds.tools.screen.A11yHealth.OK) "" else "a11y"))
        // 悬浮窗（确认框、左上角提示要用）
        val overlay = Settings.canDrawOverlays(c)
        out.add(Item("悬浮窗（确认框和执行提示）", overlay, if (overlay) "正常" else "没授予：在别的 App 里时看不到确认框", if (overlay) "" else "overlay"))
        // 文件读写
        val fileOk = try {
            val f = java.io.File(c.filesDir, "code_ws/files/.selfcheck")
            f.parentFile?.mkdirs(); f.writeText("ok"); val r = f.readText() == "ok"; f.delete(); r
        } catch (e: Throwable) { false }
        out.add(Item("工作区文件读写", fileOk, if (fileOk) "正常" else "写不进去，可能存储满了"))
        // 撤回备份空间
        val free = try { UndoLog.freeBytes(c) } catch (e: Throwable) { 0L }
        val gb = free / (1024.0 * 1024 * 1024)
        out.add(Item("撤回备份", free > 1024L * 1024 * 1024, String.format("手机剩 %.1f GB", gb) + if (free > 1024L * 1024 * 1024) "，改文件前能正常备份" else "，不到 1GB：大文件不再备份，改动可能撤不回"))
        // 安全闸
        out.add(gate())
        // 断点
        val cp = try { Checkpoint.load(prefs) } catch (e: Throwable) { null }
        out.add(Item("任务断点", true, if (cp == null) "没有做到一半的任务" else "有一个没做完的任务，在「行动」页可以继续或撤回"))
        // 1.9.106 界面流畅度：最近一天里界面卡住超过 0.8 秒的次数和位置
        val day = System.currentTimeMillis() - 24 * 3600_000L
        val stalls = try { StallWatch.recent(c).filter { it.first > day } } catch (e: Throwable) { emptyList() }
        out.add(Item("界面流畅度", stalls.isEmpty(), if (stalls.isEmpty()) "最近一天没有明显卡住" else
            "最近一天卡住 " + stalls.size + " 次，最长 " + stalls.maxOf { it.second } + " 毫秒。最近一次卡在：" + stalls.last().third.take(120) + "。截图发给开发者能快速定位"))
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
                    "wallet" -> TextButton(onClick = { wallet = true }) { Text("去添加") }
                    "a11y" -> TextButton(onClick = { try { app.fds.tools.screen.A11yHealth.openSettings(c) } catch (e: Throwable) { } }) { Text("去开启") }
                    "overlay" -> TextButton(onClick = { try { c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { } }) { Text("去授予") }
                }
            }
        }
        Button(onClick = { items = SelfCheck.run(c) }) { Text("重新检查") }
        SkinLine()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("AI 能力测试", style = MaterialTheme.typography.bodyMedium)
                Text(remember(bench) { Bench.lastLine(c) }, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { bench = true }) { Text("去测试") }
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
        val f = if (ws) java.io.File(c.filesDir, "code_ws/" + p) else java.io.File(android.os.Environment.getExternalStorageDirectory(), p)
        try { !f.exists() } catch (e: Throwable) { false }
    }.map { it.first }

    fun note(c: Context, answer: String): String {
        val m = try { missing(c, answer) } catch (e: Throwable) { emptyList() }
        if (m.isEmpty()) return ""
        return "\n\n⚠ FDS 核对：AI 提到的这些文件实际不存在：" + m.joinToString("、") + "。请不要当作已完成，可以点「换个方法再试」或让它重新生成。"
    }
}
