package app.fds.browse

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import app.fds.tools.device.WebHop
import java.net.URL

/** 网页和手机之间的文件：网页给的存进「下载/FDS」，网页要的从手机里拿。 */
internal object PageFiles {
    /** 网页要给的一个文件。size 小于等于 0 = 网页没说多大。 */
    class Offer(val url: String, val name: String, val mime: String, val size: Long, /** 网页自己在页面里拼出来的，没有网址能下。 */ val made: Boolean = false) {
        val host get() = CageHost.of(url)
        fun sized() = if (size > 0) "（" + human(size) + "）" else "（没说多大）"
    }
    val NONE = Offer("", "", "", 0)
    fun human(n: Long) = if (n >= 1 shl 20) String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0) else if (n >= 1024) "${n / 1024} KB" else "$n 字节"
    /** 文件名是网站起的：去掉会跑到别的文件夹去的符号，太长就截短，留住后缀。 */
    fun clean(raw: String): String { val s = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.').ifEmpty { "download.bin" }
        if (s.length <= 100) return s; val dot = s.lastIndexOf('.'); return if (dot > 0 && s.length - dot <= 12) s.take(100 - (s.length - dot)) + s.substring(dot) else s.take(100) }
    fun offer(url: String, how: String?, mime: String?, size: Long): Offer? = if (!url.startsWith("https://") && !url.startsWith("http://")) null
        else Offer(url, clean(android.webkit.URLUtil.guessFileName(url, how, mime)), mime.orEmpty(), size)

    /** 网页自己拼出来的文件。from = 那个网页的网址，只用来告诉用户是谁给的。 */
    fun made(name: String, mime: String, size: Long, from: String): Offer { val m = mime.substringBefore(';').trim().lowercase()
        val n = name.ifBlank { "网页文件" }.let { n -> if (Regex("\\.[A-Za-z0-9]{1,8}$").containsMatchIn(n)) n else android.webkit.MimeTypeMap.getSingleton()?.getExtensionFromMimeType(m)?.let { "$n.$it" } ?: "$n.bin" }
        return Offer(from, clean(n), m, size, true) }
    private const val PIECE = 768 * 1024
    /** piece 一块一块要，每块 PIECE 字节，最后一块可以短。 */
    fun keep(c: Context, o: Offer, piece: (Int, Int) -> ByteArray): Pair<String, Long> {
        if (o.size > 300L shl 20) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这个文件有 ${human(o.size)}，网页自己拼出来的最多存 300 MB")
        return write(c, o) { out -> var n = 0L; var k = 0; while (n < o.size) { if (Thread.currentThread().isInterrupted) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止"); val b = piece(k++, PIECE); if (b.isEmpty()) break; out.write(b); n += b.size }
            if (n != o.size) throw ToolException(ErrorCodes.EXECUTION_FAILED, "只收到 ${human(n)}，应该有 ${human(o.size)}，没有保存"); n } }
    /** 写进「下载/FDS」：写完整了才让别的应用看见，没写完就删掉。返回真正的名字和大小。 */
    private fun write(c: Context, o: Offer, fill: (java.io.OutputStream) -> Long): Pair<String, Long> { val r = c.contentResolver
        var dest: Uri? = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, o.name); put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FDS"); put(MediaStore.Downloads.IS_PENDING, 1) }) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "手机里建不了这个文件")
        try { val at = dest!!; val total = r.openOutputStream(at)!!.use(fill); r.update(at, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            // 重名时系统会自己加编号，告诉别人真正的名字
            val name = r.query(at, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: o.name
            dest = null; return name to total } finally { dest?.let { try { r.delete(it, null, null) } catch (_: Exception) { } } } }

    /** 带着用户在内置浏览器里的登录去下载。每跳一站都重新查内网和禁令，Cookie 只给它自己的网站。返回存下来的名字和大小。 */
    fun save(c: Context, o: Offer, agent: String, from: String, stop: (String) -> String? = { null }): Pair<String, Long> {
        fun no(why: String): Nothing = throw ToolException(ErrorCodes.EXECUTION_FAILED, why)
        val con = try { WebHop.open(URL(o.url)) { h -> stop(CageHost.normal(h.url.host))?.let { throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, it) }
            h.connectTimeout = 15_000; h.readTimeout = 30_000; h.setRequestProperty("User-Agent", agent); if (CageHost.of(from) == CageHost.normal(h.url.host)) h.setRequestProperty("Referer", from)
            CookieManager.getInstance().getCookie(h.url.toString())?.let { h.setRequestProperty("Cookie", it) } } }
            catch (e: ToolException) { throw e } catch (e: Exception) { no("连不上：" + (e.message ?: e.javaClass.simpleName).take(120)) }
        try {
            if (con.responseCode !in 200..299) no("网站返回 ${con.responseCode}，没有给文件")
            if (con.contentType.orEmpty().startsWith("text/html", true) && !o.mime.startsWith("text/html", true) && !o.name.contains(".htm", true)) no("网站给的是网页，不是文件。多半要先登录，或者链接过期了，重新点一次下载")
            return write(c, o) { out -> var total = 0L; con.inputStream.use { i -> val b = ByteArray(64 * 1024); while (true) { if (Thread.currentThread().isInterrupted) no("已停止"); val n = i.read(b); if (n < 0) break; out.write(b, 0, n); total += n } }
                val want = con.contentLengthLong; if (want > 0 && con.contentEncoding == null && total != want) no("只收到 ${human(total)}，应该有 ${human(want)}，没有保存"); total }
        } catch (e: ToolException) { throw e } catch (e: Exception) { no("下载断了：" + (e.message ?: e.javaClass.simpleName).take(120)) }
        finally { con.disconnect() }
    }
}
