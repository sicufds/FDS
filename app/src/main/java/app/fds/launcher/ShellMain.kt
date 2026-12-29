package app.fds.launcher

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 两边说话的格式。只在本机回环上。 */
internal object ShellWire {
    /** 2：能单独开一块屏幕。3：能读触摸屏。4：触摸屏认得 Type A。装了新版而服务还是旧的，对不上就要重新启动一次。 */
    const val VERSION = 4
    const val PROOF = "fds_launcher_proof"
    const val STOP = -1
    const val OPEN = -2
    const val FRAME = -3
    const val CLOSE = -4
    const val TOUCH = -5
    const val MAX_FRAME = 8 shl 20
    fun mac(key: ByteArray, who: String, a: ByteArray, b: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); update(who.toByteArray()); update(a); update(b); doFinal() }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun nonce() = ByteArray(32).also { SecureRandom().nextBytes(it) }
    fun put(o: DataOutputStream, b: ByteArray) { o.writeInt(b.size); o.write(b) }
    fun get(i: DataInputStream, max: Int): ByteArray { val n = i.readInt(); if (n !in 0..max) throw java.io.IOException("长度不对"); return ByteArray(n).also(i::readFully) }
}

/**
 * 以系统 shell 身份运行的服务（app_process 直接启动，不在 FDS 的进程里）。
 * 它不监听端口，只去连 FDS；先让 FDS 证明自己有口令，再证明自己。断开以后隔一会儿再连，见 [again]。
 * 执行什么由 FDS 决定，这里不判断权限，也不接受别人的命令。
 */
internal object ShellMain {
    /** STOP：FDS 让它停。MET：连上过，后来断了。MISSED：没连上。 */
    enum class Once { STOP, MET, MISSED }

    /**
     * 断开以后隔多久再连，gone 是断开了多久；空 = 不等了。
     * FDS 半夜被系统关掉、早上才打开很常见，所以会一直等；FDS 更新或卸载了（installed 为假）只等半小时，免得留下没人管的服务。
     */
    fun again(gone: Long, installed: Boolean): Long? = when {
        gone < 60_000 -> 2_000
        gone < 30 * 60_000 -> 15_000
        installed && gone < 3 * 86_400_000L -> 30_000
        else -> null
    }

    /** 时间从断开那一刻算起，不是从上一次有命令算起：连着但闲了一夜，断开后也要照样去连。 */
    fun keep(now: () -> Long, sleep: (Long) -> Unit, installed: () -> Boolean, once: () -> Once) {
        var last = now()
        while (true) {
            when (once()) { Once.STOP -> return; Once.MET -> last = now(); Once.MISSED -> {} }
            sleep(again(now() - last, installed()) ?: return)
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        val port = args[0].toInt(); val key = java.util.Base64.getDecoder().decode(System.getenv("FDS_T") ?: return)
        val apk = java.io.File(System.getenv("CLASSPATH").orEmpty())
        keep(::now, Thread::sleep, apk::exists) {
            var met = false
            val asked = try { Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { serve(it, key) { met = true } } } catch (_: Exception) { false } finally { ShellScreens.closeAll() }
            if (asked) Once.STOP else if (met) Once.MET else Once.MISSED
        }
        System.exit(0)
    }
    private fun now() = System.nanoTime() / 1_000_000

    /** 互相核对身份。对不上返回空。 */
    private fun shake(s: Socket, key: ByteArray, hello: Int): Pair<DataInputStream, DataOutputStream>? {
        s.soTimeout = 5_000; s.tcpNoDelay = true
        val i = DataInputStream(s.inputStream.buffered()); val o = DataOutputStream(s.outputStream.buffered())
        val mine = ShellWire.nonce(); o.writeInt(hello); o.write(mine); o.flush()
        val theirs = ByteArray(32).also(i::readFully); val proof = ByteArray(32).also(i::readFully)
        if (!MessageDigest.isEqual(proof, ShellWire.mac(key, "app", mine, theirs))) return null
        // 只有系统 shell 能写这一项：FDS 读到它，才相信对面真的是 shell，不是冒充的应用
        exec("settings put global ${ShellWire.PROOF} " + ShellWire.hex(ShellWire.mac(key, "service", mine, theirs)), 5_000)
        o.writeInt(android.os.Process.myUid()); o.flush()
        i.readInt(); exec("settings delete global ${ShellWire.PROOF}", 5_000)
        s.soTimeout = 0; return i to o
    }

    @Volatile private var touch: Socket? = null
    /** 触摸单独走一条连接：它要一直有消息来往，不能等别的命令做完。 */
    private fun touch(port: Int, key: ByteArray) { try { touch?.close() } catch (_: Exception) { }
        Thread({ try { Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { s -> touch = s; shake(s, key, TouchWire.HELLO)?.let { (i, o) -> ShellTouch(i, o).serve() } } } catch (_: Exception) { } }, "fds-touch").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() } }

    /** 返回 true：FDS 让它停。 */
    private fun serve(s: Socket, key: ByteArray, met: () -> Unit): Boolean {
        val (i, o) = shake(s, key, ShellWire.VERSION) ?: return false
        met()
        while (true) {
            val limit = i.readInt(); if (limit == ShellWire.STOP) return true
            if (limit == ShellWire.TOUCH) { touch(s.port, key); met(); continue }
            if (limit <= ShellWire.OPEN) { screen(limit, i, o); o.flush(); met(); continue }
            val command = String(ShellWire.get(i, 65_536))
            val (code, out) = ShellGuard.refuse(command, true)?.let { 126 to it.toByteArray() } ?: exec(command, limit.toLong())
            o.writeInt(code); ShellWire.put(o, out); o.flush(); met()
        }
    }

    /** 回答的第一个数：屏幕编号、1 有画面、0 没有；负数是没成功，后面跟原因。 */
    private fun screen(what: Int, i: DataInputStream, o: DataOutputStream) {
        val a = IntArray(when (what) { ShellWire.OPEN -> 3; ShellWire.FRAME -> 2; ShellWire.CLOSE -> 1; else -> throw java.io.IOException("不认识") }) { i.readInt() }
        val (n, out) = try { when (what) {
            ShellWire.OPEN -> ShellScreens.open(a[0], a[1], a[2]) to ByteArray(0)
            ShellWire.FRAME -> ShellScreens.frame(a[0], a[1])?.takeIf { it.size <= ShellWire.MAX_FRAME }?.let { 1 to it } ?: (0 to ByteArray(0))
            else -> { ShellScreens.close(a[0]); 0 to ByteArray(0) }
        } } catch (e: Throwable) { val t = generateSequence(e) { it.cause }.last(); -1 to (t.javaClass.simpleName + " " + t.message).take(300).toByteArray() }
        o.writeInt(n); ShellWire.put(o, out)
    }

    private fun exec(command: String, limitMs: Long): Pair<Int, ByteArray> = try {
        val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start(); p.outputStream.close()
        val out = java.io.ByteArrayOutputStream()
        val reader = Thread { try { val b = ByteArray(8192); while (true) { val n = p.inputStream.read(b); if (n < 0) break; synchronized(out) { if (out.size() < MAX) out.write(b, 0, minOf(n, MAX - out.size())) } } } catch (_: Exception) { } }.apply { start() }
        val ended = p.waitFor(limitMs, TimeUnit.MILLISECONDS); if (!ended) p.destroyForcibly()
        reader.join(1_000); (if (ended) p.exitValue() else 124) to synchronized(out) { out.toByteArray() }
    } catch (e: Exception) { 127 to e.message.orEmpty().toByteArray() }
    const val MAX = 262_144
}
