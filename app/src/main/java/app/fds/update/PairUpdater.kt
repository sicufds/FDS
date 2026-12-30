package app.fds.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import app.fds.BuildConfig
import app.fds.workerprotocol.WorkerIdentity
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Properties
import org.json.JSONArray

/**
 * 安全执行组件状态（创始人决定 2026-12-13：组件缺失/验证失败就禁用依赖它的功能，不回退旧执行）。
 * READY 只表示组件身份可用，不等于授予任何文件访问。
 */
internal object SecureComponent {
    enum class State { NOT_REQUIRED, READY, MISSING, INVALID }

    fun state(c: Context): State {
        if (!BuildConfig.FDS_WORKER_PRODUCTION) return State.NOT_REQUIRED
        try { c.packageManager.getPackageInfo(WorkerIdentity.WORKER_PROD, 0) }
        catch (e: PackageManager.NameNotFoundException) { return State.MISSING }
        return try {
            if (WorkerIdentity.workerUid(c, true, BuildConfig.FDS_WORKER_CERT_SHA256) != null) State.READY else State.INVALID
        } catch (e: Exception) { State.INVALID }
    }

    /** 用户明确同意：把「文件管理」里允许的文件夹交给安全执行组件处理。默认不同意；旧的文件授权不自动扩展。 */
    /**
     * 用途授权是进程级的（GPT DECISION-18a4abb）：本次运行允许，进程重启后默认关闭。
     * 旧的持久化 true 不再作为依据（撤销写盘失败后重启无法区分旧授权）。文件夹设置不动。
     */
    private val grants get() = app.fds.core.kernel.grant.Grants.store
    fun consentSnapshot() = grants.previewConsent()
    fun workerConsent(@Suppress("UNUSED_PARAMETER") c: Context): Boolean = consentSnapshot().enabled

    fun allowWorker(c: Context, expected: app.fds.core.kernel.grant.PreviewConsent) {
        check(grants.allowPreview(expected)) { "用途授权已变化，请重新确认" }
        clearLegacy(c)
    }

    fun revokeWorker(c: Context) {
        grants.revokePreview()
        try { (c.applicationContext as? app.fds.FdsApp)?.runner?.stopAll() }
        finally { clearLegacy(c) }
    }

    private fun clearLegacy(c: Context) {
        // 清掉旧版本留下的持久化值（尽力，它已不再被读取）
        try { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().remove("worker_purpose_consent").commit() } catch (e: Exception) { }
    }

    fun label(s: State): String = when (s) {
        State.NOT_REQUIRED -> ""
        State.READY -> "安全执行组件已就绪"
        State.MISSING -> "安全执行组件未就绪：尚未安装。依赖该组件的功能（运行脚本、文件整理预演等）暂不可用，对话功能不受影响。"
        State.INVALID -> "安全执行组件未就绪：签名、版本或协议校验未通过。相关功能已停用，请重新安装。"
    }
}

/**
 * 入场计数（纯逻辑，便于 JVM 测试）：任何会产生副作用的执行先 tryEnter，真正退出时 exit。
 * close 之后拒绝新入场；awaitIdle 等到所有已入场者真实退出（取消信号不算退出）。
 */
internal class Admission(private val persist: (Boolean) -> Unit) {
    private val lock = Object()
    private var closed = false
    private var active = 0
    fun isClosed(): Boolean = synchronized(lock) { closed }
    fun active(): Int = synchronized(lock) { active }
    fun restore(c: Boolean) = synchronized(lock) { closed = c }
    private var reviewing = false
    fun <T> review(block: () -> T): T {
        synchronized(lock) {
            check(!closed && active == 0 && !reviewing) { "请等待当前任务停止后再核对" }
            reviewing = true
            active++
        }
        try { return block() } finally { synchronized(lock) { reviewing = false; exit() } }
    }
    fun tryEnter(): Boolean = synchronized(lock) { if (closed || reviewing) false else { active++; true } }
    fun exit() = synchronized(lock) { if (active > 0) active--; lock.notifyAll() }
    /** 先落盘再生效；落盘失败就抛出，不开始安装。 */
    fun close() = synchronized(lock) { persist(true); closed = true }
    /** 只有落盘成功才开放。 */
    fun open() = synchronized(lock) { persist(false); closed = false }
    fun awaitIdle(timeoutMs: Long): Boolean = synchronized(lock) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (active > 0) {
            val left = end - System.nanoTime()
            if (left <= 0) return false
            lock.wait(maxOf(1L, left / 1_000_000))
        }
        true
    }
}

/**
 * 升级闸门：实际安装期间（直到核实安装事务结束）禁止任何新任务和有副作用的执行。
 * 状态落盘，进程重启后在 FdsApp 启动第一步同步恢复；有待定事务或本应用安装会话时也保持关闭，直到 reconcile 核实。
 */
internal object UpgradeGate {
    @Volatile private var file: File? = null
    private val admission = Admission { close ->
        val f = file ?: throw IllegalStateException("闸门未初始化")
        if (close) FileOutputStream(f).use { it.write(1); it.fd.sync() }
        else if (f.exists() && !f.delete()) throw IllegalStateException("解除升级锁失败")
    }
    val closed: Boolean get() = admission.isClosed()

    @Synchronized fun init(c: Context) {
        val f = File(File(c.noBackupFilesDir, "pair").also { it.mkdirs() }, "gate")
        file = f
        var shut = f.exists()
        if (BuildConfig.FDS_WORKER_PRODUCTION && !shut) shut = try {
            PairUpdater.readState(c).getProperty("pending.tx") != null || c.packageManager.packageInstaller.mySessions.isNotEmpty()
        } catch (e: Exception) { true }   // 记录损坏也保持关闭
        admission.restore(shut)
    }
    private fun ensure(c: Context) { if (file == null) init(c) }
    fun review(item: JournalScan.Item) = admission.review { JournalScan.resolveByUser(item) }
    /** 损坏账本接管：同样独占（升级中、有任务在场都拒绝），不动升级闸门。 */
    fun repair(t: JournalScan.RepairTicket) = admission.review { JournalScan.acceptCorrupt(t) }
    fun tryEnter(): Boolean = admission.tryEnter()
    fun exit() = admission.exit()
    fun active(): Int = admission.active()
    fun close(c: Context) { ensure(c); admission.close() }
    fun open(c: Context) { ensure(c); admission.open() }
    fun awaitIdle(ms: Long) = admission.awaitIdle(ms)
}

/**
 * 配对更新（方案 B）。仓库、文件名、证书指纹固定；镜像只搬运字节，授权只来自签名清单。
 * 全部状态（两渠道 floor、全局版本上限、唯一待定事务）存在一个带校验和的原子记录里，损坏即拒绝。
 */
internal object PairUpdater {
    /** 内置最低序号：首次安装/清数据后也不接受比它旧的清单。真实发布时随版本提高。 */
    const val MIN_SEQUENCE = 1L
    private const val API = "https://api.github.com/repos/sicufds/fds-releases/releases?per_page=30"
    private const val BASE = "https://github.com/sicufds/fds-releases/releases/download/"
    const val ACTION_RESULT = "app.fds.update.PAIR_INSTALL_RESULT"
    private const val DOWNLOAD_BUDGET_MS = 15 * 60_000L
    private const val QUIESCE_MS = 30_000L

    private fun dir(c: Context) = File(c.noBackupFilesDir, "pair").also { it.mkdirs() }
    private fun stateFile(c: Context) = File(dir(c), "state.properties")

    // ---------- 单一原子记录 ----------
    class StateCorrupt(val original: ByteArray) : IllegalStateException("更新记录损坏，已停止更新。可以在下方「重建更新记录」修复。")

    private fun sum(p: Properties): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (k in p.stringPropertyNames().filter { it != "sum" }.sorted()) md.update((k + "=" + p.getProperty(k) + "\n").toByteArray())
        return md.digest().joinToString("") { "%02x".format(it) }
    }
    @Synchronized fun readState(c: Context): Properties {
        val f = stateFile(c)
        val p = Properties()
        if (java.nio.file.Files.notExists(f.toPath())) return p
        check(f.length() <= UpdateRecord.MAX_STATE) { "更新记录过大，已停止更新" }
        val bytes = f.readBytes()
        try { bytes.inputStream().use { p.load(it) } } catch (e: IllegalArgumentException) { throw StateCorrupt(bytes) }
        if (p.getProperty("sum") != sum(p) || !UpdateRecord.valid(p)) throw StateCorrupt(bytes)
        return p
    }
    @Synchronized private fun writeState(c: Context, p: Properties) {
        check(UpdateRecord.valid(p)) { "更新记录格式无效" }
        p.remove("sum"); p.setProperty("sum", sum(p))
        val tmp = File(dir(c), "state.tmp")
        FileOutputStream(tmp).use { out -> p.store(out, null); out.fd.sync() }
        if (!tmp.renameTo(stateFile(c))) throw IllegalStateException("无法写入更新记录")
    }
    private fun floorOf(p: Properties, ch: PairRelease.Channel): PairRelease.Floor? {
        val k = "floor." + ch.wire + "."
        val seq = p.getProperty(k + "sequence") ?: return null
        return PairRelease.Floor(seq.toLong(), p.getProperty(k + "digest"), p.getProperty(k + "host").toLong(), p.getProperty(k + "worker").toLong())
    }
    private fun high(p: Properties, k: String) = p.getProperty("high.$k")?.toLong() ?: 0L
    fun pending(c: Context): Properties? = readState(c).takeIf { it.getProperty("pending.tx") != null }

    fun installedVersion(c: Context, pkg: String): Long = try {
        val i = c.packageManager.getPackageInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else @Suppress("DEPRECATION") i.versionCode.toLong()
    } catch (e: PackageManager.NameNotFoundException) { 0L }

    private fun installedSha(c: Context, pkg: String): String? = try {
        val path = c.packageManager.getApplicationInfo(pkg, 0).sourceDir
        val md = MessageDigest.getInstance("SHA-256")
        File(path).inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) { null }

    /** 已装包是否正好是清单里这一份（版本相同且 base APK 哈希相同）。 */
    private fun isExactly(c: Context, a: PairRelease.Artifact) =
        installedVersion(c, a.packageName) == a.versionCode && installedSha(c, a.packageName) == a.sha256

    // ---------- 网络：只走 https，有单次超时、大小上限和总时限 ----------
    private fun open(u: String, readMs: Int): HttpURLConnection {
        require(u.startsWith("https://"))
        val conn = URL(u).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 8_000; conn.readTimeout = readMs
        conn.setRequestProperty("User-Agent", "FDS-Android")
        return conn
    }
    /** 最多跟 3 次 https 重定向（GitHub 下载会跳到 CDN）。 */
    private fun connect(u0: String, readMs: Int): HttpURLConnection {
        var u = u0
        repeat(4) {
            val conn = open(u, readMs)
            val code = conn.responseCode
            if (code in 300..399) { val loc = conn.getHeaderField("Location") ?: throw java.io.IOException("重定向没有地址"); conn.disconnect(); u = URL(URL(u), loc).toString(); return@repeat }
            if (code != 200) { conn.disconnect(); throw java.io.IOException("HTTP $code") }
            return conn
        }
        throw java.io.IOException("重定向过多")
    }
    private fun fetch(c: Context, url: String, max: Int): ByteArray {
        var last: Exception? = null
        for (u in app.fds.Updater.candidates(c, url)) {
            try {
                val conn = connect(u, 15_000)
                try {
                    val out = java.io.ByteArrayOutputStream()
                    conn.inputStream.use { s -> val b = ByteArray(8192)
                        while (true) { val n = s.read(b); if (n < 0) break; if (out.size() + n > max) throw java.io.IOException("响应过大"); out.write(b, 0, n) } }
                    return out.toByteArray()
                } finally { conn.disconnect() }
            } catch (e: Exception) { last = e }
        }
        throw IllegalStateException("无法连接更新服务器" + (last?.message?.let { "（$it）" } ?: ""))
    }
    private fun download(c: Context, a: PairRelease.Artifact, to: File, deadline: Long) {
        var last: Exception? = null
        for (u in app.fds.Updater.candidates(c, a.url)) {
            if (System.currentTimeMillis() > deadline) break
            try {
                val conn = connect(u, 30_000)
                try {
                    FileOutputStream(to).use { out ->
                        conn.inputStream.use { input ->
                            val timed = object : java.io.InputStream() {
                                override fun read(): Int { check(); return input.read() }
                                override fun read(b: ByteArray, off: Int, len: Int): Int { check(); return input.read(b, off, len) }
                                fun check() { if (System.currentTimeMillis() > deadline) throw java.io.IOException("下载超时") }
                            }
                            PairRelease.copyVerified(a, timed, out)
                        }
                        out.fd.sync()
                    }
                    return
                } finally { conn.disconnect() }
            } catch (e: Exception) { to.delete(); last = e }
        }
        throw IllegalStateException("安装包下载或核对失败" + (last?.message?.let { "（$it）" } ?: ""))
    }

    // ---------- 发现与准备 ----------
    /** 一次性安装票据：只能由 prepare 产生，只认当前这一张，用一次就作废。 */
    class Plan internal constructor(val tx: String, val manifest: PairRelease.Manifest,
                                    val hostFile: File?, val workerFile: File?, internal val dir: File, internal val base: Recovery.Pair2) {
        fun summary(): String {
            fun mb(b: Long) = String.format("%.1f MB", b / 1048576.0)
            val m = manifest
            return "渠道：" + (if (m.channel == PairRelease.Channel.PREVIEW) "预览" else "稳定") + " · 第 " + m.sequence + " 版\n" +
                (if (hostFile != null) "FDS 主程序 → 版本号 " + m.host.versionCode + "（" + mb(m.host.bytes) + "）\n" else "FDS 主程序：不变\n") +
                (if (workerFile != null) "安全执行组件 → 版本号 " + m.worker.versionCode + "（" + mb(m.worker.bytes) + "）" else "安全执行组件：不变")
        }
    }
    private val tickets = Tickets<Plan>()

    private fun need(c: Context, a: PairRelease.Artifact) = !isExactly(c, a)

    private fun checkAllowed(c: Context, m: PairRelease.Manifest) {
        val p = readState(c)
        if (p.getProperty("pending.tx") != null) throw IllegalStateException("上一次安装尚未核实完，先处理它")
        if (!PairRelease.allowed(m, floorOf(p, m.channel), installedVersion(c, PairRelease.HOST),
                installedVersion(c, PairRelease.WORKER), MIN_SEQUENCE, high(p, "host"), high(p, "worker")))
            throw IllegalStateException("这份更新不比已装的新（或会降级），已拒绝")
    }

    /** 找最新的已签名配对清单（不下载 APK）。没有比当前更新的返回 null。 */
    fun check(c: Context, ch: PairRelease.Channel = PairRelease.Channel.STABLE): PairRelease.Manifest? {
        val pin = BuildConfig.FDS_WORKER_CERT_SHA256
        if (!BuildConfig.FDS_WORKER_PRODUCTION || pin.isEmpty()) return null
        readState(c)   // 损坏就在这里拒绝
        val list = JSONArray(String(fetch(c, API, 2 * 1024 * 1024)))
        val prefix = "pair-" + ch.wire + "-"
        val seq = (0 until minOf(list.length(), 30)).mapNotNull { i ->
            list.getJSONObject(i).optString("tag_name").takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toLongOrNull()
        }.filter { it >= MIN_SEQUENCE }.maxOrNull() ?: return null
        val tag = BASE + prefix + seq + "/"
        val m = PairRelease.verify(fetch(c, tag + "pair.manifest", 4096), fetch(c, tag + "pair.sig", 1024),
            fetch(c, tag + "pair.cer", 8192), pin, ch) ?: throw IllegalStateException("更新清单签名校验未通过，已拒绝")
        if (m.sequence != seq) throw IllegalStateException("更新清单序号不符，已拒绝")
        return try { checkAllowed(c, m); if (need(c, m.host) || need(c, m.worker)) m else null }
        catch (e: StateCorrupt) { throw e } catch (e: IllegalStateException) { null }
    }

    /** 下载要变化的包到本次事务自己的目录，并做安装前身份检查。产生唯一可用的安装票据。 */
    @Synchronized fun prepare(c: Context, m: PairRelease.Manifest): Plan {
        val pin = BuildConfig.FDS_WORKER_CERT_SHA256
        checkAllowed(c, m)
        tickets.replace(null)
        val before = snapshot(c)
        check(before.host.sha != null && before.worker.sha != null)
        val tx = java.util.UUID.randomUUID().toString()
        val downloads = File(dir(c), "dl")
        check(!downloads.exists() || downloads.deleteRecursively()) { "旧安装包仍占用空间，已停止下载" }
        val d = File(downloads, tx).also { check(it.mkdirs()) }
        val deadline = System.currentTimeMillis() + DOWNLOAD_BUDGET_MS
        fun one(a: PairRelease.Artifact): File? {
            if (!need(c, a)) return null
            val f = File(d, a.packageName + ".apk")
            download(c, a, f, deadline)
            if (!PairApkIdentity.verify(c, f, a, pin)) { f.delete(); throw IllegalStateException("安装包身份校验未通过：" + a.packageName) }
            return f
        }
        try {
            return Plan(tx, m, one(m.host), one(m.worker), d, before).also {
                check(snapshot(c) == before) { "下载期间已装版本变化，请重新检查" }
                tickets.replace(it)
            }
        } catch (e: Exception) {
            d.deleteRecursively()
            throw e
        }
    }

    // ---------- 安装 ----------
    private fun snap(c: Context, pkg: String): Recovery.Snap {
        val v = installedVersion(c, pkg)
        return if (v == 0L) Recovery.Snap.MISSING else Recovery.Snap(v, installedSha(c, pkg))
    }

    private fun quiesce(c: Context) {
        val fa = c.applicationContext as? app.fds.FdsApp ?: throw IllegalStateException("FDS 尚未准备好")
        fa.runner.stopAll()   // 停止异常不吞：抛出就不装
        // 等所有已入场的任务和工具线程真实退出（取消信号不算）
        if (!UpgradeGate.awaitIdle(QUIESCE_MS)) throw IllegalStateException("正在进行的操作未能在 30 秒内真正结束，这次未安装")
        if (JournalScan.anyUnknown(app.fds.core.kernel.fs.FsProgram.txDir(c)))
            throw IllegalStateException("有文件操作的结果尚未核实（或账本损坏），先处理后再装")
    }

    private fun snapshot(c: Context) = Recovery.Pair2(snap(c,PairRelease.HOST),snap(c,PairRelease.WORKER))

    private class AndroidInstaller(private val c: Context) : InstallerPort {
        private val pi = c.packageManager.packageInstaller
        override fun ownSessions() = pi.mySessions.map { it.sessionId }.toSet()
        private fun params() = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        override fun createParent() = pi.createSession(params().apply { setMultiPackage() })
        override fun createChild(pkg: String) = pi.createSession(params().apply { setAppPackageName(pkg) })
        override fun abandon(id: Int) = pi.abandonSession(id)
        override fun open(id: Int): InstallSession {
            val session = pi.openSession(id)
            return object : InstallSession {
                override fun openWrite(name: String, bytes: Long) = session.openWrite(name,0L,bytes)
                override fun fsync(out: java.io.OutputStream) = session.fsync(out)
                override fun addChild(id: Int) = session.addChildSessionId(id)
                override fun commit(tx: String) {
                    val intent = Intent(ACTION_RESULT).setComponent(ComponentName(c,PairInstallReceiver::class.java))
                        .putExtra("tx",tx)
                    val callback = PendingIntent.getBroadcast(c,id,intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    session.commit(callback.intentSender)
                }
                override fun close() = session.close()
            }
        }
    }

    @Synchronized fun discard(plan: Plan) {
        if (tickets.discard(plan)) plan.dir.deleteRecursively()
    }

    @Synchronized fun install(c: Context, plan: Plan) {
        tickets.consume(plan)
        try { installConsumed(c, plan) } finally { runCatching { plan.dir.deleteRecursively() } }
    }

    private fun installConsumed(c: Context, plan: Plan) {
        val m = plan.manifest
        val pin = BuildConfig.FDS_WORKER_CERT_SHA256
        check(BuildConfig.FDS_WORKER_PRODUCTION) { "当前版本不使用配对更新" }
        if (plan.hostFile == null && plan.workerFile == null) return
        val port = AndroidInstaller(c)
        val store = object : UpdateStateStore {
            override fun read() = readState(c)
            override fun replace(p: Properties) = writeState(c,p)
        }
        check(!UpgradeGate.closed && pending(c) == null && port.ownSessions().isEmpty()) { "请先核实之前的安装" }
        UpgradeGate.close(c)
        try {
            quiesce(c)
            checkAllowed(c,m)
            for ((a,f) in listOf(m.host to plan.hostFile,m.worker to plan.workerFile))
                if (f != null && !PairApkIdentity.verify(c,f,a,pin)) error("安装包身份复核未通过：" + a.packageName)
        } catch (e: Exception) {
            if (pending(c) == null && port.ownSessions().isEmpty()) UpgradeGate.open(c)
            throw e
        }
        PairTransaction(port,store,InstalledPackages { snapshot(c) }).submit(
            plan.tx,m,plan.base,MIN_SEQUENCE,plan.hostFile,plan.workerFile) { UpgradeGate.open(c) }
    }

    @Synchronized fun receipt(c: Context, tx: String?, id: Int, confirm: Intent?) {
        val p = pending(c) ?: return
        if (!PairTransaction.matches(p,tx,id)) return
        if (confirm == null) reconcile(c)
        else if (p.getProperty("pending.status") == "committing" &&
            id in AndroidInstaller(c).ownSessions()) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------- 核实与恢复（全部在同一把锁里） ----------
    private fun clearPending(c: Context, p: Properties) {
        p.stringPropertyNames().filter { it.startsWith("pending.") }.forEach { p.remove(it) }
        writeState(c, p)   // 写失败就抛出：待定保留、闸门不开
        File(dir(c), "dl").deleteRecursively()
        UpgradeGate.open(c)
    }

    /** 放弃本应用列出的会话；全部确认已不存在才返回 true。 */
    private fun abandonAll(c: Context, ids: List<Int>) =
        PairTransaction.cleanup(AndroidInstaller(c),ids)

    /**
     * 回执或重启后调用（也在同一把锁里）。
     * 无待定事务：本应用还有孤儿会话就先清理（未提交过），全部清完才开闸。
     * preparing：从未提交，放弃记录的会话，清完才开闸。
     * committing/unknown：会话还在就等；结束后用 Recovery.classify 按安装前后快照精确判定。
     */
    @Synchronized fun reconcile(c: Context): String {
        try { readState(c) } catch (e: StateCorrupt) { return e.message ?: "" }
        val store = object : UpdateStateStore {
            override fun read() = readState(c)
            override fun replace(p: Properties) = writeState(c, p)
        }
        val gate = object : GatePort {
            override val closed get() = UpgradeGate.closed
            override fun open() = UpgradeGate.open(c)
        }
        return PairReconciler(AndroidInstaller(c), store, InstalledPackages { snapshot(c) },
            { SecureComponent.state(c) == SecureComponent.State.READY }, gate,
            { File(dir(c), "dl").deleteRecursively() }).run()
    }

    /** 用户放弃还在系统里的安装事务（只动本应用自己的会话），然后重新核实。 */
    @Synchronized fun abandon(c: Context, expectedTx: String?): String {
        val p = pending(c) ?: return "这次安装已结束"
        check(expectedTx != null && p.getProperty("pending.tx") == expectedTx) { "安装已变化，请重新核对" }
        val ids = (p.getProperty("pending.sessions").orEmpty().split(',') + listOf(p.getProperty("pending.session").orEmpty())).mapNotNull { it.toIntOrNull() } +
            c.packageManager.packageInstaller.mySessions.map { it.sessionId }
        abandonAll(c, ids.distinct())
        return reconcile(c)
    }

    /** 结果不明时，由用户确认解除：不写 floor（不把不明结果当成功），只提高全局上限、清待定、开闸。 */
    @Synchronized fun acknowledgeUnknown(c: Context, expectedTx: String?) {
        val p = readState(c)
        check(expectedTx != null && p.getProperty("pending.tx") == expectedTx &&
            p.getProperty("pending.status") == "unknown") { "安装已变化，请重新核对" }
        if (c.packageManager.packageInstaller.mySessions.isNotEmpty()) throw IllegalStateException("系统中仍有未结束的安装，请先点击「放弃未结束的安装」")
        p.setProperty("high.host", maxOf(high(p, "host"), installedVersion(c, PairRelease.HOST)).toString())
        p.setProperty("high.worker", maxOf(high(p, "worker"), installedVersion(c, PairRelease.WORKER)).toString())
        clearPending(c, p)
    }

    /**
     * 只有记录确实损坏、且系统里没有本应用的安装会话时，由用户确认重建。
     * 以当前已装版本为下限（历史 floor 丢失，界面已告知），旧文件留档。有效记录一律不覆盖。
     */
    @Synchronized fun rebuildState(c: Context, expected: ByteArray): String {
        try { readState(c); return "更新记录是好的，不需要重建" } catch (e: StateCorrupt) { check(expected.contentEquals(e.original)) { "记录已变化，请重新核对" } }
        if (c.packageManager.packageInstaller.mySessions.isNotEmpty()) return "系统里还有未结束的安装，先等它结束"
        // 先复制留档（原件不动），再用原子替换写新记录：中途失败时原件仍在，重启仍是“损坏”而不是“首次安装”
        val bad = stateFile(c)
        try { UpdateRecord.archiveCorrupt(bad, expected, AndroidInstaller(c)) }
        catch (e: Exception) { return "损坏的记录未能留档，没有重建" }
        val p = Properties()
        p.setProperty("high.host", installedVersion(c, PairRelease.HOST).toString())
        p.setProperty("high.worker", installedVersion(c, PairRelease.WORKER).toString())
        check(AndroidInstaller(c).ownSessions().isEmpty() && bad.readBytes().contentEquals(expected))
        writeState(c, p)
        UpgradeGate.open(c)
        return "更新记录已重建（以当前已装版本为下限，之前的历史下限已丢失）"
    }
}

/** 安装结果判定（纯逻辑）：两包都精确等于目标才成功；两包都精确等于安装前才算没发生；其余不明。 */
internal object Recovery {
    enum class Result { SUCCESS, CANCELLED, UNKNOWN }
    /** version=0 表示未安装；sha=null 表示已安装但读不出内容。 */
    data class Snap(val version: Long, val sha: String?) {
        fun wire() = "$version:" + (sha ?: "?")
        companion object {
            val MISSING = Snap(0, "-")
            fun parse(s: String?): Snap {
                val v = s?.substringBefore(':')?.toLongOrNull() ?: throw IllegalStateException("快照缺失")
                val h = s.substringAfter(':')
                return Snap(v, if (h == "?") null else h)
            }
        }
    }
    data class Pair2(val host: Snap, val worker: Snap)

    fun classify(target: Pair2, base: Pair2, now: Pair2, workerIdentityOk: Boolean, floorConflict: Boolean): Result {
        if (now.host.sha == null || now.worker.sha == null || base.host.sha == null || base.worker.sha == null) return Result.UNKNOWN
        if (now == target) return if (workerIdentityOk && !floorConflict) Result.SUCCESS else Result.UNKNOWN
        if (now == base) return Result.CANCELLED
        return Result.UNKNOWN
    }
}

/** 系统安装事务回执（显式组件，不导出）：只认当前待定事务；需要确认就弹系统确认页。 */
class PairInstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != PairUpdater.ACTION_RESULT) return
        val tx = i.getStringExtra("tx")
        val id = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1)
        val needsAction = i.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE) ==
            PackageInstaller.STATUS_PENDING_USER_ACTION
        @Suppress("DEPRECATION")
        val confirm = if (needsAction) i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return else null
        val result = goAsync()
        Thread {
            try { PairUpdater.receipt(c.applicationContext,tx,id,confirm) }
            catch (e: Exception) { android.util.Log.e("FDS-PairUpdate","receipt failed",e) }
            finally { result.finish() }
        }.start()
    }
}
