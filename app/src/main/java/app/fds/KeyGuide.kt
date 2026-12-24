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

/** 一步步教你拿到某家服务商的 API Key：注册 → 充值 → 创建 Key → 复制 → 回来粘贴。 */
@Composable
fun KeyGuide(providerId: String) {
    val context = LocalContext.current
    val p = Providers.byId(providerId)
    val l = Providers.links(providerId)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("还没有 " + p.name + " 的 API Key？照下面做：", style = MaterialTheme.typography.titleSmall)
        if (l == null) {
            Text("到你使用的服务商官网注册、充值、创建 API Key，复制后粘贴到下面。", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text(l.tip, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { openLink(context, l.site) }) { Text("① 打开官网注册") }
            if (l.topUp != null) TextButton(onClick = { openLink(context, l.topUp) }) { Text("② 充值") }
            TextButton(onClick = { openLink(context, l.keys) }) { Text(if (l.topUp != null) "③ 创建 Key" else "② 创建 Key") }
        }
        Text(
            "创建后会显示一串以 sk- 之类开头的 Key，只显示一次：长按复制，回到 FDS 粘贴并保存。Key 就像银行卡密码，不要发给别人；FDS 只加密保存在这部手机上。",
            style = MaterialTheme.typography.bodySmall
        )
        Text("官网页面可能改版，找不到入口就在官网里找“API Key / 密钥”。", style = MaterialTheme.typography.bodySmall)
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
