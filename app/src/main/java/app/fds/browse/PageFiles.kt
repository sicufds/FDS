package app.fds.browse

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException

/** 网页和手机之间的文件：网页给的存进「下载/FDS」，网页要的从手机里拿。 */
internal object PageFiles {
    /** 网页要给的一个文件。size 小于等于 0 = 网页没说多大。 */
    class Offer(val url: String, val name: String, val mime: String, val size: Long, /** 网页自己在页面里拼出来的，没有网址能下。 */ val made: Boolean = false) {
        val host get() = CageHost.of(url)
        fun sized() = if (size > 0) "（" + human(size) + "）" else "（大小未知）"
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
        if (o.size > 300L shl 20) throw ToolException(ErrorCodes.EXECUTION_FAILED, "该文件大小为 ${human(o.size)}，网页生成的文件最大支持 300 MB")
        return write(c, o) { out -> var n = 0L; var k = 0; while (n < o.size) { if (Thread.currentThread().isInterrupted) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止"); val b = piece(k++, PIECE); if (b.isEmpty()) break; out.write(b); n += b.size }
            if (n != o.size) throw ToolException(ErrorCodes.EXECUTION_FAILED, "只收到 ${human(n)}，应该有 ${human(o.size)}，未保存"); n } }
    /** 写进「下载/FDS」：写完整了才让别的应用看见，没写完就删掉。返回真正的名字和大小。 */
    private fun write(c: Context, o: Offer, fill: (java.io.OutputStream) -> Long): Pair<String, Long> { val r = c.contentResolver
        var dest: Uri? = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, o.name); put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FDS"); put(MediaStore.Downloads.IS_PENDING, 1) }) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法在手机中创建该文件")
        try { val at = dest!!; val total = r.openOutputStream(at)!!.use(fill); r.update(at, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            // 重名时系统会自己加编号，告诉别人真正的名字
            val name = r.query(at, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: o.name
            dest = null; return name to total } finally { dest?.let { try { r.delete(it, null, null) } catch (_: Exception) { } } } }

    /** 交给后台下载的一件。登录状态到时候现取，不写进记录。 */
    fun job(o: Offer, agent: String, from: String, banned: Set<String>, strict: Boolean) = app.fds.net.Downloads.Item("page-" + app.fds.net.Downloads.key(o.url + "\n" + o.name), o.name, listOf(o.url), app.fds.net.Downloads.Kind.PHONE, o.name, agent = agent.ifEmpty { "Mozilla/5.0" }, from = from, banned = banned, strict = strict)
}
