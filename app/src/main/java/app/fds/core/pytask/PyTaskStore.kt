package app.fds.core.pytask

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** 任务状态。SUCCEEDED 起都是已结束。 */
internal enum class PyState(val label: String) {
    QUEUED("排队中"), STARTING("正在启动"), RUNNING("运行中"), CANCELLING("正在停止"),
    SUCCEEDED("已完成"), FAILED("运行失败"), CANCELLED("已停止"), TIMED_OUT("运行超时"), INTERRUPTED("意外中断");
    val over get() = ordinal >= SUCCEEDED.ordinal
    val code get() = name.lowercase()
}

/** 登记过的一个输入。size、time 是登记那一刻的，读取时变了就拒绝。 */
internal class PyInput(val alias: String, val source: String, val path: String, val size: Long, val time: Long, val phone: Boolean)
/** 已提交到工作区的一个结果文件。 */
internal class PyOutput(val name: String, val path: String, val bytes: Long, val sha256: String)
internal class PyFault(val code: String, val message: String, val where: String = "", val line: String = "")

/** 一个任务。不可变：每次改动都另做一份，由 [PyTaskStore.update] 换上。 */
internal data class PyTask(
    val id: String, val owner: String, val title: String, val requestId: String, val specHash: String, val inputs: List<PyInput>, val outputs: List<String>,
    val wallMs: Long, val quota: Long, val root: String, val generation: Long, val createdAt: Long,
    val state: PyState = PyState.QUEUED, val attempt: Int = 0, val startedAt: Long = 0, val endedAt: Long = 0, val seenAt: Long = 0,
    val done: Double = 0.0, val total: Double? = null, val stage: String = "", val read: Long = 0, val written: Long = 0,
    val files: List<PyOutput> = emptyList(), val fault: PyFault? = null, val checkpointAt: Long = 0,
    /** 这一次开始排队的时刻。恢复的任务排在队尾，不能按最初提交的时间算。 */
    val queuedAt: Long = createdAt
) {
    val resumable get() = checkpointAt > 0 && state in setOf(PyState.INTERRUPTED, PyState.TIMED_OUT, PyState.CANCELLED, PyState.FAILED)
    fun ranMs(now: Long) = if (startedAt == 0L) 0 else (if (endedAt > 0) endedAt else now) - startedAt

    fun json(): JSONObject = JSONObject().put("id", id).put("owner", owner).put("title", title).put("request", requestId).put("hash", specHash)
        .put("inputs", JSONArray(inputs.map { JSONObject().put("alias", it.alias).put("source", it.source).put("path", it.path).put("size", it.size).put("time", it.time).put("phone", it.phone) }))
        .put("outputs", JSONArray(outputs)).put("wall", wallMs).put("quota", quota).put("root", root).put("generation", generation).put("created", createdAt)
        .put("state", state.name).put("attempt", attempt).put("started", startedAt).put("ended", endedAt).put("seen", seenAt).put("done", done).put("total", total ?: JSONObject.NULL).put("stage", stage).put("read", read).put("written", written)
        .put("files", JSONArray(files.map { JSONObject().put("name", it.name).put("path", it.path).put("bytes", it.bytes).put("sha256", it.sha256) }))
        .put("fault", fault?.let { JSONObject().put("code", it.code).put("message", it.message).put("where", it.where).put("line", it.line) } ?: JSONObject.NULL).put("checkpoint", checkpointAt).put("queued", queuedAt)

    companion object {
        private fun <T> JSONArray.all(f: (JSONObject) -> T) = (0 until length()).map { f(getJSONObject(it)) }
        fun of(o: JSONObject) = PyTask(o.getString("id"), o.getString("owner"), o.optString("title"), o.optString("request"), o.optString("hash"),
            o.getJSONArray("inputs").all { PyInput(it.getString("alias"), it.getString("source"), it.getString("path"), it.getLong("size"), it.getLong("time"), it.getBoolean("phone")) },
            o.getJSONArray("outputs").let { a -> (0 until a.length()).map(a::getString) }, o.getLong("wall"), o.getLong("quota"), o.getString("root"), o.getLong("generation"), o.getLong("created"),
            PyState.valueOf(o.getString("state")), o.getInt("attempt"), o.getLong("started"), o.getLong("ended"), o.getLong("seen"), o.getDouble("done"), if (o.isNull("total")) null else o.getDouble("total"), o.optString("stage"), o.getLong("read"), o.getLong("written"),
            o.getJSONArray("files").all { PyOutput(it.getString("name"), it.getString("path"), it.getLong("bytes"), it.getString("sha256")) },
            o.optJSONObject("fault")?.let { PyFault(it.getString("code"), it.getString("message"), it.optString("where"), it.optString("line")) }, o.optLong("checkpoint"), o.optLong("queued", o.getLong("created")))
    }
}

/**
 * 任务登记簿：每个任务一个文件夹（task.json、main.py、log、result.json、checkpoint.json、out/）。
 * 工具和界面看到的都是这一份。写入先写临时文件再改名，中途断电不会留下半份。
 */
internal class PyTaskStore(val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val tasks = LinkedHashMap<String, PyTask>()

    init {
        dir.mkdirs()
        val found = dir.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { d -> try { PyTask.of(JSONObject(File(d, "task.json").readText())).takeIf { it.id == d.name } } catch (_: Exception) { d.deleteRecursively(); null } }
        for (t in found.sortedBy { it.createdAt }) tasks[t.id] = t
        // 上次还没结束 FDS 就被关掉的：如实记成中断，不会自己接着跑
        for (t in found) if (!t.state.over) save(t.copy(state = PyState.INTERRUPTED, endedAt = maxOf(t.seenAt, t.startedAt, t.createdAt),
            fault = PyFault("interrupted", if (t.checkpointAt > 0) "FDS 曾被系统关闭，任务中断。已保存检查点，可继续运行" else "FDS 曾被系统关闭，任务中断。没有检查点，需重新运行")))
    }

    fun home(id: String) = File(dir, id)
    private fun save(t: PyTask) { put(File(home(t.id).also { it.mkdirs() }, "task.json"), t.json().toString()); tasks[t.id] = t }
    fun put(f: File, text: String) { val part = File(f.parentFile, f.name + ".part"); part.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }; if (!part.renameTo(f)) throw java.io.IOException("无法保存 " + f.name) }

    @Synchronized fun get(id: String): PyTask? = tasks[id]
    @Synchronized fun all(): List<PyTask> = tasks.values.sortedByDescending { it.createdAt }
    /** 排在它前面、还没结束的有几个。 */
    @Synchronized fun ahead(t: PyTask): Int = tasks.values.count { !it.state.over && it.queuedAt < t.queuedAt }
    @Synchronized fun byRequest(owner: String, request: String): PyTask? = tasks.values.firstOrNull { it.owner == owner && it.requestId == request && request.isNotEmpty() }
    @Synchronized fun add(t: PyTask, code: String) { check(t.id !in tasks); home(t.id).mkdirs(); File(home(t.id), "main.py").writeText(code); save(t) }
    fun code(id: String): String = File(home(id), "main.py").readText()

    /** 只改还在跑的这一次：晚到的结果（attempt 对不上，或者已经结束）不算数。返回换上的新状态，没换返回空。 */
    @Synchronized fun update(id: String, attempt: Int, change: (PyTask) -> PyTask): PyTask? {
        val t = tasks[id] ?: return null; if (t.attempt != attempt || t.state.over) return null
        return change(t).also(::save)
    }
    /** 只改内存里的进度，不为每一次进度都写存储。 */
    @Synchronized fun touch(id: String, attempt: Int, change: (PyTask) -> PyTask) { val t = tasks[id] ?: return; if (t.attempt == attempt && !t.state.over) tasks[id] = change(t) }
    /** 从已结束回到排队：只有恢复运行时用。 */
    @Synchronized fun again(id: String, generation: Long = 0): PyTask? { val t = tasks[id] ?: return null; if (!t.resumable) return null
        return t.copy(state = PyState.QUEUED, queuedAt = maxOf(clock(), (tasks.values.maxOfOrNull { it.queuedAt } ?: 0) + 1), generation = generation, startedAt = 0, endedAt = 0, fault = null, files = emptyList()).also(::save) }

    /** 清掉一个已结束的任务，返回腾出多少字节。已提交到工作区的结果文件不动。 */
    @Synchronized fun remove(id: String): Long { val t = tasks[id] ?: return 0; check(t.state.over); val h = home(id); val n = h.walkTopDown().filter { it.isFile }.sumOf { it.length() }; h.deleteRecursively(); tasks.remove(id); return n }
    @Synchronized fun tidy(keepMs: Long = KEEP_MS, most: Int = MOST) { val old = clock() - keepMs; val over = tasks.values.filter { it.state.over }.sortedByDescending { it.endedAt }
        for ((i, t) in over.withIndex()) if (t.endedAt < old || i >= most) remove(t.id) }

    fun log(id: String) = PyLog(File(home(id), "log"))

    companion object { const val KEEP_MS = 7 * 86_400_000L; const val MOST = 100 }
}

/** 运行日志，最多留最近的一段。位置从头开始数，前面的丢掉以后也不变，所以分页不会重复或错位。 */
internal class PyLog(private val file: File, private val cap: Int = 1 shl 20) {
    class Page(val from: Long, val text: String, val next: Long, val eof: Boolean, val lost: Boolean)
    private val base = File(file.path + ".base")
    private fun start(): Long = try { base.readText().toLong() } catch (_: Exception) { 0 }
    /** 还留着的最早位置。 */
    fun first(): Long = synchronized(LOCK) { start() }
    fun copyTo(o: java.io.OutputStream) = synchronized(LOCK) { if (file.isFile) file.inputStream().use { it.copyTo(o) } }
    fun end(): Long = synchronized(LOCK) { start() + file.length() }

    fun add(text: String) = synchronized(LOCK) {
        file.appendBytes(text.toByteArray())
        if (file.length() > cap) { val all = file.readBytes(); var cut = all.size - cap / 2; while (cut < all.size && all[cut].toInt() and 0xC0 == 0x80) cut++
            val from = start() + cut; val part = File(file.path + ".part"); part.writeBytes(all.copyOfRange(cut, all.size)); base.writeText(from.toString()); part.renameTo(file) }
    }

    /** 从 at 起的一页，最多 max 字节，不会把一个字切成两半。 */
    fun page(at: Long, max: Int): Page = synchronized(LOCK) {
        val first = start(); val last = first + file.length(); val from = at.coerceIn(first, last); val b = ByteArray(minOf((last - from), max.toLong()).toInt())
        if (b.isNotEmpty()) RandomAccessFile(file, "r").use { it.seek(from - first); it.readFully(b) }
        var a = 0; while (a < b.size && a < 3 && b[a].toInt() and 0xC0 == 0x80) a++
        var n = b.size
        if (from + n < last || n > 0) { var k = n - 1; var back = 0; while (k > a && b[k].toInt() and 0xC0 == 0x80 && back < 3) { k--; back++ }
            if (k >= a) { val h = b[k].toInt() and 0xFF; val need = if (h >= 0xF0) 4 else if (h >= 0xE0) 3 else if (h >= 0xC0) 2 else 1; if (n - k < need) n = k } }
        Page(from + a, String(b, a, maxOf(0, n - a)), from + n, from + n >= last, at < first)
    }
    private companion object { val LOCK = Any() }
}
