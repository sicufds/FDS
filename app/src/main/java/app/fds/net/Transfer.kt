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
    class State(var tag: String = "", var total: Long = 0)

    private val RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)")

    /**
     * 下一次连接。正常返回 = 下完整了；抛 [Fatal] 以外的 IOException = 可以再试。
     * open 收到要加的请求头，返回已经跟完跳转的连接。room 返回还能写多少字节。
     */
    fun once(part: File, s: State, cap: Long, open: (Map<String, String>) -> HttpURLConnection, room: () -> Long, stop: () -> Boolean, on: (Long) -> Unit) {
        if (stop()) throw Stopped()
        val have = if (part.isFile) part.length() else 0L
        val head = HashMap<String, String>(); head["Accept-Encoding"] = "identity"
        if (have > 0) { head["Range"] = "bytes=$have-"; if (s.tag.isNotEmpty()) head["If-Range"] = s.tag }
        val c = open(head)
        try {
            val code = c.responseCode
            if (code == 416 && have > 0) {
                // 正好下完了；不然就是这份半截文件和服务器上的对不上，重新开始
                if (c.getHeaderField("Content-Range")?.trim() == "bytes */$have") { s.total = have; on(have); return }
                if (!part.delete()) throw Fatal("旧的半截文件删不掉"); s.tag = ""; throw IOException("服务器上的文件换过了，从头下")
            }
            if (code in setOf(400, 401, 403, 404, 405, 410, 451)) throw Fatal(if (code == 404 || code == 410) "网址里没有这个文件（$code）" else "网站不给下载（$code），可能要登录，或者链接过期了")
            if (code != 200 && code != 206) throw IOException("网站返回 $code")
            val length = c.contentLengthLong
            val from: Long; val total: Long
            if (code == 206) {
                val m = RANGE.matchEntire(c.getHeaderField("Content-Range").orEmpty().trim()) ?: throw IOException("网站接着下的位置没有写明")
                if (m.groupValues[1].toLong() != have) throw IOException("网站接着下的位置不对")
                from = have; total = m.groupValues[3].toLongOrNull() ?: if (length >= 0) have + length else 0L
            } else { from = 0; total = length.coerceAtLeast(0) }
            if (total > cap || from > cap) throw Fatal("文件比预计的大，没有下载")
            val need = if (total > 0) total - from else 0L
            // 从头下时，旧的半截会被换掉，那部分空间能用
            if (need > room() + (have - from)) throw Fatal("手机空间不够，还要 ${human(need)}")
            s.tag = c.getHeaderField("ETag")?.takeIf { it.startsWith("\"") } ?: c.getHeaderField("Last-Modified").orEmpty(); s.total = total
            var done = from; on(done)
            RandomAccessFile(part, "rw").use { out -> out.setLength(from); out.seek(from)
                val b = ByteArray(128 * 1024)
                c.inputStream.use { i -> while (true) { if (stop()) throw Stopped(); val n = i.read(b); if (n < 0) break
                    if (done + n > cap) throw Fatal("文件比预计的大，没有下载")
                    out.write(b, 0, n); done += n; on(done) } } }
            if (total > 0 && done != total) throw IOException("连接断了")
            s.total = done
        } finally { c.disconnect() }
    }

    fun human(n: Long): String = when { n >= 1L shl 30 -> String.format(java.util.Locale.US, "%.2f GB", n / 1073741824.0); n >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0); n >= 1024 -> "${n / 1024} KB"; else -> "$n 字节" }
}
