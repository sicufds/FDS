package app.fds

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.widget.ImageView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.fds.core.isolation.PyBox
import app.fds.tools.device.FdsScript
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.*
import org.json.JSONObject

/**
 * 「仅对话」也能用的 Python。每次在全新的空文件夹里跑，跑完就删：没有手机文件，没有工作区，不能联网，没有 fds 接口。
 * 它不经过工具清单和 Core，也不需要：里面没有任何能碰到手机的东西。做出来的文件由 FDS 收下，只显示给用户。
 */
object ChatBox {
    const val NAME = "run_python"
    /** 一次回答里最多跑几次，够改几回错。 */
    const val RUNS = 6
    private const val LIMIT_MS = 60_000L
    private const val MAX_FILES = 8
    private const val MAX_BYTES = 20L * 1024 * 1024
    private const val KEEP = 60

    class Out(val ok: Boolean, val text: String, /** 收下的文件，相对 [home]。 */ val files: List<String> = emptyList())
    fun interface Runner { fun run(code: String, stopped: () -> Boolean): Out }

    val ready: Boolean get() = PyBox.maybe
    fun home(c: Context) = File(c.applicationContext.filesDir, "chatbox")

    val TOOL: JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", NAME)
            put("description", "在隔离环境里运行一段 Python，返回 print 的内容。每次都是全新的空文件夹，上次的变量和文件都不在。不能联网，读不到手机里的文件。" +
                "标准库都有，另有 pillow、openpyxl、pypdf。存在当前文件夹里的文件（图片、gif、表格、文本）会直接显示给用户。")
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("code", buildJsonObject { put("type", "string"); put("description", "完整的 Python 代码") }) })
                put("required", buildJsonArray { add("code") })
            })
        })
    }

    fun run(c: Context, code: String, stopped: () -> Boolean): Out {
        if (code.isBlank()) return Out(false, "没有运行：code 是空的")
        if (code.length > 60_000) return Out(false, "没有运行：代码太长（超过 6 万字）")
        if (FdsScript.uses(code)) return Out(false, "没有运行：现在是「仅对话」，代码里不能用 import fds 操作手机。只写普通 Python，或者告诉用户要先调整权限")
        val box = File(c.applicationContext.cacheDir, "chatbox/" + UUID.randomUUID()); val main = "_run.py"
        try {
            check(box.mkdirs()); File(box, main).writeText(code)
            val r = try { PyBox.run(c, box, main, LIMIT_MS, stopped) { null } } catch (_: PyBox.Unsupported) {
                return Out(false, "没有运行：这台手机的系统组件「Android System WebView」太旧，更新以后才能跑代码。告诉用户这一点") }
            val (files, left) = if (r.optBoolean("ok")) keep(box, main, home(c)) else emptyList<String>() to emptyList()
            return Out(r.optBoolean("ok"), words(r, files, left), files)
        } catch (e: Exception) { return Out(false, "没有运行成：" + (e.message ?: e.javaClass.simpleName).take(200)) }
        finally { box.deleteRecursively() }
    }

    internal fun words(r: JSONObject, files: List<String>, left: List<String>): String {
        val out = r.optString("output").trim().let { if (it.length <= 4000) it else it.take(1500) + "\n…（中间省略）…\n" + it.takeLast(2500) }
        val sb = StringBuilder(if (r.optBoolean("ok")) "运行成功。" else "运行出错：" + r.optString("error").take(1500) + listOf(r.optString("where"), r.optString("source_line")).filter { it.isNotBlank() }.joinToString("：").let { if (it.isEmpty()) "" else "\n在 $it" })
        if (out.isNotEmpty()) sb.append("\n输出：\n").append(out)
        if (files.isNotEmpty()) sb.append("\n这些文件会直接显示在你的回答下面：").append(files.joinToString("、") { it.substringAfter('/') }).append("。不要写路径，也不用教用户怎么打开。")
        if (left.isNotEmpty()) sb.append("\n没有收下（最多 $MAX_FILES 个，每个 20 MB 以内）：").append(left.take(10).joinToString("、"))
        if (r.optBoolean("ok") && out.isEmpty() && files.isEmpty() && left.isEmpty()) sb.append("没有输出，也没有存文件：要看结果就用 print，或者存成文件。")
        return sb.toString()
    }

    /** 把做出来的文件收进 to。返回（收下的，没收下的）。 */
    internal fun keep(box: File, main: String, to: File): Pair<List<String>, List<String>> {
        val base = box.canonicalFile
        val all = box.walkTopDown().filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalPath.startsWith(base.path + "/") }
            .filter { it.name != main && "__pycache__" !in it.path && it.length() > 0 }.sortedBy { it.path }.toList()
        if (all.isEmpty()) return emptyList<String>() to emptyList()
        val id = UUID.randomUUID().toString().take(8); val got = ArrayList<String>(); val left = ArrayList<String>(); val used = HashSet<String>()
        for (f in all) {
            if (got.size >= MAX_FILES || f.length() > MAX_BYTES) { left.add(f.name); continue }
            val dir = File(to, id).apply { mkdirs() }; val ext = f.extension.filter { it.isLetterOrDigit() }.take(8).let { if (it.isEmpty()) "" else ".$it" }
            val stem = f.nameWithoutExtension.map { if (it.isLetterOrDigit() || it in "-_") it else '_' }.joinToString("").take(40).ifEmpty { "file" }
            var name = stem + ext; var n = 2; while (!used.add(name)) name = stem + "_" + n++ + ext
            f.copyTo(File(dir, name)); got.add("$id/$name")
        }
        // 只留最近的，旧的自动清掉
        to.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.lastModified() }.drop(KEEP).forEach { it.deleteRecursively() }
        return got to left
    }

    // ---- 回答里的记号 ----
    private val MARK = Regex("\\n?〔成品 ([0-9a-f]{8}/[\\p{L}\\p{N}._-]{1,60})〕")
    fun mark(files: Collection<String>) = files.joinToString("") { "\n〔成品 $it〕" }
    /** 拆成（文字，文件）。 */
    fun split(answer: String): Pair<String, List<String>> = if ("〔成品 " !in answer) answer to emptyList() else MARK.replace(answer, "") to MARK.findAll(answer).map { it.groupValues[1] }.filter { ".." !in it }.toList()
}

/** 智能体用 Python 做出来的图片、动画和文件，直接显示在回答下面。 */
@Composable
internal fun ChatFiles(files: List<String>) {
    val c = LocalContext.current; val sk = LocalSkin.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (rel in files) {
            val f = remember(rel) { File(ChatBox.home(c), rel) }; var msg by remember(rel) { mutableStateOf("") }
            if (!f.isFile) { Text(rel.substringAfter('/') + "（已经清理）", style = Type.small, color = Color(sk.muted)); continue }
            val picture = f.extension.lowercase() in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                if (picture) {
                    val d by produceState<android.graphics.drawable.Drawable?>(null, rel) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { ImageDecoder.decodeDrawable(ImageDecoder.createSource(f)) { x, info, _ ->
                            val m = maxOf(info.size.width, info.size.height); if (m > 1440) x.setTargetSampleSize((m + 1439) / 1440) } } catch (_: Throwable) { null } }
                    }
                    d?.let { pic ->
                        val w = pic.intrinsicWidth.coerceAtLeast(1); val h = pic.intrinsicHeight.coerceAtLeast(1)
                        AndroidView(factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = f.name } },
                            update = { if (it.drawable !== pic) { it.setImageDrawable(pic); (pic as? AnimatedImageDrawable)?.start() } }, onRelease = { (pic as? AnimatedImageDrawable)?.stop() },
                            modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).aspectRatio(w.toFloat() / h, matchHeightConstraintsFirst = h > w * 3 / 2))
                    }
                }
                Text(f.name, style = Type.small, color = Color(sk.muted), modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallAction("存到下载") { msg = TaskOutputs.saveToDownloads(c, f) }
                    SmallAction("分享") { msg = TaskOutputs.share(c, f) ?: "" }
                    if (!picture) SmallAction("打开") { msg = TaskOutputs.open(c, f) ?: "" }
                }
                if (msg.isNotEmpty()) Text(msg, style = Type.small, color = Color(sk.muted))
            }
        }
    }
}
