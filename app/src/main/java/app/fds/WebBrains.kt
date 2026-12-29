package app.fds

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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

/**
 * 网页版（订阅模式）：不用钥匙，用你自己在 AI 网站上的账号和会员。
 * FDS 把网页放在自己的悬浮窗里（平时透明），把问题打进去、把回答读回来。
 * 只有“体检通过”的网站才会被派去干活、进 AI 议会。
 */
object WebBrains {
    fun ready(ctx: Context, id: String): Boolean = app.fds.webai.WebHealth.lastOk(ctx, id) > 0L

    /** 体检通过的网站：id 到名字。 */
    fun readySites(ctx: Context): List<Pair<String, String>> = try {
        app.fds.webai.WebAiManager.sites(ctx).filter { ready(ctx, it.config.id) }.map { it.config.id to it.config.name }
    } catch (e: Exception) { emptyList() }

    fun name(ctx: Context, id: String): String = try {
        app.fds.webai.WebAiManager.sites(ctx).firstOrNull { it.config.id == id }?.config?.name ?: id
    } catch (e: Exception) { id }

    /** 设成干活用的 AI。 */
    fun use(ctx: Context, id: String) {
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        p.edit().putString("web_site", id).putString("ai_source", "web").apply()
        try { GptChan.sync(p) } catch (e: Exception) { }
    }
}

/**
 * 网页版的全部设置：选网站 → 登录 → 一键体检 → 用它执行。
 * onUse：用户点了“用它执行”。
 */
@Composable
fun WebSitesPanel(onUse: (String) -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val ui = remember { Handler(Looper.getMainLooper()) }
    var recipeTick by remember { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    val sites = remember(recipeTick) { app.fds.webai.WebAiManager.sites(context) }
    var open by remember { mutableStateOf(prefs.getString("web_site", "") ?: "") }
    var out by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 去系统里开悬浮窗权限时，记着回来要打开哪个网站
    var after by remember { mutableStateOf<String?>(null) }

    fun runBg(label: String, job: () -> String) {
        if (busy) return
        busy = true
        out = label
        Thread {
            val r = try { job() } catch (e: Throwable) { "出错：" + (e.message ?: "") }
            ui.post { out = r; busy = false; tick++ }
        }.start()
    }
    fun login(id: String) { val s = app.fds.webai.WebAiManager.session(context, id); if (s != null) runBg("正在打开网页…") { s.open().detail } }
    /** 网页放在悬浮窗里。没有权限就直接带用户去打开，不只是说一句。 */
    fun needOverlay(id: String): Boolean {
        if (android.provider.Settings.canDrawOverlays(context)) return false
        after = id; out = "请开启「显示在其他应用上层」并返回此处，网页将自动打开。"
        try { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + context.packageName))) }
        catch (e: Exception) { after = null; out = "无法打开系统设置，请在「设置 → 应用 → FDS」中开启悬浮窗权限。" }
        return true
    }
    androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused.let { on ->
        androidx.compose.runtime.LaunchedEffect(on) {
            val id = after
            if (on && id != null) { after = null; if (android.provider.Settings.canDrawOverlays(context)) login(id) else out = "悬浮窗权限未开启，无法打开网页。请重新点击「① 登录」。" }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "无需密钥，不按用量计费：使用您在 ChatGPT、DeepSeek、Kimi 等网站的账号和会员。" +
                "首次使用需登录并检测，通过后可执行任务并参与 AI 议会。速度低于 API 密钥方式。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (sites.isEmpty()) Text("没有可用的网站配方，请点击「更新网站配方」。", style = MaterialTheme.typography.bodySmall)
        val main = if ((prefs.getString("ai_source", "cloud") ?: "cloud") == "web") prefs.getString("web_site", "") ?: "" else ""
        tick.let { }
        for (a in sites) {
            val id = a.config.id
            val ok = WebBrains.ready(context, id)
            val selected = open == id
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().clickable { open = if (selected) "" else id; out = "" }
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(a.config.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(
                            when {
                                id == main -> "使用中"
                                ok -> "✓ 检测通过"
                                else -> "未登录或未检测"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (selected) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // 还没通过检测时，登录是下一步，用实心按钮
                            if (ok) OutlinedButton(enabled = !busy, onClick = { if (!needOverlay(id)) login(id) }) { Text("① 登录") }
                            else Button(enabled = !busy, onClick = { if (!needOverlay(id)) login(id) }) { Text("① 登录") }
                            OutlinedButton(enabled = !busy, onClick = {
                                val s = app.fds.webai.WebAiManager.session(context, id)
                                if (s != null && !needOverlay(id)) runBg("正在检测，最长 2 分钟…") { app.fds.webai.WebHealth.check(context, id, s).report }
                            }) { Text("② 检测") }
                        }
                        val useIt = {
                            WebBrains.use(context, id)
                            tick++
                            out = if (ok) "设置完成，后续任务使用 " + a.config.name + " 执行。" else "已设为执行任务的 AI。尚未通过检测，首次使用时如需登录，将显示网页。"
                            onUse(id)
                        }
                        val label = if (id == main) "正在使用" else "③ 设为执行 AI"
                        if (ok) Button(enabled = !busy && id != main, onClick = useIt, modifier = Modifier.fillMaxWidth()) { Text(label) }
                        else OutlinedButton(enabled = !busy && id != main, onClick = useIt, modifier = Modifier.fillMaxWidth()) { Text(label) }
                        if (out.isNotBlank()) SelectionContainer { Text(out, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                        else if (!ok) Text("请先点击 ①，在网页中登录后点击「收起」，再点击 ② 检测。", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (out.isNotBlank() && sites.none { it.config.id == open }) SelectionContainer { Text(out, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = !busy, onClick = {
                runBg("正在检查网站配方…") { val r = app.fds.webai.RecipeUpdater.update(context); ui.post { recipeTick++ }; r }
            }) { Text("更新网站配方") }
            if (open.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                val s = app.fds.webai.WebAiManager.session(context, open)
                if (s != null) runBg("正在诊断…") { s.diagnose() }
            }) { Text("诊断（用于向开发者反馈）") }
        }
    }
}

/** 工作台上“还没接 AI”时的第二条路：不用钥匙，用网页版。 */
@Composable
fun WebStartCard(onUse: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { open = true }) {
            Column(Modifier.weight(1f)) {
                TitleInfo("没有密钥？使用网页版", "使用您在 ChatGPT、DeepSeek、Kimi 等网站的账号，无需 API 密钥，不按用量计费。登录并通过检测后即可使用。")
                Text("使用您的 AI 网站账号，不另行收费", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("开始", color = MaterialTheme.colorScheme.primary)
        }
    }
    PopPanel(open, { open = false }) {
        PanelTitle("使用网页版 AI")
        WebSitesPanel { id -> onUse(id) }
    }
}
