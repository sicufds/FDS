package app.fds.net

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

class TransferTest {
    private val body = ByteArray(700_000) { (it * 7 + it / 251).toByte() }
    /** 服务器这次的脾气。 */
    private var ranges = true; private var tag = "\"v1\""; private var cut = Int.MAX_VALUE; private var fail = 0; private var data = body
    private val asked = ArrayList<String?>()
    private val web = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val dir = java.nio.file.Files.createTempDirectory("dl").toFile(); private val part = File(dir, "a.part")
    @Before fun up() { Thread { while (!web.isClosed) try { web.accept().use(::serve) } catch (_: IOException) { } }.apply { isDaemon = true; start() } }
    @After fun down() { web.close(); dir.deleteRecursively() }
    private fun serve(x: Socket) {
        val head = HashMap<String, String>(); val i = x.getInputStream().bufferedReader(); i.readLine(); while (true) { val l = i.readLine() ?: break; if (l.isEmpty()) break; head[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
        val r = head["range"]; asked.add(r); val o = x.getOutputStream(); val whole = data
        fun say(code: Int, size: Int, more: String = "") = o.write("HTTP/1.1 $code x\r\nConnection: close\r\nETag: $tag\r\nContent-Length: $size\r\n$more\r\n".toByteArray())
        if (fail != 0) return say(fail, 0)
        val from = if (ranges && r != null && head["if-range"].let { it == null || it == tag }) r.removePrefix("bytes=").removeSuffix("-").toInt() else 0
        if (from >= whole.size) return say(416, 0, "Content-Range: bytes */${whole.size}\r\n")
        say(if (from > 0) 206 else 200, whole.size - from, if (from > 0) "Content-Range: bytes $from-${whole.size - 1}/${whole.size}\r\n" else ""); o.write(whole, from, minOf(cut, whole.size - from)); o.flush() }
    private val s = Transfer.State(); private var seen = 0L
    private fun go(cap: Long = 1L shl 30, room: Long = 1L shl 30, stop: () -> Boolean = { false }) = Transfer.once(part, s, cap, { h -> (URL("http://127.0.0.1:${web.localPort}/f").openConnection() as HttpURLConnection).also { c -> h.forEach(c::setRequestProperty) } }, { room }, stop) { seen = it }

    @Test fun picksUpWhereItBroke() { cut = 300_000; assertThrows(IOException::class.java) { go() }; val had = part.length(); assertTrue("$had", had in 1..300_000); assertEquals(body.size.toLong(), s.total)
        cut = Int.MAX_VALUE; go(); assertArrayEquals(body, part.readBytes()); assertEquals(listOf(null, "bytes=$had-"), asked); assertEquals(body.size.toLong(), seen)
        go(); assertEquals("已经下完的再来一次也不重下", body.size.toLong(), part.length()) }

    @Test fun pausingKeepsWhatIsThere() { assertThrows(Transfer.Stopped::class.java) { go(stop = { seen > 200_000 }) }; val had = part.length(); assertTrue(had > 200_000); go(); assertEquals("bytes=$had-", asked.last()); assertArrayEquals(body, part.readBytes()) }

    /** 服务器上的文件换过，或者不支持接着下：从头来，绝不把两份拼在一起。 */
    @Test fun neverGluesTwoFilesTogether() { cut = 300_000; runCatching { go() }; cut = Int.MAX_VALUE; tag = "\"v2\""; data = body.reversedArray(); go(); assertArrayEquals(data, part.readBytes())
        part.writeBytes(ByteArray(5000)); ranges = false; go(); assertArrayEquals(data, part.readBytes())
        ranges = true; part.writeBytes(ByteArray(data.size + 9)); assertThrows(IOException::class.java) { go() }; assertFalse(part.exists()); go(); assertArrayEquals(data, part.readBytes()) }

    /** 网站不给版本标记：没法知道文件换没换过，不能接着下。断线时已经下好的也不能丢。 */
    @Test fun withoutAVersionItNeverContinues() { tag = ""; cut = 300_000; runCatching { go() }; val had = part.readBytes(); assertTrue(had.isNotEmpty()); assertEquals("", s.tag)
        data = body.reversedArray(); cut = 100; assertThrows(IOException::class.java) { go() }; assertNull(asked.last()); assertArrayEquals(had, part.readBytes()); assertEquals(1, dir.list()!!.size)
        cut = Int.MAX_VALUE; go(); assertNull(asked.last()); assertArrayEquals(data, part.readBytes())
        // 下完会核对校验值的，照样可以接着下
        part.writeBytes(data.copyOf(5000)); Transfer.once(part, Transfer.State(sure = true), 1L shl 30, { h -> (URL("http://127.0.0.1:${web.localPort}/f").openConnection() as HttpURLConnection).also { c -> h.forEach(c::setRequestProperty) } }, { 1L shl 30 }, { false }) { }
        assertEquals("bytes=5000-", asked.last()); assertArrayEquals(data, part.readBytes()) }

    @Test fun whatRetryingCannotFix() { cut = 300_000; runCatching { go() }; cut = Int.MAX_VALUE; val had = part.length()
        for (code in listOf(403, 404)) { fail = code; assertThrows("$code", Transfer.Fatal::class.java) { go() } }; fail = 503; assertFalse(assertThrows(IOException::class.java) { go() } is Transfer.Fatal); fail = 0
        assertTrue("空间" in assertThrows(Transfer.Fatal::class.java) { go(room = 1000) }.message!!); assertThrows(Transfer.Fatal::class.java) { go(cap = 1000) }
        assertEquals("出错也不丢已经下好的", had, part.length()); go(); assertArrayEquals(body, part.readBytes()) }

    @Test fun theListSurvivesARestart() { val i = Downloads.Item("web-1", "图 \"一\".zip", listOf("https://a.b/c"), Downloads.Kind.PHONE, "图.zip", "ab", 99, "UA", "https://a.b/", setOf("x.y"), true, Downloads.Phase.PAUSED, 5, 10, "\"v\"", "说明", "存.zip", 7)
        assertEquals(listOf(i), Downloads.decode(Downloads.encode(listOf(i)))); assertEquals(50, i.percent); assertTrue(Downloads.decode(null).isEmpty() && Downloads.decode("坏的").isEmpty()); assertEquals(1, Downloads.decode(Downloads.encode(listOf(i)).dropLast(1) + ",{\"id\":\"z\"}]").size)
        assertEquals("1.5 MB", Transfer.human(1_572_864)) }
}
