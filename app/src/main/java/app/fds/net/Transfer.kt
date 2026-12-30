package app.fds.net

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection

/** 把一个网址下到 .part 文件里：断了从断的地方接着下，不丢已经下好的部分。只管传，不管该不该下。 */
internal object Transfer {
    /** 重试也没用的：网址不对、没有权限、空间不够。下好的部分照样留着。 */
    class Fatal(message: String) : IOException(message)
    /** 用户按了暂停，或系统要求停下。 */
    class Stopped : IOException("已暂停")

    /** tag：上次那份文件的标记（ETag 或修改时间）。服务器上的文件换过时，标记对不上就从头下，不会把两份拼在一起。 */
    class State(var tag: String = "", var total: Long = 0, /** 下完会核对整个文件的校验值：没有标记也能接着下。 */ val sure: Boolean = false) {
        /** 这个网站接着下不可靠，只能整个下。 */
        internal var whole = false }

    private val RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)")

    /**
     * 下一次连接。正常返回 = 下完整了；抛 [Fatal] 以外的 IOException = 可以再试。
     * open 收到要加的请求头，返回已经跟完跳转的连接。room 返回还能写多少字节。
     */
    fun once(part: File, s: State, cap: Long, open: (Map<String, String>) -> HttpURLConnection, room: () -> Long, stop: () -> Boolean, on: (Long) -> Unit) {
        if (stop()) throw Stopped()
        val have = if (part.isFile) part.length() else 0L
        val head = HashMap<String, String>(); head["Accept-Encoding"] = "identity"
        val ask = have > 0 && !s.whole && (s.sure || s.tag.isNotEmpty())
        if (ask) { head["Range"] = "bytes=$have-"; if (s.tag.isNotEmpty()) head["If-Range"] = s.tag }
        val c = open(head)
        try {
            val code = c.responseCode
            if (code == 416 && have > 0) {
                // 正好下完了；不然就是这份半截文件和服务器上的对不上，重新开始
                if (c.getHeaderField("Content-Range")?.trim() == "bytes */$have") { s.total = have; on(have); return }
                if (!part.delete()) throw Fatal("旧的半截文件删不掉"); s.tag = ""; throw IOException("服务器文件已变更，重新下载")
            }
            if (code in setOf(400, 401, 403, 404, 405, 410, 451)) throw Fatal(if (code == 404 || code == 410) "网址里没有这个文件（$code）" else "网站拒绝下载（$code），可能需要登录，或链接已过期")
            if (code != 200 && code != 206) throw IOException("网站返回 $code")
            val length = c.contentLengthLong
            val from: Long; val total: Long
            if (code == 206) {
                val m = RANGE.matchEntire(c.getHeaderField("Content-Range").orEmpty().trim()) ?: throw IOException("网站未提供续传位置")
                if (!ask || m.groupValues[1].toLong() != have) { s.whole = true; throw IOException("网站接着下的位置不对") }
                // 不说总共多大，就没法知道有没有下全：改成整个下
                from = have; total = m.groupValues[3].toLongOrNull() ?: run { s.whole = true; throw IOException("网站未说明文件大小，重新下载") }
            } else { from = 0; total = length.coerceAtLeast(0) }
            if (total > cap || from > cap) throw Fatal("文件比预计的大，未下载")
            val need = if (total > 0) total - from else 0L
            // 从头下时先写到旁边，下得比原来多了才换掉：刚连上就断线，不会把已经下好的弄丢。空间只够放一份时才直接换
            val left = room(); if (need > left + (have - from)) throw Fatal("手机空间不足，还要 ${human(need)}")
            val to = if (from == 0L && have > 0 && need <= left) File(part.path + NEW).also { it.delete() } else part
            val oldTag = s.tag; val oldTotal = s.total
            s.tag = c.getHeaderField("ETag")?.takeIf { it.startsWith("\"") } ?: c.getHeaderField("Last-Modified").orEmpty(); s.total = total
            var done = from; on(done)
            try { RandomAccessFile(to, "rw").use { out -> out.setLength(from); out.seek(from)
                val b = ByteArray(128 * 1024)
                c.inputStream.use { i -> while (true) { if (stop()) throw Stopped(); val n = i.read(b); if (n < 0) break
                    if (done + n > cap) throw Fatal("文件比预计的大，未下载")
                    out.write(b, 0, n); done += n; on(done) } } }
                if (total > 0 && done != total) throw IOException("连接中断")
            } catch (e: Throwable) {
                if (to != part) { if (to.length() > have && to.renameTo(part)) { } else { to.delete(); s.tag = oldTag; s.total = oldTotal } }
                throw e
            }
            if (to != part && !to.renameTo(part)) { to.delete(); throw Fatal("保存失败") }
            s.total = done
        } finally { c.disconnect() }
    }

    /** 重新下的那份先放这里。 */
    const val NEW = ".new"

    fun human(n: Long): String = when { n >= 1L shl 30 -> String.format(java.util.Locale.US, "%.2f GB", n / 1073741824.0); n >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0); n >= 1024 -> "${n / 1024} KB"; else -> "$n 字节" }
}
