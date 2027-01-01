package app.fds

import android.content.Context
import app.fds.core.execution.RequestCoordinator
import app.fds.core.kernel.fs.PhoneSwap
import app.fds.tools.files.FsGuard
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 1.9.66 撤回：AI 改、写、删、覆盖任何文件之前，FDS 先自动备份一份。
 * 不管是 FDS 自己的 AI 还是通过连接接进来的别家 AI（都走 RequestCoordinator），都能一键回到改之前。
 * 备份在应用私有目录 undo/，最多保留 60 条并按用户设置限制总量。
 */
object UndoLog {
    data class Entry(val id: Int, val time: Long, val tool: String, val path: String, val shown: String, val existed: Boolean, var undone: Boolean, val group: Int, val createdHash: String? = null,
        /** 移动：原来在哪。撤回就是移回去，不用另存一份内容，整个文件夹也能撤回。 */ val from: String? = null,
        /** 覆盖手机文件：旧内容存在哪一条手机备份里（[app.fds.core.kernel.fs.PhoneDirect]）。 */ val phone: String? = null,
        /** 谁改的，见 [Doer]。旧记录没有。 */ val by: String? = null)

    private const val MAX_ENTRIES = 60
    private const val MB = 1024L * 1024

    // 1.9.80：备份多大由用户自己定（视频动不动就几个 G）。-1 = 自动（只看手机剩余空间），0 = 关闭，其它 = 单次最多多少 MB
    const val KEY_LIMIT = "undo_limit_mb"
    val LIMIT_CHOICES = listOf(-1L to "自动", 150L to "150MB", 1024L to "1GB", 5120L to "5GB", 0L to "关闭")
    fun limitMb(ctx: Context): Long = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getLong(KEY_LIMIT, -1L)
    fun setLimitMb(ctx: Context, v: Long) { ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putLong(KEY_LIMIT, v).apply() }
    fun freeBytes(ctx: Context): Long = try { File(ctx.applicationContext.filesDir, "undo").also { it.mkdirs() }.usableSpace } catch (e: Exception) { 0L }

    /** 这么大的东西现在能不能备份；不能就返回原因。无论怎么设，都要给手机留足空间（备份后至少还剩 1GB）。 */
    fun cannotBackup(ctx: Context, bytes: Long): String? {
        val lim = limitMb(ctx)
        if (lim == 0L) return "您已在「撤回改动」中关闭备份"
        if (lim < 0 && bytes > totalCap(ctx, 0)) return "超过自动备份额度（当前上限 " + (totalCap(ctx, 0) / MB) + "MB，可在「存储与数据」中调整）"
        if (lim > 0 && bytes > lim * MB) return "有 " + (bytes / MB) + "MB，超过您设的 " + lim + "MB"
        if (freeBytes(ctx) - bytes < 1024 * MB) return "手机剩余空间不足（备份后将低于 1 GB）"
        return null
    }

    /** 所有备份加起来最多占多少：自动时不超过「剩余空间 + 已占用」的三分之一，设了上限就是上限的 3 倍。 */
    private fun totalCap(ctx: Context, used: Long): Long {
        val lim = limitMb(ctx)
        // 1.9.161：自动模式再加一个 2GB 的硬上限（以前是剩余空间的三分之一，大手机上能涨到十几 GB）
        // 1.9.190：自动模式再收紧——剩余空间的 5%，最少 100MB、最多 500MB（以前最多 2GB，空间紧的手机吃不消）
        return if (lim > 0) maxOf(lim * MB * 3, 100 * MB) else autoCap(freeBytes(ctx) + used)
    }
    /** 自动模式的备份总上限（纯函数，有测试）。 */
    fun autoCap(freePlusUsed: Long): Long = (freePlusUsed / 20).coerceIn(100 * MB, 500 * MB)
    private val lock = Any()
    /** code.exec 跑的是不是 Python：没写 main（默认 _run.py）或 main 以 .py 结尾。 */
    fun isPython(a: JsonObject): Boolean {
        val main = (a["main"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return main.isEmpty() || main.endsWith(".py")
    }
    /** V2 对象存储按总上限清理（保护正在做的任务）。 */
    fun enforceV2(ctx: Context): Long = try {
        val store = app.fds.tools.device.PythonUndo.store(ctx)
        val cur = app.fds.core.kernel.grant.Grants.current?.taskId
        store.enforce(totalCap(ctx, 0), setOfNotNull(cur))
    } catch (e: Throwable) { 0L }

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "undo").also { it.mkdirs() }
    private fun index(ctx: Context) = File(dir(ctx), "index.json")
    private fun bak(ctx: Context, id: Int) = File(dir(ctx), "$id.bak")
    private fun bakDir(ctx: Context, id: Int) = File(dir(ctx), "$id.dir")
    /** 1.9.166：磁盘上已有的备份编号（含索引里已经没有的残留）。 */
    private fun diskIds(ctx: Context): List<Int> = (dir(ctx).listFiles() ?: emptyArray()).mapNotNull { f ->
        if (f.name.endsWith(".bak") || f.name.endsWith(".dir")) f.name.substringBefore('.').toIntOrNull() else null }
    /** 新备份的编号：以前只看索引，和索引外的残留备份撞号会报「存在未核实的备份」，永远跑不了代码。 */
    private fun nextId(ctx: Context, list: List<Entry>): Int = maxOf(list.maxOfOrNull { it.id } ?: 0, diskIds(ctx).maxOrNull() ?: 0) + 1
    /** 删掉索引里已经没有的备份（撤回用不到，只占空间）。返回释放的字节。 */
    fun cleanOrphans(ctx: Context): Long = synchronized(lock) {
        val known = try { readIndex(ctx).map { it.id }.toSet() } catch (e: Exception) { return 0L }
        var freed = 0L
        for (id in diskIds(ctx).distinct()) if (id !in known) {
            freed += size(ctx, id)
            runCatching { bak(ctx, id).delete(); bakDir(ctx, id).deleteRecursively() }
        }
        freed
    }
    /** 用户在「存储与数据」里改了上限后立刻按新上限清理，不用等下一次备份。 */
    fun enforceNow(ctx: Context): Long = synchronized(lock) {
        val before = (dir(ctx).listFiles() ?: emptyArray()).sumOf { if (it.isDirectory) it.walkTopDown().filter { f -> f.isFile }.sumOf { f -> f.length() } else it.length() }
        try { retain(ctx, readIndex(ctx), emptySet()) } catch (e: Exception) { }
        enforceV2(ctx)
        val after = (dir(ctx).listFiles() ?: emptyArray()).sumOf { if (it.isDirectory) it.walkTopDown().filter { f -> f.isFile }.sumOf { f -> f.length() } else it.length() }
        maxOf(0L, before - after)
    }
    private fun size(ctx: Context, id: Int): Long = bakDir(ctx, id).let { d -> if (d.isDirectory) d.walkTopDown().filter { it.isFile }.sumOf { it.length() } else bak(ctx, id).length() }
    /** 上一次跑代码前为什么没拍快照（空 = 拍了或不需要）；AgentLoop 会把它告诉 AI 和用户。 */
    @Volatile var lastSkip: String = ""
    /** 哪些工具会动哪个文件：(文件, 给人看的路径)。不动文件的返回空。 */
    fun targets(ctx: Context, toolId: String, a: JsonObject): List<Pair<File, String>> {
        fun s(k: String): String {
            val value = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            return if (toolId.startsWith("fs.")) value else value.trim()
        }
        // repos/ 下是 GitHub 仓库，有 Git 自己的历史；在这里撤回反而会把仓库弄乱（本地和 GitHub 对不上），不备份
        fun ws(p: String): Pair<File, String>? = if (p.isEmpty() || p.trimStart('/').startsWith("repos/")) null else try {
            app.fds.tools.device.CodeWorkspace.resolve(ctx, p) to "工作区/$p"
        } catch (e: Exception) { null }
        fun phone(p: String): Pair<File, String>? = if (p.isEmpty()) null else try {
            app.fds.tools.files.FsGuard.resolve(ctx, p).let { it to it.absolutePath.removePrefix("/storage/emulated/0/") }
        } catch (e: Exception) { null }
        return when (toolId) {
            "code.write", "code.edit" -> listOfNotNull(ws(s("path")))
            "code.rm" -> ((a["paths"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()).mapNotNull { ws(it.trim()) }
            "fs.write", "fs.edit", "fs.picture_write" -> listOfNotNull(phone(s("path")))
            // 移动由 recordMove 自己记：只记从哪到哪，不复制内容
            "fs.copy" -> listOfNotNull(phone(s("to")))
            "web.call" -> listOfNotNull(ws(s("save_to")))
            "ws.export" -> {
                val names = ((a["names"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() } ?: emptyList()) +
                    listOfNotNull(s("name").takeIf { it.isNotEmpty() })
                val to0 = s("to")
                val to = if (names.size > 1 && !to0.endsWith("/")) "$to0/" else to0
                val toIsDir = try { app.fds.tools.files.FsGuard.resolve(ctx, to).isDirectory } catch (e: Exception) { false }
                names.distinct().mapNotNull { n -> phone(app.fds.tools.files.DataFiles.destName(to, n.substringAfterLast('/'), toIsDir)) }
            }
            else -> emptyList()
        }
    }

    /**
     * 1.9.125：强制备份（纲领「可逆工具备份失败就停」）。返回拒绝理由；null = 可以执行。
     * 备份过程出错（写不进去等）→ 拒绝；用户自己关了备份或超过他设的上限 → 照样执行，但记下「这次撤回不了」。
     */
    fun captureStrict(ctx: Context, toolId: String, a: JsonObject): String? {
        lastSkip = ""   // 上一次没备份的原因不能算到这一次头上
        // 1.9.167：撤回 V2——Python 由沙箱写前钩子逐个文件备份（UndoStore），不再拍整个文件夹。JS 保持原样。
        if (toolId == "code.exec" && isPython(a)) return null
        if (toolId == "code.exec") return try { synchronized(lock) { snapshotWs(ctx, "code.exec") }; null } catch (e: Throwable) {
            "工作区备份失败（" + (e.message ?: e.javaClass.simpleName).take(40) + "），为确保可撤回，未运行代码。请先清理手机空间，或在「撤回改动」中关闭备份。"
        }
        val ts = try { targets(ctx, toolId, a) } catch (e: Throwable) { emptyList() }
        var g: Int? = null
        for ((f, shown) in ts) {
            if (f.isDirectory) continue
            if (f.isFile && cannotBackup(ctx, f.length()) != null) { lastSkip = shown + " " + (cannotBackup(ctx, f.length()) ?: ""); continue }
            try {
                synchronized(lock) { val id = captureFile(ctx, f, shown, toolId, group = g); if (g == null) g = id }
            } catch (e: Throwable) {
                return "无法备份「" + shown.take(40) + "」（" + (e.message ?: e.javaClass.simpleName).take(40) + "），为确保可撤回，未执行修改。"
            }
        }
        return null
    }

    /** 工具真正执行前调用。一次调用动到的几个文件（比如移动的来源和去处）算一组，撤回时一起撤。出任何错都不影响工具本身（只供旧入口；核心路径用 captureStrict）。 */
    fun capture(ctx: Context, toolId: String, a: JsonObject) {
        // 1.9.76：跑代码会批量改、移、删工作区的文件，事先不知道动哪些：整个 files 文件夹先拍个快照
        if (toolId == "code.exec" && isPython(a)) return
        if (toolId == "code.exec") { try { synchronized(lock) { snapshotWs(ctx, "code.exec") } } catch (e: Throwable) { }; return }
        val ts = try { targets(ctx, toolId, a) } catch (e: Throwable) { emptyList() }
        var g: Int? = null
        for ((f, shown) in ts) try {
            if (f.isDirectory) continue
            if (f.isFile && cannotBackup(ctx, f.length()) != null) continue
            synchronized(lock) { val id = captureFile(ctx, f, shown, toolId, group = g); if (g == null) g = id }
        } catch (e: Throwable) { }
    }

    // Never open a concurrent creator's file for truncation or register it as ours.
    internal fun createPhone(ctx: Context, f: File, content: String): String = synchronized(lock) {
        val bytes = content.encodeToByteArray(throwOnInvalidSequence = true)
        require(bytes.size <= PhoneSwap.LIMIT && 0.toByte() !in bytes)
        fun checkPath() {
            check(RequestCoordinator.fileCallLive() && FsGuard.resolve(ctx, f.path) == f)
        }
        checkPath()
        val list = readIndex(ctx)
        val id = nextId(ctx, list)
        val parent = checkNotNull(f.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        checkPath()
        val hash = PhoneSwap.hash(bytes)
        createExclusive(f, bytes) {
            checkPath()
            list.add(Entry(id, System.currentTimeMillis(), "fs.write", f.path,
                f.relativeTo(FsGuard.root().canonicalFile).path, false, false, id, hash, by = Doer.now))
            retain(ctx, list, emptySet())
            checkPath()
        }
        check(PhoneSwap.hash(PhoneSwap.read(f)) == hash)
        "新建文件，可在「撤回改动」中撤回"
    }

    internal fun createExclusive(f: File, data: ByteArray, record: () -> Unit) {
        java.nio.file.Files.newOutputStream(f.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW,
            java.nio.file.StandardOpenOption.WRITE).use { out ->
            record()
            out.write(data)
        }
    }

    /** 移动或改名。先记下从哪到哪再动手；没动成就把这条记录去掉。撤回时移回原处。 */
    internal fun recordMove(ctx: Context, src: File, dst: File, tool: String = "fs.move", move: () -> Unit) = synchronized(lock) {
        fun rel(f: File) = if (inBin(ctx, f)) "回收站" else f.absolutePath.removePrefix("/storage/emulated/0/")
        val list = readIndex(ctx); val id = nextId(ctx, list)
        list.add(Entry(id, System.currentTimeMillis(), tool, dst.absolutePath, rel(src) + " → " + rel(dst), false, false, id, from = src.absolutePath, by = Doer.now))
        retain(ctx, list, emptySet())
        try { move() } catch (e: Throwable) {
            // 已经到了新位置的，记录留着
            if (src.exists() || !dst.exists()) runCatching { save(ctx, readIndex(ctx).filterNot { it.id == id }) }
            throw e
        }
    }

    /** 覆盖手机文件成功后记一条，指向手机备份。同一个任务多次改同一个文件只留第一条：撤回就是回到任务前。 */
    internal fun recordPhone(ctx: Context, tool: String, f: File, phoneId: String) = synchronized(lock) {
        val list = readIndex(ctx)
        if (list.any { it.phone == phoneId && !it.undone }) return@synchronized
        val id = nextId(ctx, list)
        list.add(Entry(id, System.currentTimeMillis(), tool, f.absolutePath, f.absolutePath.removePrefix("/storage/emulated/0/"), true, false, id, phone = phoneId, by = Doer.now))
        retain(ctx, list, emptySet())
    }

    /** 删除（进回收站）之后记一条：撤回就是从回收站放回原处。没记上也不要紧，回收站里还能恢复。 */
    internal fun recordDelete(ctx: Context, f: File, bin: File) = synchronized(lock) {
        val list = readIndex(ctx); val id = nextId(ctx, list)
        list.add(Entry(id, System.currentTimeMillis(), "fs.delete", bin.absolutePath, f.absolutePath.removePrefix("/storage/emulated/0/"), false, false, id, from = f.absolutePath, by = Doer.now))
        retain(ctx, list, emptySet())
    }
    private fun inBin(ctx: Context, f: File) = f.absoluteFile.parentFile == FsGuard.recycleDir(ctx).absoluteFile

    private fun undoMove(ctx: Context, e: Entry): String {
        val now = File(e.path); val old = File(checkNotNull(e.from))
        fun mine(f: File) = inBin(ctx, f) || FsGuard.resolve(ctx, f.path) == f
        if (runCatching { !mine(now) || !mine(old) }.getOrDefault(true)) return "权限已变化，未撤回"
        // 用户已经自己从回收站恢复了：算撤回过，不能让它挡住同一个任务里别的改动
        if (e.tool == "fs.delete" && !now.exists() && old.exists()) { val l = readIndex(ctx); l.firstOrNull { it.id == e.id }?.undone = true; save(ctx, l); return "已在原位置：" + e.shown }
        if (!now.exists()) return "未撤回：" + e.shown.substringAfter(" → ") + " 已不存在"
        if (old.exists()) return "未撤回：原位置已有同名文件"
        try { recordMove(ctx, now, old, "undo") { app.fds.core.kernel.fs.FsTx.moveSafely(now, old) } }
        catch (_: Exception) { return "未撤回：无法移回原位置" }
        val after = readIndex(ctx); after.firstOrNull { it.id == e.id }?.undone = true
        save(ctx, after)
        return "已移回：" + e.shown.substringBefore(" → ")
    }

    private fun undoPhone(ctx: Context, e: Entry): String {
        val msg = try { app.fds.core.kernel.fs.PhoneDirect.restore(ctx, checkNotNull(e.phone)) }
            catch (x: IllegalStateException) { return "未撤回：" + (x.message ?: "文件此后已被修改，或备份已清理").take(80) }
        catch (_: RuntimeException) { return "未撤回：备份已被清理" }
        val list = readIndex(ctx); list.firstOrNull { it.id == e.id }?.undone = true; save(ctx, list)
        return msg + "：" + e.shown
    }

    private fun matchesCreated(ctx: Context, e: Entry): Boolean {
        val hash = e.createdHash ?: return true
        return runCatching {
            val f = FsGuard.resolve(ctx, e.path)
            f.path == e.path && PhoneSwap.hash(PhoneSwap.read(f)) == hash
        }.getOrDefault(false)
    }

    /** One instance per tool execution. Exported files remain a single undo group. */
    internal class PhoneBatch(private val ctx: Context, private val tool: String) {
        private var group: Int? = null
        fun write(f: File, change: () -> Unit): String = synchronized(lock) {
            require(tool in PhoneOverwrite.tools)
            if (f.exists()) app.fds.tools.files.FsGuard.checkSize(f)
            val shown = f.absolutePath.removePrefix("/storage/emulated/0/")
            PhoneOverwrite.run(f, f.isFile && cannotBackup(ctx, f.length()) != null, {
                val id = captureFile(ctx, f, shown, tool, group = group)
                if (group == null) group = id
            }, { app.fds.tools.files.moveToRecycle(ctx, f, true) }, change)
        }
    }

    /** 备份一个文件现在的样子（调用方要持有 lock），返回新记录的编号。 */
    private fun captureFile(ctx: Context, f: File, shown: String, tool: String, keep: Set<Int> = emptySet(), group: Int? = null): Int {
        val list = readIndex(ctx)
        val id = nextId(ctx, list)
        val existed = f.isFile
        val backup = bak(ctx, id)
        check(!backup.exists() && !bakDir(ctx, id).exists()) { "存在未核实的备份，已停止" }
        if (existed) {
            try {
                check(cannotBackup(ctx, f.length()) == null) { "没有足够的备份额度" }
                f.copyTo(backup)
                check(backup.length() == f.length()) { "备份不完整" }
            } catch (e: Exception) { backup.delete(); throw e }
        }
        list.add(Entry(id, System.currentTimeMillis(), tool, f.absolutePath, shown, existed, false, group ?: id, by = Doer.now))
        try { retain(ctx, list, keep) }
        catch (e: Exception) { backup.delete(); throw e }
        return id
    }

    private fun wsFiles(ctx: Context): File? = try { app.fds.tools.device.CodeWorkspace.resolve(ctx, "files") } catch (e: Exception) { null }

    /** 把工作区 files 整个文件夹快照一份（调用方要持有 lock）。太大（超过 20MB）就不拍。 */
    private fun snapshotWs(ctx: Context, tool: String, keep: Set<Int> = emptySet(), group: Int? = null, at: File? = null): Int? {
        lastSkip = ""
        val root = at ?: wsFiles(ctx) ?: return null
        if (!root.isDirectory) return null
        val total = root.walkTopDown().onFail { _, e -> throw e }.filter { it.isFile }.sumOf { it.length() }
        cannotBackup(ctx, total)?.let { lastSkip = "工作区 files " + it; return null }
        val list = readIndex(ctx)
        // 和上一个快照相比什么都没变（连着跑了几次只读的代码）：不再重复拍
        val sig = root.path + "|" + root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path + ":" + it.length() + ":" + it.lastModified() }.sorted().joinToString("|").hashCode()
        val sigFile = File(dir(ctx), "last_sig")
        if (tool == "code.exec" && list.lastOrNull()?.let { it.tool == "code.exec" && !it.undone } == true &&
            (try { sigFile.readText() } catch (e: Exception) { "" }) == sig) return null

        val id = nextId(ctx, list)
        // 1.9.161：增量快照。以前每次跑代码都把整个 files 复制一份，几 GB 的模组包跑六次就占了 16GB。
        // 现在和上一个快照比：大小和修改时间都没变的文件只做硬链接（不占新空间），变了的才复制。
        // 链接只在两个备份之间，从不和工作区里的文件共用，所以工作区里原地改文件不会改到备份。
        val prev = list.lastOrNull { it.tool == "code.exec" && it.path == root.absolutePath && bakDir(ctx, it.id).isDirectory }?.let { bakDir(ctx, it.id) }
        val dest = bakDir(ctx, id)
        check(!dest.exists() && !bak(ctx, id).exists()) { "存在未核实的备份，已停止" }
        try {
            root.walkTopDown().onFail { _, e -> throw e }.forEach { src ->
                val rel = src.relativeTo(root).path
                val out = File(dest, rel)
                if (src.isDirectory) { check(out.mkdirs() || out.isDirectory); return@forEach }
                out.parentFile?.mkdirs()
                val old = prev?.let { File(it, rel) }
                val linked = old != null && old.isFile && old.length() == src.length() && old.lastModified() == src.lastModified() &&
                    try { java.nio.file.Files.createLink(out.toPath(), old.toPath()); true } catch (e: Throwable) { false }
                if (!linked) { src.copyTo(out, overwrite = true); out.setLastModified(src.lastModified()) }
            }
            list.add(Entry(id, System.currentTimeMillis(), tool, root.absolutePath, "工作区/files 整个文件夹", true, false, group ?: id, by = Doer.now))
            retain(ctx, list, keep)
        } catch (e: Exception) { dest.deleteRecursively(); throw e }
        try { sigFile.writeText(sig) } catch (e: Exception) { }
        return id
    }

    private fun retain(ctx: Context, list: MutableList<Entry>, keep: Set<Int>) {
        val sizes = list.associate { it.id to size(ctx, it.id) }
        val cap = totalCap(ctx, sizes.values.sum())
        val removed = UndoRetention.drop(list.map { it.id to it.group }, sizes, keep, MAX_ENTRIES, cap)
        save(ctx, list.filterNot { it.id in removed })
        for (id in removed) {
            // The new index is committed. Never roll back its backup on a cleanup error.
            runCatching { bak(ctx, id).delete(); bakDir(ctx, id).deleteRecursively() }
        }
    }

    fun load(ctx: Context): MutableList<Entry> = try { readIndex(ctx) }
        catch (_: Exception) { mutableListOf() }

    private fun readIndex(ctx: Context): MutableList<Entry> {
        check(index(ctx).length() <= 2L * MB) { "撤回索引过大，已停止" }
        val arr = JSONArray(index(ctx).takeIf { it.isFile }?.readText() ?: "[]")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val id = o.getInt("id")
            Entry(id, o.getLong("time"), o.getString("tool"), o.getString("path"), o.optString("shown", o.getString("path")),
                o.getBoolean("existed"), o.optBoolean("undone", false), o.optInt("group", id),
                if (o.has("createdHash")) o.getString("createdHash") else null,
                if (o.has("from")) o.getString("from") else null, if (o.has("phone")) o.getString("phone") else null, if (o.has("by")) o.getString("by") else null)
        }.filter { !it.path.contains("/code_ws/repos/") }.toMutableList()
    }

    private fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) arr.put(JSONObject().put("id", e.id).put("time", e.time).put("tool", e.tool).put("path", e.path)
            .put("shown", e.shown).put("existed", e.existed).put("undone", e.undone).put("group", e.group).put("createdHash", e.createdHash)
            .put("from", e.from).put("phone", e.phone).put("by", e.by))
        val tmp = File(dir(ctx), "index.tmp")
        try {
            val data = arr.toString().toByteArray()
            check(data.size <= 2L * MB)
            java.io.FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
            check(tmp.renameTo(index(ctx))) { "撤回索引写入失败" }
        } finally { runCatching { tmp.delete() } }
    }

    /**
     * 撤回一条（连同它同一组的）：原来有的文件恢复成改之前；原来没有的（AI 新建的）就删掉。
     * 动手前先把现在的样子备份成一组新记录——撤回本身也能再撤回。
     */
    fun undo(ctx: Context, id: Int): String = undoGroup(ctx, id, emptySet())

    private fun undoGroup(ctx: Context, id: Int, pending: Set<Int>): String = synchronized(lock) {
        val e0 = load(ctx).firstOrNull { it.id == id } ?: return "没有这条记录"
        if (e0.undone) return "该条改动已撤回"
        if (e0.from != null) return undoMove(ctx, e0)
        if (e0.phone != null) return undoPhone(ctx, e0)
        val members = load(ctx).filter { it.group == e0.group && !it.undone }.sortedByDescending { it.id }
        if (members.any { !matchesCreated(ctx, it) }) return "新建文件已变化或权限失效，未撤回"
        if (members.any { !it.existed && File(it.path).isDirectory }) return "未撤回：当时新建的是文件夹，如不需要可删除（进入回收站）"
        if (pending.isNotEmpty() && members.any { it.id !in pending }) return "改动组已变化，请重新核对"
        if (members.any { it.existed && !bakDir(ctx, it.id).isDirectory && !bak(ctx, it.id).isFile })
            return "缺少备份，已停止撤回"
        val keep = pending + members.map { it.id }
        // 先把这一组里每个文件现在的样子备份成同一组（给「再撤回」用）
        var g: Int? = null
        for (m in members.distinctBy { it.path }) try {
            val f = File(m.path)
            // 快照拍的是这条记录自己的工作区，不是现在正用着的那个：换了智能体再撤回，两者不是一个地方
            if (bakDir(ctx, m.id).isDirectory) { if (!f.isDirectory) return "该记录所属的工作区已不存在，未执行撤回"
                val nid = snapshotWs(ctx, "undo", keep, g, f) ?: return "当前快照超过额度，未执行撤回"; if (g == null) g = nid }
            else if (m.existed || f.isFile) { val nid = captureFile(ctx, f, m.shown, "undo", keep = keep, group = g); if (g == null) g = nid }
        } catch (x: Throwable) { return "无法保存撤回前的状态，未执行撤回" }
        val msgs = ArrayList<String>()
        val list = readIndex(ctx)
        // 中途停下时，已经恢复的也要记上
        try { for (m in members) {
            val f = File(m.path)
            val snap = bakDir(ctx, m.id)
            if (snap.isDirectory) {
                // 整个文件夹回到快照：之后新出现的文件删掉，改过的改回去
                f.deleteRecursively(); f.mkdirs()
                snap.copyRecursively(f, overwrite = true)
                msgs.add("工作区/files 已恢复至运行代码前的状态")
            } else if (m.existed) {
                val b = bak(ctx, m.id)
                if (!b.isFile) { msgs.add("备份已被清理：" + m.shown); continue }
                f.parentFile?.mkdirs()
                putBack(b, f)
                msgs.add("已恢复：" + m.shown)
            } else {
                if (!matchesCreated(ctx, m)) return "新建文件已变化或权限失效，未撤回"
                if (f.isFile && !f.delete()) return "无法删除新建文件"
                msgs.add("已删除 AI 新建的：" + m.shown)
            }
            list.firstOrNull { it.id == m.id }?.undone = true
        } } finally { save(ctx, list) }
        msgs.joinToString("；")
    }

    /** 把备份放回去：先在旁边写好再替换，写到一半断了，现在的文件还是完整的。 */
    private fun putBack(b: File, f: File) {
        val tmp = File(f.parentFile, ".undo-" + b.name + ".tmp")
        try { b.copyTo(tmp, overwrite = true); check(tmp.length() == b.length()); if (!tmp.renameTo(f)) b.copyTo(f, overwrite = true) } finally { tmp.delete() }
    }

    /** 清空全部撤回备份，返回释放的字节。 */
    fun clearAll(ctx: Context): Long = synchronized(lock) { app.fds.tools.device.PythonUndo.store(ctx).clear() }

    private const val KEY_TASK = "undo_task_start"
    private const val KEY_PLUGIN = "undo_plugin_start"

    /** 新任务开始时记下时间和是谁在做，给「撤回上个任务的全部改动」用。插件另记一份：它随时会跑，不能把智能体的任务顶掉。 */
    fun markTask(ctx: Context, by: String, plugin: Boolean = false) { val k = if (plugin) KEY_PLUGIN else KEY_TASK
        ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putLong(k, System.currentTimeMillis()).putString(k + "_by", by).apply()
    }
    private fun marked(ctx: Context, plugin: Boolean): Pair<Long, String>? { val k = if (plugin) KEY_PLUGIN else KEY_TASK
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); val t = p.getLong(k, 0L); val by = p.getString(k + "_by", null)
        return if (t <= 0L || by == null) null else t to by }

    /** Python 改的一个文件。它的备份另存一处，见 [UndoStore]。 */
    internal data class Py(val task: String, val path: String, val time: Long) { val key get() = task + "\n" + path }
    /** 一个任务里能撤回的全部改动。确认时看到的和真正撤回的必须是同一份。 */
    data class TaskSet(val ids: Set<Int>, val python: Set<String>) { val size get() = ids.size + python.size }
    internal fun pythonOf(tasks: List<UndoStore.Task>, since: Long, by: String): List<Py> =
        tasks.filter { t -> !t.undone && !t.remote && t.by == by && t.time >= since && listOf("phone:", "unverified-", UndoStore.UNDO).none { t.id.startsWith(it) } }
            .flatMap { t -> t.changes.filter { !it.back && !it.path.endsWith("/_run.py") }.map { Py(t.id, it.path, t.time) } }   // _run.py 是它写的代码本身，不是改动
    private fun taskPython(ctx: Context, plugin: Boolean): List<Py> = marked(ctx, plugin)?.let { (t, by) -> try { pythonOf(app.fds.tools.device.PythonUndo.store(ctx).tasks(), t, by) } catch (_: Exception) { emptyList() } }.orEmpty()
    fun taskSet(ctx: Context, plugin: Boolean = false) = TaskSet(taskEntries(ctx, plugin).map { it.id }.toSet(), taskPython(ctx, plugin).map { it.key }.toSet())

    /** 只算这个任务自己改的：同一段时间里插件、别的智能体和外部 AI 也可能在改，不能算进来，更不能一起撤回。 */
    internal fun ofTask(list: List<Entry>, since: Long, by: String): List<Entry> = list.filter { it.time >= since && !it.undone && it.tool != "undo" && it.by == by }

    fun taskEntries(ctx: Context, plugin: Boolean = false): List<Entry> { val (t, by) = marked(ctx, plugin) ?: return emptyList(); return ofTask(load(ctx), t, by) }

    /** 把上个任务里的改动从新到旧全部撤回（同一个文件改了多次，最后会回到任务开始前的样子）。 */
    fun undoTask(ctx: Context): String = rollback(ctx, null).message

    internal fun rollback(ctx: Context, expected: TaskSet?, plugin: Boolean = false): RollbackResult = synchronized(lock) {
        try {
            val entries = taskEntries(ctx, plugin).sortedByDescending { it.id }
            val python = taskPython(ctx, plugin); val total = entries.size + python.size
            if (expected != null && expected != TaskSet(entries.map { it.id }.toSet(), python.map { it.key }.toSet())) return RollbackResult(false, "文件记录已变化，请重新核对后再撤回")
            if (total == 0) return RollbackResult(false, "没有可撤回的改动")
            val store = app.fds.tools.device.PythonUndo.store(ctx); val group = UndoStore.UNDO + java.util.UUID.randomUUID()
            /** 返回空 = 撤回了，否则是原因。 */
            fun back(p: Py): String? { val said = store.undo(p.task, p.path, group); return if (store.tasks().firstOrNull { it.id == p.task }?.changes?.any { it.path == p.path && it.back } == true) null else said }
            // 先撤回 Python 最后改的；之后又被别的步骤改过的，等那一步撤回了再来
            val left = python.filter { back(it) != null }
            val groups = entries.map { it.id to it.group }
            if (entries.isNotEmpty()) TaskRollback.run(groups, entries.map { it.id }.toSet()) { id, pending ->
                val message = undoGroup(ctx, id, pending)
                val group = entries.first { it.id == id }.group
                val saved = readIndex(ctx).filter { it.undone }.map { it.id }.toSet()
                if (entries.all { it.group != group || it.id in saved }) null else message
            }.let { if (!it.complete) return it }
            fun real(p: String) = try { File(p).canonicalPath } catch (_: Exception) { p }
            val bad = left.mapNotNull { p ->
                // Python 动手之前，这个任务已经备份过更早的样子，刚才已经恢复到那一份
                if (entries.any { it.time <= p.time && real(it.path) == real(p.path) }) { store.settle(p.task, p.path); null } else back(p)
            }
            if (bad.isEmpty()) RollbackResult(true, "已撤回 $total 处改动") else RollbackResult(false, "已确认撤回 ${total - bad.size} 处，剩余 ${bad.size} 处需核对。" + bad.first())
        } catch (e: Exception) {
            RollbackResult(false, "撤回中断，请核对文件：" + (e.message ?: "无法读取备份"))
        }
    }

    fun verb(e: Entry): String = when {
        e.tool == "code.exec" -> "运行代码前的状态"
        e.tool == "undo" -> "撤回前的状态"
        e.tool == "fs.delete" -> "删除"
        e.from != null -> "移动/改名"
        !e.existed -> "新建"
        e.tool == "code.rm" -> "删除"
        e.tool == "fs.move" -> "移动/改名"
        else -> "修改"
    }

    /** 给 AI 看的清单：一次操作一行，新的在前。撤回按组进行，写组里哪个编号都一样。 */
    internal fun lines(list: List<Entry>, max: Int = 20): List<String> = list.groupBy { it.group }.values.sortedByDescending { g -> g.maxOf { it.id } }.take(max).map { g ->
        val a = g.minByOrNull { it.id }!!
        // 旧版本把一次移动记成「移走」和「新建」两条
        val to = if (a.tool == "fs.move" && a.from == null) g.firstOrNull { it !== a && !it.existed } else null
        "#" + a.id + " " + describe(a) + (if (to != null) " → " + to.shown else if (g.size > 1) " 等 ${g.size} 个文件" else "") + if (g.all { it.undone }) "（已撤回）" else ""
    }

    fun describe(e: Entry): String {
        val t = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(e.time))
        return "$t  " + verb(e) + "  " + e.shown
    }
}

class UndoTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "undo", version = 1, name = "撤回改动",
        description = "AI 改、写、删、移动文件前 FDS 都自动备份了。action=list 列出最近的改动（编号、时间、动了哪个文件）；restore 按 id 撤回一条（恢复成改之前；是新建的就删除）；restore_task 把上个任务的改动全部撤回（删除的、Python 改的也算）。改坏了、用户说“改回去”时用。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject { put("type", "string") })
                put("id", buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add(JsonPrimitive("action")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS, timeoutMs = 20_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val act = (arguments["action"] as? JsonPrimitive)?.contentOrNull
        val id = (arguments["id"] as? JsonPrimitive)?.intOrNull
        return if (act == "restore") "撤回第 $id 条改动：" + (UndoLog.load(context).firstOrNull { it.id == id }?.let { UndoLog.describe(it) } ?: "") else "看最近的文件改动"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        return when ((arguments["action"] as? JsonPrimitive)?.contentOrNull) {
            "list" -> buildJsonObject {
                put("changes", buildJsonArray { UndoLog.lines(UndoLog.load(context)).forEach { add(JsonPrimitive(it)) } })
            }
            "restore_task" -> buildJsonObject { put("result", UndoLog.undoTask(context)) }
            "restore" -> {
                val id = (arguments["id"] as? JsonPrimitive)?.intOrNull ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "restore 要写 id（先 action=list 看编号）")
                buildJsonObject { put("result", UndoLog.undo(context, id)) }
            }
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 只能是 list、restore 或 restore_task")
        }
    }
}

/** 「撤回改动」面板：最近 AI 动过的文件，每条一个「撤回」。 */
@Composable
fun UndoPanel() {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }
    val list = remember(tick) { UndoLog.load(context).reversed() }
    val confirm = rememberConfirm()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("撤回改动", style = MaterialTheme.typography.titleMedium)
        Text("列出已备份的改动。撤回新建文件将删除该文件。仅保存在回收站的旧版本，请在「设置 → 文件与备份 → 回收站」中查找。", style = MaterialTheme.typography.bodySmall)
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        var lim by remember { mutableStateOf(UndoLog.limitMb(context)) }
        Text("备份上限（单次）：本机剩余 " + (UndoLog.freeBytes(context) / (1024L * 1024 * 1024)) + " GB。自动模式按剩余空间确定，总量 100–500 MB，超出后最早的改动将无法撤回。", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for ((v, label) in UndoLog.LIMIT_CHOICES) TextButton(onClick = {
                if (lim != v) confirm.ask("备份上限改为「$label」？", if (v == 0L) "关闭后不再保存撤回备份。覆盖手机文件时仍会尝试将旧版本移入回收站。" else "超过该大小时不保留撤回备份，覆盖手机文件时将尝试使用回收站。") {
                    UndoLog.setLimitMb(context, v); lim = v; done(context, "备份上限已改为：" + label)
                }
            }) {
                Text(if (lim == v) "✓$label" else label)
            }
        }
        val taskSet = remember(tick) { UndoLog.taskSet(context) }
        val taskN = taskSet.size
        if (taskN > 0) app.fds.Button(onClick = {
            confirm.ask("撤回上个任务的全部改动？", "共 $taskN 处。将恢复旧内容，并删除任务新建的文件。失败时停止。") {
                msg = UndoLog.rollback(context, taskSet).message; done(context, msg.take(60)); tick++
            }
        }) {
            Text("撤回上个任务的全部改动（$taskN 处）")
        }
        val pluginSet = remember(tick) { UndoLog.taskSet(context, plugin = true) }
        if (pluginSet.size > 0) TextButton(onClick = {
            confirm.ask("撤回插件上次运行的全部改动？", "共 ${pluginSet.size} 处。将恢复旧内容，并删除插件新建的文件。失败时停止。") {
                msg = UndoLog.rollback(context, pluginSet, plugin = true).message; done(context, msg.take(60)); tick++
            }
        }) { Text("撤回插件上次运行的全部改动（${pluginSet.size} 处）") }
        if (list.isEmpty()) Text("暂无改动记录。", style = MaterialTheme.typography.bodySmall)
        Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (e in list) Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(UndoLog.describe(e), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                if (e.undone) Text("已撤回", style = MaterialTheme.typography.bodySmall)
                else TextButton(onClick = {
                    val count = list.count { it.group == e.group && !it.undone }
                    confirm.ask("撤回这组改动？", "共 $count 处，将恢复旧内容或删除新建文件。\n" + UndoLog.describe(e)) {
                        msg = try { app.fds.tools.files.FsScope.asUser { UndoLog.undo(context, e.id) } } catch (x: Exception) { "撤回失败：" + (x.message ?: "") }
                        tick++
                    }
                }) { Text("撤回") }
            }
        }
    }
}
