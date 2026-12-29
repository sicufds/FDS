package app.fds.plugin

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import app.fds.core.kernel.SelfGuard
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 打开系统的文件选择器，请用户亲手选。这期间智能体和插件都不能操作屏幕，选了什么只由用户的手决定。 */
internal object PluginPick {
    class Ask(val mime: String, val many: Boolean) { val answer = CompletableFuture<List<Uri>>(); @Volatile var shown: Activity? = null }
    @Volatile internal var ask: Ask? = null
    private const val MOST = 20

    /** 只能在后台线程调用。返回空清单 = 用户没有选。 */
    @Synchronized fun open(c: Context, mime: String, many: Boolean, into: File, stopped: () -> Boolean): List<File> {
        val a = Ask(mime, many); ask = a
        val uris = SelfGuard.during {
            try {
                c.startActivity(Intent(c, PickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); val begun = System.nanoTime(); var got: List<Uri>? = null
                while (got == null) { if (stopped()) throw IllegalStateException("已停止"); got = try { a.answer.get(200, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { null }
                    if (got == null && a.shown == null && System.nanoTime() - begun > 8_000_000_000L) throw IllegalStateException("选择文件的窗口未打开。回到 FDS 的插件页再运行一次") }
                got
            } catch (e: java.util.concurrent.ExecutionException) { throw IllegalStateException(e.cause?.message ?: "选择失败") }
            finally { ask = null; a.answer.cancel(false); a.shown?.let { s -> s.runOnUiThread { s.finish() } } }
        }
        check(uris.size <= MOST) { "一次最多选 $MOST 个" }
        return uris.mapIndexed { i, u -> val d = File(into, "$i").apply { mkdir() }; copy(c, u, d, stopped) }
    }

    private fun copy(c: Context, u: Uri, d: File, stopped: () -> Boolean): File {
        val name = try { c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } } catch (_: Exception) { null }
        val f = File(d, clean(name.orEmpty())); val most = minOf(ModelRunner.MAX_FILE, d.usableSpace - 100L * 1024 * 1024); var n = 0L; val b = ByteArray(1 shl 16)
        try { (c.contentResolver.openInputStream(u) ?: throw IllegalStateException("无法读取该文件")).use { s -> f.outputStream().use { o -> while (true) { if (stopped()) throw IllegalStateException("已停止"); val r = s.read(b); if (r < 0) break; n += r; check(n <= most) { "文件超过 1 GB，或者手机空间不足" }; o.write(b, 0, r) } } } }
        catch (e: IllegalStateException) { f.delete(); throw e } catch (_: Exception) { f.delete(); throw IllegalStateException("无法读取「${f.name}」，请从其他位置选择") }
        return f
    }
    internal fun clean(raw: String): String { val s = raw.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim().trimStart('.'); val e = s.substringAfterLast('.', "").takeIf { it.length in 1..12 }
        val stem = (if (e == null) s else s.dropLast(e.length + 1)).ifEmpty { "文件" }; var n = stem; while (n.toByteArray().size > 150) n = n.dropLast(1).trimEnd(Char::isHighSurrogate); return if (e == null) n else "$n.$e" }
}

/** 只用来打开系统的选择器，自己没有内容。 */
class PickActivity : Activity() {
    private var mine: PluginPick.Ask? = null
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved); val a = PluginPick.ask; mine = a; if (a == null) { finish(); return }; a.shown = this
        if (saved == null) try { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(a.mime).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, a.many), 1) }
            catch (_: android.content.ActivityNotFoundException) { a.answer.completeExceptionally(IllegalStateException("本机没有文件选择器")); finish() }
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val l = if (result != RESULT_OK || data == null) emptyList() else data.clipData?.let { k -> List(k.itemCount) { k.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        mine?.answer?.complete(l.filter { it?.scheme == "content" }); finish()
    }
    override fun onDestroy() { super.onDestroy(); if (isFinishing) { mine?.answer?.complete(emptyList()); overridePendingTransition(0, 0) } }
}
