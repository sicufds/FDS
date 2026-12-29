package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** 1.9.14 编程环境扩展：用户自己选着装。 */
object ExtPacks {
    class Pack(val id: String, val name: String, val desc: String, val size: String, val pip: List<String> = emptyList())

    val ALL = listOf(
        Pack("check", "代码检查包", "交付前检查 Python、JS、Kotlin、Lua、HTML、CSS 的常见错误：括号引号不匹配、缺少冒号、标签未闭合。", "不占用空间"),
        Pack("pyplus", "Python 扩展包", "增加常用库：网页解析（bs4）、表格输出（tabulate）、日期计算（dateutil）、Markdown 转网页。", "约 2 MB",
            listOf("beautifulsoup4", "soupsieve", "typing_extensions", "tabulate", "python-dateutil", "six", "markdown"))
    )

    private fun prefs(c: Context) = c.getSharedPreferences("ext_packs", Context.MODE_PRIVATE)
    fun installed(c: Context, id: String) = prefs(c).getBoolean(id, false)
    fun pylib(c: Context) = File(c.filesDir, "pylib")

    /** 从 PyPI 下纯 Python 的 wheel（py3-none-any），解压到 files/pylib。 */
    fun install(c: Context, p: Pack, progress: (String) -> Unit) {
        if (p.pip.isNotEmpty()) {
            val dir = pylib(c).apply { mkdirs() }
            for ((i, name) in p.pip.withIndex()) {
                progress("下载 ${i + 1}/${p.pip.size}：$name")
                val meta = Json.parseToJsonElement(get("https://pypi.org/pypi/$name/json").toString(Charsets.UTF_8)).jsonObject
                val url = wheelUrl(meta) ?: throw IllegalStateException("$name 没有纯 Python 版本")
                unzip(get(url), dir)
            }
        }
        prefs(c).edit().putBoolean(p.id, true).apply()
    }

    fun remove(c: Context, p: Pack) {
        if (p.pip.isNotEmpty()) pylib(c).deleteRecursively()
        prefs(c).edit().putBoolean(p.id, false).apply()
    }

    fun wheelUrl(meta: JsonObject): String? = try {
        meta["urls"]!!.jsonArray.map { it.jsonObject }.firstOrNull {
            val f = it["filename"]!!.jsonPrimitive.content
            f.endsWith(".whl") && (f.contains("py3-none-any") || f.contains("py2.py3-none-any"))
        }?.get("url")?.jsonPrimitive?.content
    } catch (e: Exception) { null }

    private fun get(u: String): ByteArray {
        val h = URL(u).openConnection() as HttpURLConnection
        h.connectTimeout = 15000; h.readTimeout = 30000
        try {
            if (h.responseCode != 200) throw IllegalStateException("网络返回 " + h.responseCode)
            return h.inputStream.use { it.readBytes() }
        } finally { h.disconnect() }
    }

    private fun unzip(bytes: ByteArray, dir: File) {
        val root = dir.canonicalPath + File.separator
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val out = File(dir, e.name)
                if (!out.canonicalPath.startsWith(root)) continue
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); out.outputStream().use { z.copyTo(it) } }
            }
        }
    }
}

@Composable
fun ExtPacksPanel() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("编程环境", style = MaterialTheme.typography.titleMedium)
        Text("按需安装，安装后 AI 编写代码时自动使用。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (p in ExtPacks.ALL) {
            val on = remember(tick) { ExtPacks.installed(c, p.id) }
            Column(Modifier.fillMaxWidth()) {
                Text(p.name + (if (on) "  ✓ 已安装" else "") + "  · " + p.size, style = MaterialTheme.typography.titleSmall)
                Text(p.desc, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (busy == p.id) Text(msg, style = MaterialTheme.typography.labelSmall)
                    else if (on) TextButton(onClick = { ExtPacks.remove(c, p); tick++ }) { Text("卸载") }
                    else OutlinedButton(enabled = busy.isEmpty(), onClick = {
                        busy = p.id; msg = "准备中…"
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                try { ExtPacks.install(c, p) { s -> msg = s }; "" } catch (e: Throwable) { e.message ?: "安装失败" }
                            }
                            busy = ""; tick++
                            msg = if (r.isEmpty()) "" else "安装失败：$r（请检查网络后重试）"
                        }
                    }) { Text("安装") }
                }
            }
        }
        if (msg.isNotEmpty() && busy.isEmpty()) Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Text("网页预览、JavaScript 和 Lua 已内置，无需安装。安卓应用请通过「GitHub → 无电脑构建应用」制作。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
