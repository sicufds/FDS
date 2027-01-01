package app.fds.core.kernel.fs

import android.content.Context
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.device.PySandbox
import app.fds.tools.files.FsGuard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File

/** 运行时把「程序」交给内核的接口（AgentLoop 不依赖 Android）。 */
interface ProgramHost {
    class DryRun(val manifest: FsTx.Manifest?, val output: String, val error: String, val problems: List<String>)
    fun dryRun(code: String, isCancelled: () -> Boolean): DryRun
    fun card(m: FsTx.Manifest): String = FsTx.card(m)
    /** 展示审批前固定当前任务句柄和停止代数；审批回调只用这一份，不重新读新任务的。 */
    class Pin(val handle: app.fds.core.kernel.grant.TaskHandle?, val epoch: Long)
    fun pin(): Pin = Pin(null, -1)
    /** 用户刚批准了这份清单：凭审批前固定的句柄申请一张单次提交许可。失败返回 null。 */
    fun authorize(m: FsTx.Manifest, pin: Pin): app.fds.core.kernel.grant.CommitPermit? = null
    fun apply(m: FsTx.Manifest, permit: app.fds.core.kernel.grant.CommitPermit, isCancelled: () -> Boolean): FsTx.Result
    /** 撤回最近一次执行的清单；没有可撤回的返回 null。由内核直接做，不经过 AI。 */
    fun undoLast(): Pair<Int, List<String>>? = null
}

/**
 * 程序即行动·文件地基的安卓一侧：
 * 预演时只开放只读的系统调用（列目录、看大小、算指纹、读内容），程序只能交出一份清单；
 * 执行时不再运行程序，只按清单动手，账本存在 FDS 自己的目录里，可以撤回。
 */
class FsProgram(context: Context, private val task: app.fds.core.kernel.grant.TaskHandle? = null) : ProgramHost {
    private val ctx = context.applicationContext
    /** 替哪个智能体做：用它自己的文件范围。程序在别的线程里回来问，也不会变。 */
    private val who = (task?.subject as? app.fds.core.kernel.grant.Subject.LocalAgent)?.runtimeId?.takeIf { it.startsWith("role:") }?.let { app.fds.Principals.localId(it.removePrefix("role:")) } ?: app.fds.tools.files.FsScope.now
    private fun <T> mine(block: () -> T): T = app.fds.tools.files.FsScope.on(who, block)

    companion object {
        const val TIMEOUT_MS = 120_000L
        const val MAX_CALLS = 6000
        const val MAX_READ = 10L * 1024 * 1024

        fun txDir(c: Context): File = File(c.applicationContext.filesDir, "fstx").also { it.mkdirs() }
        fun lastJournal(c: Context): File? = txDir(c).listFiles { f -> f.name.endsWith(".jsonl") }?.maxByOrNull { it.lastModified() }
    }

    private fun root(): File = FsGuard.root().canonicalFile

    private fun ok(data: JsonObject): String = buildJsonObject { put("ok", true); put("data", data) }.toString()
    private fun fail(msg: String): String = buildJsonObject { put("ok", false); put("message", msg) }.toString()

    /**
     * 用户授权的文件范围（A01）：「部分文件夹」模式下只能碰允许的顶层文件夹。
     * 预演读、验证、提交、撤回都用同一个检查。
     */
    private fun scope(rel: String): String? = mine { within(rel) }
    private fun within(rel: String): String? {
        val r = FsTx.norm(rel)
        val mode = FsGuard.mode(ctx)
        if (mode !in setOf("all", "folders")) return "用户未允许该智能体使用手机文件"
        if (r.isNotEmpty()) try {
            app.fds.tools.files.PhonePaths.resolve(root(), r, mode,
                if (mode == "folders") FsGuard.folders(ctx) else emptySet())
        } catch (e: Exception) {
            return e.message ?: "文件路径不在允许范围内"
        }
        return null
    }

    /** 只读系统调用：路径必须在手机存储里、不碰禁区、在授权范围内。列根目录只给名字。 */
    private fun file(rel: String, preview: Boolean = false, allowRoot: Boolean = false): File {
        val r = FsTx.norm(rel)
        mine { FsGuard.requireOn(ctx) }
        if (r.isEmpty()) {
            // 独立 worker 预演：根目录只能列出（子项再逐个过滤），不能 stat/读
            if (preview && !allowRoot) throw IllegalArgumentException("预演不能直接读取根目录")
            return root()
        }
        FsTx.forbidden(r)?.let { throw IllegalArgumentException(it) }
        scope(r)?.let { throw IllegalArgumentException(it) }
        val base = root()
        if (!FsTx.inside(base, r)) throw IllegalArgumentException("路径超出手机存储范围")
        val resolved = File(base, r).canonicalFile
        val actual = resolved.relativeTo(base).invariantSeparatorsPath
        FsTx.forbidden(actual)?.let { throw IllegalArgumentException(it) }
        scope(actual)?.let { throw IllegalArgumentException(it) }
        // 1.9.143：交给独立 worker 的每个真实资源，按规范化后的实际顶层对象向统一授权库核对“读+交付给预演”
        if (preview) {
            val h = task ?: throw IllegalArgumentException("没有任务授权")
            if (actual.isEmpty() || !app.fds.core.kernel.grant.Grants.store.previewReadAllowed(h, "file.read:" + actual.substringBefore('/')))
                throw IllegalArgumentException("这次任务未授权把「" + actual.substringBefore('/') + "」交给预演程序")
        }
        return resolved
    }

    override fun dryRun(code: String, isCancelled: () -> Boolean): ProgramHost.DryRun {
        // 正式 worker profile 下只走同一已绑定任务的独立 worker，任何异常都拒绝，绝不退回共享 UID 的 PySandbox
        val isolated = ctx.packageName == "app.fds.android.securitytest" || app.fds.BuildConfig.FDS_WORKER_PRODUCTION
        // The experiment replaces the interpreter only; it uses the same
        // read-only adapter, manifest parser and validation as the existing path.
        if (isolated) {
            // 无任务句柄、无预演用途授权就直接失败，不降级到共享 UID 的老路径
            val h = task
            if (h == null || !app.fds.core.kernel.grant.Grants.store.previewLive(h))
                return ProgramHost.DryRun(null, "", "没有预演授权，程序未运行", emptyList())
            return dryRunWith(code, isCancelled, true, null)
        }
        // B01：旧生产路径的临时目录暂保留，直到独立运行器通过验收。
        val ws = File(ctx.cacheDir, "fds_preview_" + System.nanoTime()).also { it.mkdirs() }
        try { return dryRunWith(code, isCancelled, false, ws) } finally { ws.deleteRecursively() }
    }

    private fun dryRunWith(code: String, isCancelled: () -> Boolean, isolated: Boolean,
                           ws: File?): ProgramHost.DryRun {
        val source = code + "\n\nimport phone.files as _fds_files\n_fds_files._flush()\n"
        var manifest: JsonArray? = null
        var calls = 0
        val inner: (String, String) -> String = preview@{ tool, argText ->
            if (tool == "__say") return@preview ok(JsonObject(emptyMap()))
            if (++calls > MAX_CALLS) return@preview fail("程序读的次数过多（超过 $MAX_CALLS 次）")
            val a = try { Json.parseToJsonElement(argText) as? JsonObject } catch (e: Exception) { null } ?: return@preview fail("参数格式不对")
            val path = (a["path"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            try {
                when (tool) {
                    "__fs_list" -> {
                        val f = file(path, isolated, allowRoot = true)
                        val items = f.listFiles()?.sortedBy { it.name }?.take(3000) ?: emptyList()
                        ok(buildJsonObject {
                            put("items", buildJsonArray {
                                for (x in items) {
                                    val child = listOf(FsTx.norm(path), x.name)
                                        .filter { it.isNotEmpty() }.joinToString("/")
                                    // A root listing must not expose metadata from other folders.
                                    val safe = try { file(child, isolated) } catch (_: Exception) { continue }
                                    addJsonObject { put("name", x.name); put("dir", safe.isDirectory); put("size", if (safe.isFile) safe.length() else 0L); put("mtime", safe.lastModified()) }
                                }
                            })
                        })
                    }
                    "__fs_stat" -> {
                        val f = file(path, isolated)
                        ok(buildJsonObject { put("exists", f.exists()); put("dir", f.isDirectory); put("size", if (f.isFile) f.length() else 0L); put("mtime", f.lastModified()) })
                    }
                    "__fs_hash" -> {
                        val f = file(path, isolated)
                        if (!f.isFile) fail("不是文件：$path") else {
                            val md = java.security.MessageDigest.getInstance("SHA-256")
                            f.inputStream().use { s ->
                                val b = ByteArray(65536)
                                var total = 0L
                                while (true) {
                                    if (isCancelled()) throw IllegalStateException("预演已取消")
                                    val n = s.read(b)
                                    if (n < 0) break
                                    if (n == 0) throw IllegalStateException("读取没有进展")
                                    total += n
                                    if (isolated && total > 64L * 1024 * 1024)
                                        throw IllegalArgumentException("文件超过本次预演哈希上限")
                                    md.update(b, 0, n)
                                }
                            }
                            ok(buildJsonObject { put("sha256", md.digest().joinToString("") { "%02x".format(it) }) })
                        }
                    }
                    "__fs_read" -> {
                        val f = file(path, isolated)
                        if (!f.isFile) fail("不是文件：$path")
                        else {
                            val limit = if (isolated) 65536L else MAX_READ
                            if (f.length() > limit) fail("文件过大，超过本次预演读取上限")
                            else {
                                val out = java.io.ByteArrayOutputStream()
                                f.inputStream().use { input ->
                                    val buf = ByteArray(8192)
                                    while (true) {
                                        if (isCancelled()) throw IllegalStateException("预演已取消")
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        if (n == 0 || out.size().toLong() + n > limit)
                                            throw IllegalArgumentException("文件超过本次预演读取上限")
                                        out.write(buf, 0, n)
                                    }
                                }
                                ok(buildJsonObject { put("b64", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)) })
                            }
                        }
                    }
                    "__fs_manifest" -> {
                        val ops = a["ops"] as? JsonArray
                        if (ops == null || (isolated && (manifest != null || ops.size > FsTx.MAX_OPS)))
                            fail("变更清单无效")
                        else { manifest = ops; ok(JsonObject(emptyMap())) }
                    }
                    else -> fail("预演里只能用 phone.files（$tool 尚未接入新地基）")
                }
            } catch (e: Exception) { fail((e.message ?: e.javaClass.simpleName).take(160)) }
        }
        // 结果交付前再查一次：任务停止/过期/撤销后不再把数据交给 worker
        val readOnly: (String, String) -> String = { tool, argText ->
            val r = inner(tool, argText)
            if (isolated && (task == null || !app.fds.core.kernel.grant.Grants.store.previewLive(task))) fail("任务授权已结束，结果不交付") else r
        }
        val j = if (isolated) {
            app.fds.core.isolation.SeparatePythonFilePreview.run(
                ctx, requireNotNull(task), source, PhoneLib.INIT, PhoneLib.PY, readOnly, isCancelled)
        } else {
            val work = requireNotNull(ws)
            val pkg = File(work, "phone").also { it.mkdirs() }
            File(pkg, "__init__.py").writeText(PhoneLib.INIT)
            File(pkg, "files.py").writeText(PhoneLib.PY)
            File(work, "_fds_program.py").writeText(source)
            PySandbox.run(ctx, work.path, "_fds_program.py", TIMEOUT_MS, readOnly, isCancelled)
        }
        val out = j.optString("output", "")
        val err = listOf("error", "where", "source_line").map { j.optString(it, "") }.filter { it.isNotEmpty() }.joinToString(" · ")
        val m = manifest?.let { FsTx.parse(it) }
        if (!j.optBoolean("ok") || m == null) return ProgramHost.DryRun(null, out, err.ifEmpty { "程序未运行完成，未提交变更清单" }, emptyList())
        val problems = if (m.ops.isEmpty()) emptyList() else FsTx.validate(m, root(), ::scope)
        return ProgramHost.DryRun(m, out, "", problems)
    }

    override fun pin(): ProgramHost.Pin = ProgramHost.Pin(task, task?.epoch ?: -1)

    // 1.9.142：只用审批前固定的句柄；停止代数变了或租约过期就拒绝，不自动续租、不复活
    override fun authorize(m: FsTx.Manifest, pin: ProgramHost.Pin): app.fds.core.kernel.grant.CommitPermit? {
        val g = app.fds.core.kernel.grant.Grants
        val h = pin.handle ?: return null
        if (pin.handle !== task || h.epoch != pin.epoch || g.epoch() != pin.epoch) return null   // 句柄、审批前代数、实时代数三者必须一致
        return g.store.authorizeCommit(h, h.epoch, m.fingerprint, FsTx.writeKeys(m))
    }

    // 直接执行清单不经过工具协调器，所以自己登记升级入场：安装期间拒绝，执行中安装会等它真正结束
    override fun apply(m: FsTx.Manifest, permit: app.fds.core.kernel.grant.CommitPermit, isCancelled: () -> Boolean): FsTx.Result {
        if (!app.fds.update.UpgradeGate.tryEnter()) return FsTx.Result(0, 0, "正在安装更新，未执行")
        try { return synchronized(app.fds.update.JournalScan) { applyAdmitted(m, permit, isCancelled) } } finally { app.fds.update.UpgradeGate.exit() }
    }

    private fun applyAdmitted(m: FsTx.Manifest, permit: app.fds.core.kernel.grant.CommitPermit, isCancelled: () -> Boolean): FsTx.Result {
        mine { FsGuard.requireOn(ctx) }
        // 有「结果不明」且涉及同一顶层文件夹的旧操作没核对，就不动手（普通聊天不受影响）
        val paths = m.ops.flatMap { listOf(it.path, it.to) }.filter { it.isNotEmpty() }
        val blocking = try { app.fds.update.JournalScan.unresolved(txDir(ctx)).filter { app.fds.update.JournalScan.conflicts(it, paths) } } catch (e: Exception) { null }
        if (blocking == null || blocking.isNotEmpty())
            return FsTx.Result(0, 0, "之前有涉及这些文件夹的操作结果不明，请先在「本机」里核对；这次未执行")
        val g = app.fds.core.kernel.grant.Grants
        val journal = File(txDir(ctx), System.currentTimeMillis().toString() + "_" + m.fingerprint.take(16) + "_" + java.util.UUID.randomUUID() + ".jsonl")
        val gate = object : FsTx.Gate {
            override fun start() = g.epoch() == permit.epoch && g.store.start(permit)   // 实时停止代数
            override fun check(resourceKey: String) = g.epoch() == permit.epoch && g.store.check(permit, resourceKey)
            override fun close(outcome: app.fds.core.kernel.grant.Outcome) = g.store.close(permit, outcome)
        }
        return FsTx.apply(m, permit, gate, root(), journal, trashDest = { f ->
            val rel = f.canonicalPath.removePrefix(root().path).trimStart('/')
            app.fds.RecycleBudget.destination(FsGuard.recycleDir(ctx), f, rel, app.fds.StorageUsage.RECYCLE_CAP)
        }, scope = ::scope, isCancelled = isCancelled)
    }

    /** 撤回最近一次执行的清单。 */
    override fun undoLast(): Pair<Int, List<String>>? {
        mine { FsGuard.requireOn(ctx) }
        if (!app.fds.update.UpgradeGate.tryEnter()) return 0 to listOf("当前不能撤回")
        try {
            synchronized(app.fds.update.JournalScan) {
                val j = lastJournal(ctx) ?: return null
                // 最新一份是已接管的损坏记录：明确告知不能撤回，也不静默转向更早的事务
                if (app.fds.update.JournalScan.isAcceptedCorrupt(txDir(ctx), j))
                    return 0 to listOf("最近一次的操作记录已损坏（你已接管），不能据此撤回")
                if (app.fds.update.JournalScan.anyUnknown(txDir(ctx))) return 0 to listOf("请先核对未完成的文件操作")
                if (FsTx.fullyUndone(j)) return null
                return FsTx.undo(root(), j)
            }
        } finally { app.fds.update.UpgradeGate.exit() }
    }

}
