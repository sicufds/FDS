package app.fds

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 撤回备份 V2（见 docs/UNDO-V2.md）。纯文件逻辑，不碰 Android，方便测试。
 *
 * - 内容寻址：每份备份按 SHA-256 存在 objects/，同样的内容只存一份。
 * - 按任务分组：一个任务里同一个文件只记第一次（任务开始前的样子）。
 * - 只有一个总上限：超了从最旧的任务开始清，当前任务不清。
 */
class UndoStore private constructor(private val root: File, private val runId: String?) {
    constructor(root: File) : this(root, null)
    internal fun forPython(run: String) = UndoStore(root, run)
    data class Change(val path: String, val hash: String?, val size: Long, var post: String? = null,   // hash = null 表示任务前不存在（新建）
        /** 这一处已经撤回。 */ var back: Boolean = false)
    data class Task(val id: String, val time: Long, val title: String, val changes: MutableList<Change>, var undone: Boolean = false,
        /** 1.9.203：外部 AI（中转/MCP）改的，不算在手机里智能体头上 */ val remote: Boolean = false,
        /** 谁改的，见 [Doer]。旧记录没有。 */ val by: String? = null)

    // filesDir 的上级允许有系统别名。固定首次解析的根，不能跟随其后被替换的目录。
    private val anchor = root.canonicalFile
    private fun child(name: String): File {
        val file = File(root, name)
        check(!java.nio.file.Files.isSymbolicLink(file.toPath()) &&
            file.canonicalFile == File(anchor, name)) { "撤回目录路径已改变" }
        return file
    }
    private val objects: File get() = child("objects")
    private val index: File get() = child("tasks.json")
    init { room() }
    /** 用户可能刚清空过备份：每次要写之前都确认文件夹在。 */
    private fun room() { val dir = objects; check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "撤回对象目录不可用" } }
    companion object {
        private val lock = Any()
        /** 撤回前存下的样子，编号都以它开头。 */
        const val UNDO = "undo-"
    }

    fun tasks(): MutableList<Task> = synchronized(lock) { read() }

    private fun read(): MutableList<Task> {
        val arr = JSONArray(if (index.isFile) index.readText() else "[]")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ch = o.getJSONArray("changes")
            Task(o.getString("id"), o.getLong("time"), o.optString("title"),
                (0 until ch.length()).map { j -> ch.getJSONObject(j).let { c ->
                    Change(c.getString("path"), if (c.isNull("hash")) null else c.getString("hash"), c.optLong("size"), if (c.has("post")) c.getString("post") else null, c.optBoolean("back")) } }.toMutableList(),
                o.optBoolean("undone"), o.optBoolean("remote"), if (o.has("by")) o.getString("by") else null)
        }.toMutableList()
    }

    private fun write(list: List<Task>) {
        val arr = JSONArray()
        for (t in list) arr.put(JSONObject().put("id", t.id).put("time", t.time).put("title", t.title).put("undone", t.undone).put("remote", t.remote).put("by", t.by)
            .put("changes", JSONArray().also { a -> for (c in t.changes) a.put(JSONObject().put("path", c.path).put("hash", c.hash ?: JSONObject.NULL).put("size", c.size).put("post", c.post).put("back", c.back)) }))
        if (!anchor.isDirectory) room()
        val target = index
        val tmp = File.createTempFile("tasks-", ".tmp", anchor)
        try {
            java.io.FileOutputStream(tmp).use { it.write(arr.toString().toByteArray()); it.fd.sync() }
            check(tmp.renameTo(target)) { "撤回索引写入失败" }
        } finally { tmp.delete() }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun objectFile(hash: String) = File(objects, hash)

    /**
     * 文件即将被改/删/改名前调用。同一任务同一路径只记第一次。
     * 返回新占用的字节数（内容已经存过就是 0）。
     */
    fun beforeChange(taskId: String, title: String, f: File, now: Long = System.currentTimeMillis()): Long {
        require(!taskId.startsWith("phone:"))
        return capture(taskId, title, f, now, runId?.let { "pending:$it" })
    }

    // 手机覆盖只能通过 FsTx，通用工作区撤回没有手机授权上下文。
    internal fun <T> phoneTransaction(
        id: String, target: File, before: String, after: String, restore: Boolean,
        sync: (File) -> Unit, publish: (() -> Unit) -> T
    ): T = synchronized(lock) {
        require(id.startsWith("phone:"))
        val previous = read()
        check(previous.count { it.id == id } <= 1)
        val active = previous.singleOrNull { it.id == id && !it.undone }
        val old = active?.changes?.single()
        if (old != null) {
            check(old.path == target.path && old.post == "file:$before" && validObject(old)) { "上次结果或原件无法核验" }
        }
        check(stamp(target) == "file:$before") { "文件已变化" }
        if (restore) check(old != null && old.hash == after) { "撤回原件已变化" }
        var published = false
        try {
            capture(id, "手机原位覆盖", target, System.currentTimeMillis(), "phone:pending")
            val list = read()
            val task = list.single { it.id == id }
            val change = task.changes.single()
            check(change.hash != null && (old != null || change.hash == before) && validObject(change))
            sync(objects)
            sync(anchor)
            // 从这里开始，替换可能已经发生。异常时保留 pending，由账本阻断。
            val result = publish { published = true }
            check(published)
            check(stamp(target) == "file:$after") { "写后核验失败" }
            change.post = "file:$after"
            task.undone = restore
            write(list)
            sync(anchor)
            result
        } catch (e: Exception) {
            if (!published) { write(previous); sync(anchor) }
            throw e
        }
    }

    private fun capture(taskId: String, title: String, f: File, now: Long, pending: String?): Long = synchronized(lock) {
        room()
        val list = read()
        // 已整组撤回后，编号可以复用，但时间、标题和备份必须属于新组。
        val previous = list.firstOrNull { it.id == taskId }
        val task = if (previous == null || previous.undone) {
            if (previous != null) list.remove(previous)
            Task(taskId, now, title, mutableListOf(), remote = RemoteCaller.active, by = Doer.now).also { list.add(it) }
        } else previous
        val path = f.absolutePath
        // 已经单独撤回过的，按没改过重新记
        val old = task.changes.firstOrNull { it.path == path }?.takeUnless { c -> c.back.also { if (it) task.changes.remove(c) } }
        if (old != null) {
            val post = old.post
            if (pending == null) return 0L
            check(validObject(old)) { "旧备份核验失败" }
            if (post != null && post.startsWith("pending:") && post != pending) {
                // 不知道中断后谁改过文件。单独保留旧凭证和对象，禁止新运行替它签收。
                // 下方以重试前的实际文件重新取样；和归档同一次写索引，失败时旧记录仍在。
                task.changes.remove(old)
                list.add(Task("unverified-" + java.util.UUID.randomUUID(), task.time,
                    "待核实 · " + task.title, mutableListOf(old), remote = task.remote, by = task.by))
            } else {
                if (post == pending) return 0L
                check(post == null || post == stamp(f)) { "文件在上次运行后被改过，先核对再跑" }
                old.post = pending
                write(list)
                return 0L
            }
        }
        var added = 0L
        val change = if (f.isFile) saveObject(f).let { (h, n) -> added = n; Change(path, h, f.length()) } else Change(path, null, 0L)
        change.post = pending
        if (pending != null) check(validObject(change)) { "新备份核验失败" }
        task.changes.add(change)
        write(list)
        added
    }

    /** 存一份内容，返回指纹和新占用的字节。 */
    private fun saveObject(f: File): Pair<String, Long> {
        val h = sha256(f); val obj = objectFile(h)
        check(!java.nio.file.Files.isSymbolicLink(obj.toPath())) { "备份对象是链接" }
        if (obj.isFile) return h to 0L
        val tmp = File.createTempFile("object-", ".tmp", objects)
        try {
            tmp.outputStream().use { out ->
                f.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
            check(tmp.length() == f.length()) { "备份不完整" }
            check(tmp.renameTo(obj)) { "备份写入失败" }
        } finally { tmp.delete() }
        return h to obj.length()
    }

    private fun stamp(f: File): String {
        check(f.canonicalFile == f && !java.nio.file.Files.isSymbolicLink(f.toPath())) { "路径经过链接：" + f.path }
        if (java.nio.file.Files.notExists(f.toPath())) return "missing"
        check(f.isFile) { "不是普通文件：" + f.path }
        return "file:" + sha256(f)
    }

    private fun validObject(c: Change): Boolean {
        val h = c.hash ?: return true
        if (!h.matches(Regex("[0-9a-f]{64}"))) return false
        val obj = objectFile(h)
        // 1.9.171：真机 filesDir 是 /data/data/…，真实路径是 /data/user/0/…，「真实路径 == 绝对路径」在真机上永远不成立，
        // 所有 Python 都被拦。改成和对象目录的真实路径比，并单独拒绝符号链接。
        return obj.isFile && !java.nio.file.Files.isSymbolicLink(obj.toPath()) && obj.canonicalFile == File(objects.canonicalFile, h) &&
            obj.length() == c.size && sha256(obj) == h
    }

    /** 和 FsTx 的 post 一样，缺少完成凭证时不能自动撤回。 */
    internal fun finishPython(id: String, paths: Set<String>) = synchronized(lock) {
        val run = checkNotNull(runId) { "缺少运行编号" }
        val list = read()
        val task = list.single { it.id == id }
        val selected = task.changes.filter { it.path in paths }
        check(selected.size == paths.size) { "完成记录和备份对不上" }
        for (c in selected) {
            check(c.post == "pending:$run") { "不是这次运行的备份" }
            c.post = stamp(File(c.path))
        }
        write(list)
    }

    /**
     * 把一个任务（或其中一个文件）恢复到任务开始前。返回给人看的结果。
     * 动手前先把现在的样子存成 group 这一条，撤回本身也能再撤回；做到一半出错时，已经恢复的记下来，剩下的还能接着撤回。
     */
    fun undo(taskId: String, onlyPath: String? = null, group: String = UNDO + java.util.UUID.randomUUID()): String = synchronized(lock) {
        val list = read()
        val t = list.firstOrNull { it.id == taskId } ?: return "没有这个任务"
        if (taskId.startsWith("phone:")) return "请在手机文件原位操作中核对权限并撤回"
        if (t.undone) return "任务已撤回"
        if (onlyPath != null && t.changes.any { it.path == onlyPath && it.back }) return "这个文件已经撤回过了"
        // 先核对整组选中的文件，避免改名两端只恢复一半。
        val selected = t.changes.filter { !it.back && (onlyPath == null || it.path == onlyPath) }
        for (c in selected) {
            val f = File(c.path)
            if (!runCatching { validObject(c) }.getOrDefault(false)) return "备份核验失败，未撤回：" + f.name
            if (c.post != null && runCatching { stamp(f) }.getOrNull() != c.post)
                return "结果未核实或文件已变化，未撤回：" + f.name
        }
        room()
        val now = try { selected.associate { c -> val f = File(c.path); c.path to if (f.isFile) saveObject(f).let { Change(c.path, it.first, f.length()) } else Change(c.path, null, 0L) } }
            catch (_: Exception) { return "没能保存撤回前的样子，没有撤回" }
        val msgs = ArrayList<String>(); var stop: String? = null
        for (c in selected) {
            val why = try { restore(c) } catch (e: Exception) { "恢复失败：" + File(c.path).name }
            if (why != null) { stop = why; break }
            c.back = true
            msgs.add((if (c.hash == null) "已删掉新建的 " else "已恢复 ") + File(c.path).name)
            val again = list.firstOrNull { it.id == group } ?: Task(group, System.currentTimeMillis(), "撤回前的样子", mutableListOf(), remote = t.remote).also { list.add(it) }
            // 恢复后的样子就是这一条的凭证；以前没有凭证的旧记录照旧不核对
            if (again.changes.none { it.path == c.path }) again.changes.add(now.getValue(c.path).also { if (c.post != null) it.post = if (c.hash == null) "missing" else "file:" + c.hash })
        }
        if (t.changes.all { it.back }) t.undone = true
        write(list)
        if (stop != null) return stop + if (msgs.isEmpty()) "" else "。另外 ${msgs.size} 个已经恢复"
        msgs.joinToString("；").ifEmpty { "没有要恢复的" }
    }

    /** 恢复一个文件。返回空 = 成功，否则是原因。 */
    private fun restore(c: Change): String? {
        val f = File(c.path)
        if (c.hash == null) return if (f.exists() && !f.delete()) "删除失败：" + f.name else null
        val obj = objectFile(c.hash)
        if (!obj.isFile) return "备份已被清理：" + f.name
        f.parentFile?.mkdirs()
        if (c.post == null) { obj.copyTo(f, overwrite = true); return null }
        // 不先截断原件。工作区内同目录暂存，核实内容和当前状态后替换。
        val tmp = File.createTempFile(".undo-", ".tmp", f.parentFile)
        try {
            tmp.outputStream().use { out ->
                obj.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
            return if (sha256(tmp) != c.hash || stamp(f) != c.post || !tmp.renameTo(f)) "恢复核验失败：" + f.name else null
        } finally { tmp.delete() }
    }

    /** 这一处不用再撤回：更早的一份备份已经把文件恢复到任务开始前了。 */
    internal fun settle(taskId: String, path: String) = synchronized(lock) {
        val list = read(); val t = list.firstOrNull { it.id == taskId } ?: return@synchronized
        t.changes.filter { it.path == path }.forEach { it.back = true }
        if (t.changes.all { it.back }) t.undone = true
        write(list)
    }

    /** 清空全部备份，返回释放的字节。文件夹留着，之后马上还能接着备份。 */
    internal fun clear(): Long = synchronized(lock) {
        val n = anchor.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        anchor.listFiles()?.forEach { it.deleteRecursively() }
        room(); n
    }

    fun usedBytes(): Long = (objects.listFiles() ?: emptyArray()).filter { it.isFile }.sumOf { it.length() }

    /** 超过 cap 就从最旧的任务开始删（keep 里的任务不删），再删掉没有任何任务引用的对象。返回释放的字节。 */
    fun enforce(cap: Long, keep: Set<String> = emptySet()): Long = synchronized(lock) {
        val before = usedBytes()
        val list = read().sortedBy { it.time }.toMutableList()
        while (list.isNotEmpty() && liveBytes(list) > cap) {
            val i = list.indexOfFirst { t ->
                t.id !in keep && !(t.id.startsWith("phone:") &&
                    (t.changes.any { it.post == "phone:pending" } || keep.any { t.id.startsWith("phone:$it:") }))
            }
            if (i < 0) break
            list.removeAt(i)
        }
        write(list)
        val refs = list.flatMap { it.changes }.mapNotNull { it.hash }.toSet()
        (objects.listFiles() ?: emptyArray()).forEach { if (it.name !in refs) it.delete() }
        maxOf(0L, before - usedBytes())
    }

    private fun liveBytes(list: List<Task>): Long =
        list.flatMap { it.changes }.mapNotNull { it.hash }.toSet().sumOf { objectFile(it).length() }
}
