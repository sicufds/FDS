package app.fds.launcher

import android.content.Context
import android.os.Build
import android.provider.Settings
import app.fds.core.ai.KeyVault
import app.fds.relay.pair.PairingHost
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * FDS 自带的高级权限服务，不用另装 Shizuku。配对和启动都由用户在本机完成（[LauncherService]）。
 * 这里只管它在不在、把命令交给它。谁能用、用来做什么，仍由 Core 和现有工具的护栏决定，这个类不注册成工具。
 */
object BuiltInShell {
    enum class State { UNSUPPORTED, UNPAIRED, OFF, READY }
    private const val SLOT = "launcher"
    private class Saved(val identity: String, val token: ByteArray, val port: Int, val paired: Boolean) {
        fun text() = listOf(identity, Base64.getEncoder().encodeToString(token), port, paired).joinToString("|")
    }
    private class Live(val s: Socket, val i: DataInputStream, val o: DataOutputStream, val version: Int)

    val supported get() = Build.VERSION.SDK_INT >= 31
    private lateinit var app: Context
    @Volatile private var saved: Saved? = null
    @Volatile private var live: Live? = null
    private var door: ServerSocket? = null
    /** 最近一次没成功的原因，给页面看。 */
    @Volatile var problem = ""
        internal set

    /** 应用启动时调用：配对过就开门，等还在运行的服务连回来。 */
    fun init(c: Context) { app = c.applicationContext; if (supported) Thread({ try { load()?.takeIf { it.paired }?.let(::reopen) } catch (_: Exception) { }; watch() }, "fds-launcher").apply { isDaemon = true; start() } }

    // ---- 它是什么时候、为什么断的 ----
    private val prefs get() = app.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    /** 上一次没让它停、它却断了的说明，给页面看；空 = 没有。 */
    fun lost(): String = if (!supported) "" else prefs.getString("launcher_lost", null).orEmpty()
    internal fun lostText(at: String, reopened: Boolean, usb: Boolean): String = (if (reopened) "上次连接时间为 $at。此后 FDS 曾被关闭，重新打开后服务未恢复连接" else "上次在 $at 断开。当时 FDS 一直开着，是系统结束了这个服务") +
        if (usb) "。" else "。「USB 调试」现在未打开，这是常见的原因。"
    /** 隔一会儿看一眼。断开满一分钟还没连回来，才算断了。 */
    private val watching = java.util.concurrent.atomic.AtomicBoolean()
    private fun watch() {
        if (!watching.compareAndSet(false, true)) return
        var seen = prefs.getLong("launcher_seen", 0L); var reopened = seen > 0; var off = 0L; var wrote = 0L
        while (true) { try {
            val now = System.currentTimeMillis()
            if (ready()) { if (seen == 0L || now - wrote > 300_000) { prefs.edit().putLong("launcher_seen", now).remove("launcher_lost").apply(); wrote = now }; seen = now; off = 0; reopened = false }
            else if (prefs.getLong("launcher_seen", 0L) == 0L) { seen = 0; off = 0 }
            else if (off == 0L) off = now
            else if (now - off >= 60_000) {
                val at = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(seen))
                prefs.edit().remove("launcher_seen").putString("launcher_lost", lostText(at, reopened, usbDebugging(app))).apply(); seen = 0; off = 0; reopened = false
            }
        } catch (_: Exception) { }; Thread.sleep(20_000) }
    }

    private fun load(): Saved? = saved ?: KeyVault(app).load(SLOT)?.split('|')?.takeIf { it.size == 4 }?.let { Saved(it[0], Base64.getDecoder().decode(it[1]), it[2].toInt(), it[3] == "true") }?.also { saved = it }
    private fun keep(s: Saved) { KeyVault(app).save(s.text(), SLOT); saved = s }

    fun state(): State = when { !supported -> State.UNSUPPORTED; ready() -> State.READY; saved?.paired == true -> State.OFF; else -> State.UNPAIRED }
    /** 连接断了要马上知道，不能等到执行命令才发现。对面不会主动说话，读得到东西就是断了。 */
    fun ready(): Boolean { val l = live ?: return false
        // 界面线程上不能碰网络，读一下就会闪退：先按现在知道的回答，另开线程去查，断了的话下一次就知道
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) { if (!checking) { checking = true; Thread({ try { check(l) } finally { checking = false } }, "fds-launcher-check").start() }; return live === l }
        return check(l) }
    @Volatile private var checking = false
    private fun check(l: Live): Boolean { if (!lock.tryAcquire()) return true
        return try { l.s.soTimeout = 1; try { l.i.read(); drop(l); false } catch (_: java.net.SocketTimeoutException) { true } catch (_: java.io.IOException) { drop(l); false } } finally { lock.release() } }

    /** 配对。阻塞，在后台线程用；失败时抛出，message 可以直接给用户看。 */
    @androidx.annotation.RequiresApi(31)
    internal fun pair(port: Int, code: CharArray) {
        val was = try { load() } catch (_: Exception) { null }
        val id = was?.let { AdbIdentity.load(it.identity) } ?: AdbIdentity.create()
        AdbLink.pair(id, port, code)
        keep(Saved(id.save(), was?.token ?: ByteArray(32).also { SecureRandom().nextBytes(it) }, was?.port ?: 0, true)); problem = ""
    }

    /** 连上无线调试，启动服务，等它回来报到。 */
    @androidx.annotation.RequiresApi(31)
    internal fun start(port: Int) {
        if (ready() && ping()) return
        var s = load()?.takeIf { it.paired } ?: throw AdbLink.NotPaired()
        prefs.edit().putBoolean("launcher_off", false).commit()
        s = open(s)
        val apk = app.applicationInfo.sourceDir; check(Regex("[\\w/=.~+-]+").matches(apk))
        // 口令走标准输入，不出现在命令行里。先离开无线调试的进程组：关掉无线调试时，系统会结束它带起来的一整组
        // 命令一结束，新版系统会马上收走还没独立出来的后台进程，所以等一秒，确认它活着再结束
        val command = "read -r FDS_T; export FDS_T; for g in /acct /dev/cg2_bpf /sys/fs/cgroup; do echo \$\$ > \$g/cgroup.procs; done 2>/dev/null; " +
            "CLASSPATH=$apk setsid /system/bin/app_process /system/bin --nice-name=fds_launcher ${ShellMain::class.java.name} ${s.port} </dev/null >/dev/null 2>&1 & p=\$!; sleep 1; kill -0 \$p && echo started"
        val said = try { AdbLink.run(AdbIdentity.load(s.identity), port, command, (Base64.getEncoder().encodeToString(s.token) + "\n").toByteArray()) }
            catch (e: AdbLink.NotPaired) { keep(Saved(s.identity, s.token, s.port, false)); throw e }
        if ("started" !in said) throw java.io.IOException("服务未启动：" + said.trim().take(120))
        val end = System.nanoTime() + 20_000_000_000L
        while (!ready()) { if (System.nanoTime() > end) throw java.io.IOException("服务已启动，但未连接到 FDS。请重试；如仍失败，请重启手机"); Thread.sleep(100) }
        problem = ""
    }

    /** FDS 重新打开时：还在运行的服务只认原来的端口，换了它就再也连不回来，所以被占着就先等一等。 */
    private fun reopen(s: Saved) {
        val end = System.nanoTime() + 180_000_000_000L
        while (s.port != 0 && door == null && System.nanoTime() < end) {
            val free = try { ServerSocket(s.port, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).close(); true } catch (_: java.io.IOException) { false }
            if (free) break
            Thread.sleep(2_000)
        }
        open(saved ?: s)
    }
    /** 新选的端口避开系统随手分给别人的那一段（32768 以上），不容易被占。 */
    private fun fresh(here: InetAddress): ServerSocket {
        repeat(20) { try { return ServerSocket(20_000 + SecureRandom().nextInt(12_000), 4, here) } catch (_: java.io.IOException) { } }
        return ServerSocket(0, 4, here)
    }

    /** 开门等服务来连。端口被别的应用占了就换一个。 */
    @Synchronized private fun open(s: Saved): Saved {
        if (door?.isClosed == false) return saved!!
        val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val d = try { if (s.port == 0) throw java.io.IOException() else ServerSocket(s.port, 4, here) } catch (_: java.io.IOException) { fresh(here) }
        door = d; val now = if (d.localPort == s.port) s else Saved(s.identity, s.token, d.localPort, s.paired).also(::keep)
        Thread({ while (!d.isClosed) { val c = try { d.accept() } catch (_: java.io.IOException) { break }; try { meet(c, now.token) } catch (_: Exception) { try { c.close() } catch (_: Exception) { } } } }, "fds-launcher-door").apply { isDaemon = true; start() }
        return now
    }

    /** 互相核对身份。冒充的应用写不了系统设置，过不了最后一关。 */
    private fun meet(c: Socket, key: ByteArray) {
        c.soTimeout = 8_000; c.tcpNoDelay = true
        val i = DataInputStream(c.inputStream.buffered()); val o = DataOutputStream(c.outputStream.buffered())
        val hello = i.readInt(); if (hello !in ShellWire.KNOWN && hello - TouchWire.BASE !in ShellWire.KNOWN) { c.close(); return }
        val theirs = ByteArray(32).also(i::readFully); val mine = ShellWire.nonce()
        o.write(mine); o.write(ShellWire.mac(key, "app", theirs, mine)); o.flush()
        val uid = i.readInt(); val proof = Settings.Global.getString(app.contentResolver, ShellWire.PROOF).orEmpty()
        val right = ShellWire.hex(ShellWire.mac(key, "service", theirs, mine))
        if (uid !in setOf(0, 2000) || !MessageDigest.isEqual(proof.toByteArray(), right.toByteArray())) { c.close(); return }
        o.writeInt(1); o.flush(); c.soTimeout = 0
        // 用户按停止时它正好断着：连回来就让它结束，不能又自己开起来
        if (prefs.getBoolean("launcher_off", false)) { if (hello in ShellWire.KNOWN) { o.writeInt(ShellWire.STOP); o.flush() }; c.close(); return }
        if (hello > TouchWire.BASE) { TouchLink.meet(c, i, o); return }
        if (hello >= 5) { o.writeInt(ShellWire.WAKE); o.writeInt(if (PairingHost.wanted(app)) 1 else 0); o.flush() }
        val old = live; live = Live(c, i, o, hello); try { old?.s?.close() } catch (_: Exception) { }
    }

    /** 一次只说一件事。 */
    private val lock = java.util.concurrent.Semaphore(1)
    /** 执行 FDS 自己拼好的命令。服务不在时抛出。 */
    internal fun run(command: String, limitMs: Int = 60_000): Pair<Int, String> {
        if (!ready()) throw java.io.IOException("FDS 的高级权限服务未运行")
        lock.acquire()
        return try { talk(live ?: throw java.io.IOException("FDS 的高级权限服务未运行"), command, limitMs) } finally { lock.release() }
    }
    private fun talk(l: Live, command: String, limitMs: Int): Pair<Int, String> =
        try {
            l.s.soTimeout = limitMs + 5_000; l.o.writeInt(limitMs); ShellWire.put(l.o, command.toByteArray()); l.o.flush()
            val code = l.i.readInt(); code to String(ShellWire.get(l.i, ShellMain.MAX))
        } catch (e: java.io.IOException) { drop(l); throw java.io.IOException("FDS 高级权限服务已断开，无法确定上一步是否已执行") }
    /** 开、看、关单独的屏幕，见 [ShellScreens]。失败时抛出，message 可以给用户看。 */
    private fun screen(what: Int, vararg a: Int): Pair<Int, ByteArray> {
        if (!ready()) throw java.io.IOException("FDS 的高级权限服务未运行")
        lock.acquire()
        try { val l = live ?: throw java.io.IOException("FDS 的高级权限服务未运行")
            val r = try { l.s.soTimeout = 15_000; l.o.writeInt(what); a.forEach(l.o::writeInt); l.o.flush(); l.i.readInt() to ShellWire.get(l.i, ShellWire.MAX_FRAME) }
                catch (e: java.io.IOException) { drop(l); throw java.io.IOException("FDS 高级权限服务已断开") }
            if (r.first < 0) throw java.io.IOException(String(r.second)); return r
        } finally { lock.release() }
    }
    /** 让那一头另开一条连接来读触摸屏，见 [ShellTouch]。 */
    internal fun touch() { if (!ready()) throw java.io.IOException(TouchLink.NEED); lock.acquire()
        try { val l = live ?: throw java.io.IOException(TouchLink.NEED); try { l.o.writeInt(ShellWire.TOUCH); l.o.flush() } catch (e: java.io.IOException) { drop(l); throw java.io.IOException("FDS 高级权限服务已断开") } } finally { lock.release() } }
    /** 正在运行的服务会不会在 FDS 被系统关掉后叫醒它。旧版本的服务不会，重新启动一次就会了。 */
    val canWake get() = (live?.version ?: 0) >= 5
    /** 外部连接开了或关了，告诉服务还要不要叫醒。不在界面线程上用。 */
    internal fun wake(on: Boolean) { val l = live ?: return; if (l.version < 5) return; lock.acquire()
        try { l.o.writeInt(ShellWire.WAKE); l.o.writeInt(if (on) 1 else 0); l.o.flush() } catch (_: java.io.IOException) { drop(l) } finally { lock.release() } }
    internal fun openScreen(w: Int, h: Int, dpi: Int): Int = screen(ShellWire.OPEN, w, h, dpi).first
    internal fun frame(id: Int, quality: Int): ByteArray? = screen(ShellWire.FRAME, id, quality).let { (n, b) -> b.takeIf { n == 1 } }
    internal fun closeScreen(id: Int) { screen(ShellWire.CLOSE, id) }
    internal fun run2(command: String) = run(command, 5_000)
    private fun drop(l: Live) { if (live === l) live = null; try { l.s.close() } catch (_: Exception) { } }
    /** 「USB 调试」开着（不用插线）：关掉无线调试时，系统的调试服务还在，FDS 的服务就不会跟着被结束。 */
    fun usbDebugging(c: Context): Boolean = Settings.Global.getInt(c.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    /** 真的问一声，不只看连接在不在。 */
    fun ping(): Boolean = try { run("id -u", 3_000).let { it.first == 0 && it.second.trim() in setOf("0", "2000") } } catch (_: Exception) { false }

    fun stop() { if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) Thread { halt() }.apply { start(); join(1_500) } else halt() }
    private fun halt() { prefs.edit().remove("launcher_seen").remove("launcher_lost").putBoolean("launcher_off", true).commit(); val l = live ?: return; lock.acquire(); try { l.o.writeInt(ShellWire.STOP); l.o.flush() } catch (_: Exception) { } finally { drop(l); lock.release() } }
    /** 停掉服务并删除本机的钥匙。系统「已配对的设备」里那一条要用户自己删。 */
    @Synchronized fun forget() { stop(); try { door?.close() } catch (_: Exception) { }; door = null; KeyVault(app).clear(SLOT); saved = null; problem = "" }
}
