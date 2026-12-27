package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.ai.Providers

private fun openLink(c: Context, url: String) {
    try {
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        android.widget.Toast.makeText(c, "打不开浏览器，请手动搜索：" + url.removePrefix("https://"), android.widget.Toast.LENGTH_LONG).show()
    }
}

/** 新手引导里用：几家常见服务商，一键打开官网。 */
@Composable
fun KeyGuideStarter() {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("还没有钥匙（API Key）？先免费的：智谱 GLM-4.7-Flash 可以免费调用，手机号注册、不用绑卡。想要更强的再换 DeepSeek 等付费的。", style = MaterialTheme.typography.bodySmall)
        for (id in listOf("zhipu", "siliconflow", "deepseek", "kimi", "qwen", "openai", "gemini", "anthropic")) {
            val l = Providers.links(id) ?: continue
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Providers.byId(id).name.substringBefore("（") + (if (id == "zhipu") "（免费）" else ""), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { openLink(context, l.site) }) { Text("注册") }
                if (l.topUp != null) TextButton(onClick = { openLink(context, l.topUp) }) { Text("充值") }
                TextButton(onClick = { openLink(context, l.keys) }) { Text("拿 Key") }
            }
        }
        Text("拿到 Key 后点下面“去设置模型”，选对应服务商并粘贴。", style = MaterialTheme.typography.bodySmall)
    }
}
