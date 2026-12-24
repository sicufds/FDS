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
    const val VERSION = 1
    const val PROOF = "fds_launcher_proof"
    const val STOP = -1
    fun mac(key: ByteArray, who: String, a: ByteArray, b: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); update(who.toByteArray()); update(a); update(b); doFinal() }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun nonce() = ByteArray(32).also { SecureRandom().nextBytes(it) }
    fun put(o: DataOutputStream, b: ByteArray) { o.writeInt(b.size); o.write(b) }
    fun get(i: DataInputStream, max: Int): ByteArray { val n = i.readInt(); if (n !in 0..max) throw java.io.IOException("长度不对"); return ByteArray(n).also(i::readFully) }
}

/**
 * 以系统 shell 身份运行的服务（app_process 直接启动，不在 FDS 的进程里）。
 * 它不监听端口，只去连 FDS；先让 FDS 证明自己有口令，再证明自己。FDS 不在时隔一会儿再连，半小时连不上就退出。
 * 执行什么由 FDS 决定，这里不判断权限，也不接受别人的命令。
 */
internal object ShellMain {
    private const val GIVE_UP = 30 * 60_000L

    @JvmStatic fun main(args: Array<String>) {
        val port = args[0].toInt(); val key = java.util.Base64.getDecoder().decode(System.getenv("FDS_T") ?: return)
        var last = now()
        while (now() - last < GIVE_UP) {
            val asked = try { Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { serve(it, key) { last = now() } } } catch (_: Exception) { false }
            if (asked) break
            Thread.sleep(if (now() - last < 60_000) 2_000 else 15_000)
        }
        System.exit(0)
    }
    private fun now() = System.nanoTime() / 1_000_000

    /** 返回 true：FDS 让它停。 */
    private fun serve(s: Socket, key: ByteArray, met: () -> Unit): Boolean {
        s.soTimeout = 5_000; s.tcpNoDelay = true
        val i = DataInputStream(s.inputStream.buffered()); val o = DataOutputStream(s.outputStream.buffered())
        val mine = ShellWire.nonce(); o.writeInt(ShellWire.VERSION); o.write(mine); o.flush()
        val theirs = ByteArray(32).also(i::readFully); val proof = ByteArray(32).also(i::readFully)
        if (!MessageDigest.isEqual(proof, ShellWire.mac(key, "app", mine, theirs))) return false
        // 只有系统 shell 能写这一项：FDS 读到它，才相信对面真的是 shell，不是冒充的应用
        exec("settings put global ${ShellWire.PROOF} " + ShellWire.hex(ShellWire.mac(key, "service", mine, theirs)), 5_000)
        o.writeInt(android.os.Process.myUid()); o.flush()
        i.readInt(); exec("settings delete global ${ShellWire.PROOF}", 5_000)
        met(); s.soTimeout = 0
        while (true) {
            val limit = i.readInt(); if (limit == ShellWire.STOP) return true
            val command = String(ShellWire.get(i, 65_536))
            val (code, out) = ShellGuard.refuse(command)?.let { 126 to it.toByteArray() } ?: exec(command, limit.toLong())
            o.writeInt(code); ShellWire.put(o, out); o.flush(); met()
        }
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
