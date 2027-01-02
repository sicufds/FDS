package app.fds.linux

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fds.net.Downloads
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 独立的 Linux 环境（Ubuntu）。程序都在 [LinuxBoxService] 那个没有权限的隔离进程里运行；
 * 它们读写文件、联网由 native/linux/gate.c 代办，只限环境自己的文件夹。环境里不设限制，出不了环境。
 * FDS 不直接打开、不改写环境文件夹里的任何东西：要改的都交给环境自己改，文件进出走 [LinuxFiles]。
 */
internal object LinuxBox {
    enum class Phase { ABSENT, DOWNLOADING, UNPACKING, SETTING_UP, UNFINISHED, READY }
    class Trouble(message: String) : IOException(message)

    /** 可以另外添加的成套工具。 */
    enum class Pack(val title: String, val about: String, val packages: String, val probe: String) {
        BUILD("编译工具", "C、C++、Java 编译器和 make，约占用 800 MB", "build-essential openjdk-17-jdk-headless", "gcc javac make"),
        APK("安装包工具", "反编译、重新打包和签名安卓安装包，约占用 1.3 GB", "openjdk-17-jdk-headless apktool apksigner zipalign aapt", "apktool apksigner zipalign aapt")
    }

    const val IMAGE = "24.04.5"
    private const val DOWNLOAD = "linux-ubuntu-$IMAGE"
    private const val NEED = 1_500L shl 20
    // 看 FDS 自己正按哪种芯片运行：有的设备两种都说支持
    private val arm get() = System.getProperty("os.arch").orEmpty().startsWith("aarch64")
    private val sum get() = if (arm) "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2" else "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86"

    var phase by mutableStateOf(Phase.ABSENT); private set
    /** 正在做什么，或者为什么没做成。 */
    var note by mutableStateOf(""); private set
    /** 命令开始、结束时变一下，页面据此刷新。 */
    var tick by mutableIntStateOf(0); private set
    private val working = AtomicBoolean()
    val busy get() = working.get()

    private fun home(c: Context) = File(c.filesDir, "linux")
    // gate.c 和 box.c 约定：根文件夹的路径里有 /linux/root/
    private fun root(c: Context) = File(home(c), "root")
    private fun mark(c: Context) = File(home(c), "ready")

    fun refresh(c: Context) { Downloads.init(c); if (busy) return
        val i = Downloads.find(DOWNLOAD)
        phase = when { root(c).isDirectory -> if (mark(c).isFile) Phase.READY else Phase.UNFINISHED; i != null -> Phase.UNFINISHED; else -> Phase.ABSENT }
        // 下载在后台继续，FDS 重新打开后接着装
        if (phase == Phase.UNFINISHED && i != null && (i.phase == Downloads.Phase.RUN || i.phase == Downloads.Phase.DONE)) install(c) }
    fun ready(c: Context) = root(c).isDirectory && mark(c).isFile
    fun size(c: Context) = LinuxFiles.size(home(c))
    val download get() = Downloads.find(DOWNLOAD)

    /** 下载、展开、装好常用工具。中断后再调用会从断的地方接着做。 */
    fun install(c: Context) { val app = c.applicationContext; if (!working.compareAndSet(false, true)) return; note = ""
        Thread({ try { if (setUp(app)) note = "" } catch (e: Exception) { note = e.message ?: e.javaClass.simpleName }
            finally { working.set(false); phase = if (ready(app)) Phase.READY else if (root(app).isDirectory || download != null) Phase.UNFINISHED else Phase.ABSENT } }, "fds-linux-install").start() }

    private fun setUp(c: Context): Boolean {
        val root = root(c); home(c).mkdirs()
        if (!root.isDirectory) {
            if (home(c).usableSpace < NEED) throw Trouble("存储空间不足：至少需要 1.5 GB 可用空间")
            phase = Phase.DOWNLOADING; val name = "ubuntu-base-$IMAGE-base-${if (arm) "arm64" else "amd64"}.tar.gz"; val at = "ubuntu-base/releases/24.04/release/$name"
            if (download?.phase != Downloads.Phase.DONE) Downloads.start(c, Downloads.Item(DOWNLOAD, "Linux 环境（Ubuntu $IMAGE）", listOf("https://cdimage.ubuntu.com/$at", "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/$at"), Downloads.Kind.KEEP, name, sum, 100L shl 20))
            while (true) { val i = download ?: return false; when (i.phase) { Downloads.Phase.DONE -> break; Downloads.Phase.FAILED -> throw Trouble("下载失败：" + i.note); Downloads.Phase.PAUSED -> { note = "下载已暂停"; return false }; else -> { note = i.sized + if (i.note.isEmpty()) "" else "，" + i.note; Thread.sleep(400) } } }
            phase = Phase.UNPACKING; note = ""; val fresh = File(home(c), "unpack"); LinuxFiles.wipe(fresh); fresh.mkdirs(); val i = download!!
            Downloads.file(i).inputStream().use { LinuxFiles.unpackImage(it, fresh) { n -> note = "已展开 ${n shr 20} MB" } }
            if (!fresh.renameTo(root)) throw Trouble("系统镜像未能就位，请重试"); Downloads.clear(DOWNLOAD)
        }
        phase = Phase.SETTING_UP; note = "正在安装常用工具"
        val j = start(c, SETUP, "/", "FDS", false)
        while (!j.done.await(500, TimeUnit.MILLISECONDS)) j.text().trim().lines().lastOrNull { it.isNotBlank() }?.let { note = it.take(120) }
        if (j.exit != 0) throw Trouble("常用工具未安装完成：" + reason(j))
        mark(c).writeText(IMAGE); return true
    }
    private fun reason(j: Job) = j.trouble ?: j.text().trim().lines().filter { it.isNotBlank() }.let { l -> (l.lastOrNull { it.startsWith("E:") } ?: l.lastOrNull() ?: "没有输出").take(200) } + "（退出码 ${j.exit}）"

    private const val SETUP = """set -e
printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d; chmod 755 /usr/sbin/policy-rc.d
printf 'APT::Sandbox::User "root";\nAcquire::Retries "4";\nAPT::Install-Recommends "false";\nDpkg::Use-Pty "0";\n' > /etc/apt/apt.conf.d/90fds
printf '127.0.0.1 localhost\n::1 localhost\n' > /etc/hosts
mkdir -p /work
dpkg --configure -a
apt-get update
apt-get -y -f install
apt-get install -y ca-certificates curl git python3 unzip zip xz-utils file nano"""
    /** 添加一套工具。 */
    fun add(c: Context, p: Pack) = run(c, "set -e; dpkg --configure -a; apt-get update; apt-get -y -f install; apt-get install -y ${p.packages}", "/root", USER)

    /** 删掉整个环境。用户确认后才调用。 */
    fun remove(c: Context) { val app = c.applicationContext; if (!working.compareAndSet(false, true)) return; Thread({ try { note = "正在删除"; stop(); Downloads.find(DOWNLOAD)?.let { Downloads.delete(it.id) }; mark(app).delete(); LinuxFiles.wipe(home(app)); note = "" } catch (e: Exception) { note = "未能全部删除：" + e.message.orEmpty().take(120) } finally { working.set(false); refresh(app) } }, "fds-linux-remove").start() }

    // ---- 运行 ----

    const val USER = "user"
    private const val AT_ONCE = 8
    private const val KEEP = 512 * 1024

    /** 一条命令。输出只留最后一段。 */
    class Job internal constructor(val id: Int, val command: String, val owner: String) {
        val started = System.currentTimeMillis(); @Volatile var ended = 0L; internal set
        @Volatile internal var pid = 0; @Volatile var exit: Int? = null; internal set
        /** 不是命令自己结束的：写明原因。 */
        @Volatile var trouble: String? = null; internal set
        val done = CountDownLatch(1); val running get() = done.count > 0
        internal var input: OutputStream? = null
        private var kept = ByteArray(8192); private var size = 0; var lost = 0L; private set
        @Synchronized internal fun put(b: ByteArray, n: Int) { if (size + n > KEEP) { val cut = size + n - KEEP / 2; val k = minOf(cut, size); kept.copyInto(kept, 0, k, size); size -= k; lost += k }
            if (size + n > kept.size) kept = kept.copyOf(maxOf(kept.size * 2, size + n)); b.copyInto(kept, size, 0, n); size += n }
        @Synchronized fun text() = LinuxFiles.readable(String(kept, 0, size, Charsets.UTF_8))
        /** 从 from（总字节位置）往后的输出，和读到哪了。 */
        @Synchronized fun since(from: Long): Pair<String, Long> { val at = (from - lost).coerceIn(0, size.toLong()).toInt(); return LinuxFiles.readable(String(kept, at, size - at, Charsets.UTF_8)) to lost + size }
        /** 给正在等输入的程序送一行。 */
        fun say(s: String): Boolean = try { input?.let { it.write((s + "\n").toByteArray()); it.flush(); true } ?: false } catch (_: IOException) { false }
    }

    private val jobs = LinkedHashMap<Int, Job>(); private val next = AtomicInteger(1)
    fun job(id: Int) = synchronized(jobs) { jobs[id] }
    fun all() = synchronized(jobs) { jobs.values.toList() }

    private class Live(val box: IBinder, val link: ServiceConnection)
    private var live: Live? = null
    private lateinit var own: Context

    private fun call(b: IBinder, code: Int, fill: (Parcel) -> Unit = {}): Int { val i = Parcel.obtain(); val o = Parcel.obtain(); try { fill(i); if (!b.transact(code, i, o, 0)) throw Trouble("Linux 环境没有响应"); return o.readInt() } finally { i.recycle(); o.recycle() } }

    /** 隔离进程和管家都起来了才返回。 */
    @Synchronized private fun up(c: Context): IBinder {
        live?.let { if (it.box.isBinderAlive) return it.box; down() }; own = c.applicationContext
        val s = LinuxNative.pair(); if (s[0] < 0) throw Trouble("无法启动 Linux 环境（${s[0]}）")
        val door = ParcelFileDescriptor.adoptFd(s[1]); val born = LinkedBlockingQueue<Int>()
        // 管家跟着启动它的线程：线程没了它也会被系统结束，所以这条线程一直等到它结束
        Thread({ val p = LinuxNative.gate(own.applicationInfo.nativeLibraryDir + "/libfdsgate.so", s[0], arrayOf(root(own).path)); born.put(p); if (p > 0) LinuxNative.await(p) }, "fds-linux-gate").start()
        try {
            val p = born.poll(10, TimeUnit.SECONDS) ?: -1; if (p < 0) throw Trouble("无法启动 Linux 环境（$p）")
            val got = LinkedBlockingQueue<IBinder>()
            val link = object : ServiceConnection { override fun onServiceConnected(n: ComponentName, b: IBinder) { got.put(b) }
                override fun onServiceDisconnected(n: ComponentName) { Thread { lost(this) }.start() }
                override fun onBindingDied(n: ComponentName) { Thread { lost(this) }.start() } }
            if (!own.bindService(Intent(own, LinuxBoxService::class.java), link, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) { own.unbindService(link); throw Trouble("系统未能启动隔离进程") }
            val b = got.poll(60, TimeUnit.SECONDS) ?: run { own.unbindService(link); throw Trouble("隔离进程启动超时，手机可能内存不足") }
            try { call(b, LinuxBoxService.OPEN) { door.writeToParcel(it, 0) } } catch (e: Exception) { own.unbindService(link); throw e }
            live = Live(b, link); return b
        } finally { door.close(); ParcelFileDescriptor.adoptFd(s[0]).close() }
    }
    private fun lost(link: ServiceConnection) { synchronized(this) { if (live?.link !== link) return; down() } }
    /** 结束环境里的一切。命令记录还在。 */
    fun stop() { synchronized(this) { live?.let { try { call(it.box, LinuxBoxService.QUIT) } catch (_: Exception) { } }; down() } }
    private fun down() { val l = live ?: return; live = null; try { own.unbindService(l.link) } catch (_: IllegalArgumentException) { } }
    val running get() = live != null

    private fun dns(c: Context): String { val cm = c.getSystemService(ConnectivityManager::class.java)
        val l = try { cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress } } catch (_: Exception) { emptyList() }
        return (l + listOf("223.5.5.5", "8.8.8.8")).distinct().take(3).joinToString("") { "nameserver $it\\n" } }

    private fun spawn(c: Context, argv: Array<String>, io: List<ParcelFileDescriptor>): Int {
        val env = arrayOf("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "HOME=/root", "USER=root", "SHELL=/bin/bash", "LANG=C.UTF-8", "TERM=dumb", "TMPDIR=/tmp", "DEBIAN_FRONTEND=noninteractive", "PIP_BREAK_SYSTEM_PACKAGES=1", "FDS_DNS=" + dns(c))
        val b = up(c); val p = try { call(b, LinuxBoxService.SPAWN) { i -> io.forEach { it.writeToParcel(i, 0) }; i.writeStringArray(argv); i.writeStringArray(env) } } catch (e: android.os.RemoteException) { throw Trouble("Linux 环境意外结束，可能是内存不足") }
        if (p <= 0) throw Trouble("命令未能启动（$p）"); return p }

    /** 运行一条命令，马上返回。 */
    fun run(c: Context, command: String, cwd: String, owner: String): Job { if (!ready(c)) throw Trouble("尚未安装 Linux 环境"); return start(c, command, cwd, owner, true) }

    private fun start(c: Context, command: String, cwd: String, owner: String, talk: Boolean): Job {
        val j = Job(next.getAndIncrement(), command, owner)
        synchronized(jobs) { if (jobs.values.count { it.running } >= AT_ONCE) throw Trouble("同时运行的命令已达 $AT_ONCE 条，请等待或停止其中一条")
            jobs[j.id] = j; jobs.values.filter { !it.running }.dropLast(30).forEach { jobs.remove(it.id) } }
        val inp = ParcelFileDescriptor.createPipe(); val out = ParcelFileDescriptor.createPipe()
        try { j.pid = spawn(c, arrayOf("/bin/bash", "-c", PRELUDE, "fds", cwd, command), listOf(inp[0], out[1], out[1])) }
        catch (e: Exception) { j.trouble = e.message; j.ended = System.currentTimeMillis(); j.done.countDown(); synchronized(jobs) { jobs.remove(j.id) }; inp[1].close(); out[0].close(); throw e } finally { inp[0].close(); out[1].close() }
        if (talk) j.input = ParcelFileDescriptor.AutoCloseOutputStream(inp[1]) else inp[1].close()
        val reader = Thread({ try { ParcelFileDescriptor.AutoCloseInputStream(out[0]).use { i -> val b = ByteArray(8192); while (true) { val n = i.read(b); if (n < 0) break; j.put(b, n) } } } catch (_: IOException) { } }, "fds-linux-out").apply { start() }
        Thread({ val e = wait(j.pid); reader.join(800); if (e == null) j.trouble = "Linux 环境已停止" else j.exit = e; j.ended = System.currentTimeMillis(); try { j.input?.close() } catch (_: IOException) { }; j.done.countDown(); tick++; idle() }, "fds-linux-wait").start()
        tick++; return j
    }
    private const val PRELUDE = "printf '%b' \"\$FDS_DNS\" > /etc/resolv.conf; unset FDS_DNS; cd -- \"\$1\" || exit 66; exec /bin/bash -c \"\$2\""
    /** 空 = 环境没了。 */
    private fun wait(pid: Int): Int? { val b = synchronized(this) { live?.box } ?: return null; return try { call(b, LinuxBoxService.AWAIT) { it.writeInt(pid) } } catch (_: Exception) { null } }
    private fun signal(pid: Int, n: Int) { val b = synchronized(this) { live?.box } ?: return; try { call(b, LinuxBoxService.SIGNAL) { it.writeInt(pid); it.writeInt(n) } } catch (_: Exception) { } }
    /** 停止一条命令和它带起来的程序：先请它结束，不听再强制。 */
    fun kill(j: Job) { if (!j.running || j.pid <= 1) return; signal(j.pid, 15); Thread { if (!j.done.await(2, TimeUnit.SECONDS)) signal(j.pid, 9) }.start() }

    /** 半小时没有命令就关掉，把内存还给手机。放在后台的程序会一起结束。 */
    private const val IDLE = 30 * 60_000L
    private fun idle() { Thread({ val n = next.get(); Thread.sleep(IDLE); if (next.get() == n && all().none { it.running } && !busy) stop() }, "fds-linux-idle").apply { isDaemon = true }.start() }

    /** 页面自己查东西用：不进命令记录，返回输出。 */
    fun look(c: Context, script: String): String { var s = ""; if (!ready(c)) throw Trouble("尚未安装 Linux 环境"); pipe(c, "$script; exit 0", "", null) { i -> val b = ByteArray(1 shl 16); var n = 0; while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k }; s = String(b, 0, n) }; return s }

    /** 终端里的一条：在上一条结束时的文件夹里运行。 */
    fun session(command: String) = "cd -- \"\$(cat /tmp/.fds-cwd 2>/dev/null || echo /root)\" 2>/dev/null || cd /root\ntrap 'pwd > /tmp/.fds-cwd' EXIT\n$command"
    fun typed(command: String) = if (command.startsWith("cd -- \"\$(cat /tmp/.fds-cwd")) command.split('\n', limit = 3).last() else command

    /** 文件送进环境的 dir 文件夹。 */
    fun send(c: Context, f: File, name: String, dir: String): Pair<Int, Long> {
        if (!ready(c)) throw Trouble("尚未安装 Linux 环境"); var sent = 0 to 0L
        pipe(c, "mkdir -p -- \"\$1\" && exec tar -xf - --no-same-owner -C \"\$1\"", dir, { to -> sent = LinuxFiles.send(f, name, to) }, null); return sent }
    /** 环境里的文件或文件夹取出来，放进空文件夹 to。 */
    fun fetch(c: Context, path: String, to: File, room: Long): LinuxFiles.Taken {
        if (!ready(c)) throw Trouble("尚未安装 Linux 环境"); var got: LinuxFiles.Taken? = null
        pipe(c, "cd -- \"\$(dirname -- \"\$1\")\" && exec tar -cf - -- \"\$(basename -- \"\$1\")\"", path, null) { from -> got = LinuxFiles.take(from, to, room) }; return got!! }

    private fun pipe(c: Context, script: String, arg: String, give: ((OutputStream) -> Unit)?, take: ((InputStream) -> Unit)?) {
        val inp = ParcelFileDescriptor.createPipe(); val out = ParcelFileDescriptor.createPipe(); val err = ParcelFileDescriptor.createPipe()
        val pid = try { spawn(c, arrayOf("/bin/bash", "-c", script, "fds", arg), listOf(inp[0], out[1], err[1])) } catch (e: Exception) { inp[1].close(); out[0].close(); err[0].close(); throw e } finally { inp[0].close(); out[1].close(); err[1].close() }
        val why = StringBuilder(); val e1 = Thread { try { ParcelFileDescriptor.AutoCloseInputStream(err[0]).use { i -> val b = ByteArray(1024); while (true) { val n = i.read(b); if (n < 0) break; if (why.length < 2000) why.append(String(b, 0, n)) } } } catch (_: IOException) { } }.apply { start() }
        // 环境里的程序可以故意不动：最多等 15 分钟
        val guard = Thread { try { Thread.sleep(15 * 60_000L); signal(pid, 9) } catch (_: InterruptedException) { } }.apply { isDaemon = true; start() }; var broke: Exception? = null
        try {
            try { ParcelFileDescriptor.AutoCloseOutputStream(inp[1]).use { o -> give?.invoke(o) } } catch (e: IOException) { broke = e }
            try { ParcelFileDescriptor.AutoCloseInputStream(out[0]).use { i -> if (take != null) take(i) } } catch (e: IOException) { broke = broke ?: e; signal(pid, 9) }
            val exit = wait(pid); e1.join(500); val said = LinuxFiles.readable(why.toString()).trim().take(300)
            // 环境说不成就是不成；环境说成了，还要 FDS 这边也没出错
            if (exit != 0 && said.isNotEmpty() && take == null || exit != 0 && broke == null) throw Trouble(said.ifEmpty { "未完成（退出码 $exit）" })
            broke?.let { throw if (said.isNotEmpty()) Trouble(said) else it }
        } finally { guard.interrupt() }
    }
}
