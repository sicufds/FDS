package app.fds

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.viewinterop.AndroidView
import app.fds.tools.device.WebTools
import java.io.File

/** The little tools the AI made for the user. They run in a sandboxed page with no network. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebToolsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var files by remember { mutableStateOf(WebTools.list(context)) }
    var open by remember { mutableStateOf<File?>(null) }

    val current = open
    if (current != null) {
        Column(modifier = Modifier.systemBarsPadding().fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Button(onClick = { open = null }) { Text("返回列表") }
                Text(current.nameWithoutExtension, modifier = Modifier.padding(top = 12.dp))
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.blockNetworkLoads = true
                        // 1.9.30：给每个小工具一个固定的「地址」，它存在 localStorage 里的东西（记账、计时器进度）退出再进来还在
                        // （以前地址是空的，每次打开都是新的，进度全丢）
                        val origin = "https://tool-" + Integer.toHexString(current.name.hashCode()) + ".fds.local/"
                        loadDataWithBaseURL(origin, current.readText(), "text/html", "utf-8", null)
                    }
                }
            )
        }
        return
    }

    Column(
        modifier = Modifier.systemBarsPadding().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("我的小工具", style = MaterialTheme.typography.headlineSmall)
        Button(onClick = onBack) { Text("返回") }
        Text(
            "对 AI 说「帮我做一个倒计时/记账/计算器小工具」，做好后会出现在这里。小工具只在 FDS 里运行，不能联网，也不能访问手机功能。",
            style = MaterialTheme.typography.bodySmall
        )
        if (files.isEmpty()) Text("（还没有）")
        for (f in files) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { open = f }) { Text(f.nameWithoutExtension) }
                TextButton(onClick = {
                    f.delete()
                    files = WebTools.list(context)
                }) { Text("删除") }
            }
        }
    }
}
