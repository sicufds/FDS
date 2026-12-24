package app.fds

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** 导出日志前遮掉疑似密钥和长数字串（手机号、卡号等）。 */
private fun mask(text: String): String =
    text.replace(Regex("sk-[A-Za-z0-9_\\-]{8,}"), "sk-****")
        .replace(Regex("AIza[A-Za-z0-9_\\-]{10,}"), "AIza****")
        .replace(Regex("\\d{8,}")) { it.value.take(2) + "****" + it.value.takeLast(2) }

/** 关于：版本、使用须知、开源许可，以及“导出日志”（出问题时发给作者）。 */
@Composable
fun AboutScreen(log: ActivityLog, onBack: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }
    }
    var showTerms by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .systemBarsPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SkinHead("关于 FDS", onBack)
        Text("Fabbricante di Sogni · 版本 $version", style = MaterialTheme.typography.titleMedium)
        Text("开源的安卓应用。可以在手机上写插件，也可以把 Claude、ChatGPT 这类 AI 接到手机上。能做什么、不能做什么，由你决定。", style = MaterialTheme.typography.bodyMedium)
        // 系统分享已装应用时叫 base.apk；从这里分享会改名成 FDS-版本号.apk
        Button(onClick = {
            try {
                val src = java.io.File(context.applicationInfo.sourceDir)
                val dir = java.io.File(context.cacheDir, "updates").also { it.mkdirs() }
                val out = java.io.File(dir, "FDS-$version.apk")
                if (!out.exists() || out.length() != src.length()) src.copyTo(out, overwrite = true)
                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", out)
                val send = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, "分享 FDS-$version.apk").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                android.widget.Toast.makeText(context, "没能准备安装包：" + (e.message ?: ""), android.widget.Toast.LENGTH_SHORT).show()
            }
        }) { Text("把 FDS 分享给别人（FDS-$version.apk）") }

        TextButton(onClick = { showTerms = !showTerms }) { Text(if (showTerms) "收起使用须知" else "查看使用须知") }
        if (showTerms) Text(Legal.TERMS, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showLicenses = !showLicenses }) { Text(if (showLicenses) "收起开源许可" else "查看开源许可") }
        if (showLicenses) Text(Legal.LICENSES, style = MaterialTheme.typography.bodySmall)

        SkinCard {
            fun open(url: String) = try { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (_: Exception) { android.widget.Toast.makeText(context, "没有能打开网页的应用", android.widget.Toast.LENGTH_SHORT).show() }
            SkinLink("源代码", "github.com/sicufds/FDS", first = true) { open(SOURCE) }
            SkinLink("隐私说明", "每一项数据去了哪里") { open("$SOURCE/blob/main/docs/PRIVACY.md") }
            SkinLink("权限说明", "每个权限为什么要，不给会怎样") { open("$SOURCE/blob/main/docs/PERMISSIONS.md") }
        }

        Text("反馈问题", style = MaterialTheme.typography.titleMedium)
        SkinCard { SkinLink("提一个问题或想法", "在 GitHub 上公开提交，需要 GitHub 账号", first = true) {
            try { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("$SOURCE/issues/new/choose")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (_: Exception) { android.widget.Toast.makeText(context, "没有能打开网页的应用", android.widget.Toast.LENGTH_SHORT).show() }
        } }
        Text(
            "也可以把最近的日志私下发给作者。日志里有你对 AI 说过的话和 AI 的操作，发送前请先点“预览”看一眼；" +
                "点“分享日志”后由你自己选发给谁、按发送，FDS 不会自动发出。发出前会自动遮掉疑似密钥和长数字串（手机号、卡号等）。",
            style = MaterialTheme.typography.bodySmall
        )
        TextButton(onClick = { preview = mask(log.readAll().takeLast(3000)).ifBlank { "（日志是空的）" } }) { Text("预览最近的日志") }
        if (preview.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer { Text(preview, style = MaterialTheme.typography.bodySmall) }
        Button(onClick = {
            val text = mask(log.readAll().takeLast(20000))
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "FDS $version 日志\n\n$text")
            }
            context.startActivity(Intent.createChooser(send, "分享日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }) { Text("分享日志") }
    }
}

private const val SOURCE = "https://github.com/sicufds/FDS"
