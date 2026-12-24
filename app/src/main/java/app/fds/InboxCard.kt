package app.fds

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.fds.tools.files.Inbox

/** 首页的“收集箱”卡片：有几项、一键让 AI 整理。空的时候只显示怎么放进来。 */
@Composable
fun InboxCard(busy: Boolean, onOrganize: () -> Unit) {
    val ctx = LocalContext.current
    var n by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            n = try { Inbox.count(ctx) } catch (e: Exception) { 0 }
            kotlinx.coroutines.delay(2000)
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        var ok = 0
        for (u in uris) {
            val name = try {
                ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (e: Exception) { null } ?: "file"
            val f = try { ctx.contentResolver.openInputStream(u)?.use { Inbox.add(ctx, name, it) } } catch (e: Exception) { null }
            if (f != null) ok++
        }
        if (uris.isNotEmpty()) {
            Toast.makeText(ctx, if (ok == uris.size) "已放进收集箱 $ok 个文件" else "放进 $ok 个，${uris.size - ok} 个读不了", Toast.LENGTH_SHORT).show()
            n = try { Inbox.count(ctx) } catch (e: Exception) { n }
        }
    }
    FdsCard {
        Column {
            Text("📥 收集箱：" + (if (n == 0) "空的" else "$n 项"), style = MaterialTheme.typography.titleSmall)
            Text(
                "点“选文件”或在别的应用里“分享 → 放进 FDS 收集箱”。可以整理成表格；也可以把语法规则和要改的代码一起放进来，再对 AI 说“按收集箱里的规则改 xxx”。",
                style = MaterialTheme.typography.bodySmall
            )
            Row {
                TextButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text("选文件") }
                if (n > 0) TextButton(onClick = onOrganize, enabled = !busy) { Text("让 AI 整理") }
            }
        }
    }
}
