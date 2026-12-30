package app.fds.core.pytask

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.fds.CageAccess
import app.fds.core.isolation.PyBox
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.DataFiles
import app.fds.tools.files.FsGuard
import app.fds.tools.game.Game
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 本机 Python 后台任务。和页面、连接都无关：提交后在自己的线程里排队运行，一次一个。
 * 代码只在系统的隔离进程里跑（[PyBox.task]），和手机之间只有 [PyBroker] 这一条通道。
 */
internal object PyTasks {
    /** 用户本人在工作台里提交的。不受任何智能体的级别影响，智能体也看不到。 */
    const val USER = "user"
    const val QUEUE = 8; const val WALL = 120_000L; const val WALL_MAX = 30 * 60_000L; const val QUOTA = 128L shl 20; const val QUOTA_MAX = 512L shl 20
    const val CODE_MAX = 60_000; const val INPUTS_MAX = 16; const val OUTPUTS_MAX = 32
    /** 请它自己收尾，过了这么久还没结束就直接关掉隔离环境。 */
    private const val GRACE_MS = 3_000L
    private val ALIAS = Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"); private val NAME = Regex("[\\w\\u4e00-\\u9fff][\\w\\u4e00-\\u9fff .()-]{0,99}")

    private lateinit var ctx: Context
    @Volatile private var ready: PyTaskStore? = null
    /** 要求停止的时刻（开机时间）。 */
    private val stops = ConcurrentHashMap<String, Long>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "fds-python-task").apply { priority = Thread.NORM_PRIORITY - 1 } }
    /** 给界面用：任务状态变了就加一。 */
    var tick by mutableIntStateOf(0); private set

    fun store(c: Context): PyTaskStore = ready ?: synchronized(this) { ready ?: PyTaskStore(File(c.applicationContext.filesDir, "pytask")).also { ctx = c.applicationContext; it.tidy(); ready = it } }
    private fun changed() { android.os.Handler(android.os.Looper.getMainLooper()).post { tick++ }; PyTaskService.refresh(ctx) }

    val active: List<PyTask> get() = ready?.all().orEmpty().filter { !it.state.over }
    fun ahead(t: PyTask): Int = ready?.ahead(t) ?: 0
    /** 正在使用这个来源的任务：还没结束的，或者之后还能从检查点继续的。 */
    fun using(source: String): Boolean = ready?.all().orEmpty().any { t -> (!t.state.over || t.resumable) && t.inputs.any { it.source == source } }
    private fun bad(m: String): Nothing = throw ToolException(ErrorCodes.INVALID_ARGUMENTS, m)

    /** 参数里写的输入：(别名, 来源)。写法不对的抛出。 */
    fun wanted(a: JsonObject): List<Pair<String, String>> { val v = a["inputs"] ?: return emptyList(); val l = v as? JsonArray ?: bad("inputs 应为数组：[{\"alias\":\"sample\",\"source\":\"files/a.bin\"}]")
        fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty().trim()
        return l.map { val o = it as? JsonObject ?: bad("inputs 的每一项应写明 alias 和 source"); Pair(s(o, "alias"), s(o, "source")) } }

    /** 这一步会碰到的手机文件（工作区以外的来源）。权限判断用；看不懂的写成空字符，按「不知道对象」处理。 */
    fun phoneSources(id: String, a: JsonObject): List<String> = when (id) {
        "python.task_start" -> try { wanted(a).map { it.second.ifEmpty { "\u0000" } }.filter { !Game.inWorkspace(it) } } catch (_: ToolException) { listOf("\u0000") }
        // 登记簿还没读出来时不知道会碰到什么，按「不知道对象」处理
        "python.task_resume" -> ready.let { st -> if (st == null) listOf("\u0000") else st.get((a["task_id"] as? JsonPrimitive)?.contentOrNull.orEmpty())?.inputs.orEmpty().filter { it.phone }.map { it.source } }
        else -> emptyList()
    }

    private fun locate(c: Context, alias: String, source: String): PyInput {
        if (!ALIAS.matches(alias)) bad("alias 只能使用字母、数字和下划线，并以字母开头")
        if (app.fds.core.command.FdsCommand.installed(source) != null) bad("不能直接使用已安装应用的安装包。请先用 archive.extract 取到工作区，再写 files/… 路径")
        val ws = Game.inWorkspace(source); val f = if (ws) CodeWorkspace.resolve(c, source) else FsGuard.resolveRead(c, source)
        if (!f.isFile || !f.canRead()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个文件：$source。工作区中的写 files/…，手机中的写 Download/…")
        return PyInput(alias, source, f.canonicalPath, f.length(), f.lastModified(), !ws)
    }

    class Spec(val owner: String, val title: String, val requestId: String, val code: String, val inputs: List<Pair<String, String>>, val outputs: List<String>, val wallMs: Long, val quota: Long)

    /** 在提交者自己的身份和工作区里登记。同一个 request_id 只会有一个任务。 */
    fun start(c: Context, s: Spec): Pair<PyTask, Boolean> {
        val st = store(c)
        if (s.code.isBlank()) bad("code 不能为空"); if (s.code.length > CODE_MAX) bad("代码超过 $CODE_MAX 字")
        if (s.inputs.size > INPUTS_MAX || s.inputs.map { it.first }.toSet().size != s.inputs.size) bad("输入最多 $INPUTS_MAX 个，且 alias 不能重复")
        if (s.outputs.size > OUTPUTS_MAX || s.outputs.map { it.lowercase() }.toSet().size != s.outputs.size || s.outputs.any { !NAME.matches(it) || it.endsWith(".part") }) bad("outputs 应为文件名，不含文件夹，最多 $OUTPUTS_MAX 个，且不能重复")
        val found = s.inputs.map { (a, p) -> locate(c, a, p) }
        val hash = PyBroker.sha(listOf(s.code, found.joinToString("\n") { "${it.alias}\t${it.path}\t${it.size}\t${it.time}" }, s.outputs.joinToString("\n")).joinToString("\u0000"))
        synchronized(this) {
            st.byRequest(s.owner, s.requestId)?.let { if (it.specHash != hash) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "conflict：request_id 已用于另一个任务（${it.id}），代码或输入不同。请更换 request_id"); return it to false }
            if (!PyBox.maybe) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, app.fds.tools.device.PySandbox.TOO_OLD_LIVE)
            if (active.size >= QUEUE) throw ToolException(ErrorCodes.EXECUTION_FAILED, "排队的任务已达 $QUEUE 个，请等待完成或停止部分任务")
            st.tidy()
            val t = PyTask("py" + java.util.UUID.randomUUID().toString().replace("-", "").take(10), s.owner, s.title.ifBlank { "Python 任务" }.take(60), s.requestId, hash, found, s.outputs, s.wallMs.coerceIn(1_000, WALL_MAX), s.quota.coerceIn(1L shl 20, QUOTA_MAX),
                CodeWorkspace.root(c).canonicalPath, CageAccess.generation(s.owner), System.currentTimeMillis())
            st.add(t, s.code); go(t.id); return t to true
        }
    }

    fun resume(c: Context, id: String): PyTask {
        val st = store(c); val t = st.get(id) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个任务")
        if (!t.state.over) return t
        if (t.checkpointAt == 0L) throw ToolException(ErrorCodes.EXECUTION_FAILED, "checkpoint_invalid：任务没有检查点，请重新提交")
        for (i in t.inputs) { val f = File(i.path); if (!f.isFile || f.length() != i.size || f.lastModified() != i.time) throw ToolException(ErrorCodes.EXECUTION_FAILED, "source_changed：输入「${i.alias}」已被修改，不能从检查点继续，请重新提交") }
        if (t.inputs.any { it.phone }) t.inputs.filter { it.phone }.forEach { FsGuard.resolveRead(c, it.source) }
        synchronized(this) { if (active.size >= QUEUE) throw ToolException(ErrorCodes.EXECUTION_FAILED, "排队的任务已达 $QUEUE 个"); val n = st.again(id, CageAccess.generation(t.owner)) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "该任务已完成，不能继续运行")
            go(id); return n }
    }

    private fun go(id: String) { stops.remove(id); changed(); PyTaskService.show(ctx); worker.execute { try { run(id) } catch (e: Throwable) { Log.w("FdsPython", "task: " + e.javaClass.simpleName); end(id) { it.copy(state = PyState.FAILED, fault = PyFault("internal", "任务未能运行：" + e.javaClass.simpleName)) } } finally { if (ready?.get(id)?.state?.over != false) stops.remove(id); changed() } } }
    private fun end(id: String, change: (PyTask) -> PyTask) { val st = ready ?: return; val t = st.get(id) ?: return; st.update(id, t.attempt) { change(it).copy(endedAt = System.currentTimeMillis()) } }

    /** 停止。排队中的直接取消；运行中的先请它收尾，几秒后仍未结束就关掉隔离环境。重复调用没有影响。 */
    fun stop(c: Context, id: String): PyTask? { val st = store(c); val t = st.get(id) ?: return null; if (t.state.over) return t
        stops.putIfAbsent(id, SystemClock.elapsedRealtime())
        st.update(id, t.attempt) { if (it.state == PyState.QUEUED) it.copy(state = PyState.CANCELLED, endedAt = System.currentTimeMillis(), fault = PyFault("cancelled", "任务在排队时被停止，代码未运行")) else it.copy(state = PyState.CANCELLING) }
            ?: st.get(id)?.let { n -> st.update(id, n.attempt) { it.copy(state = PyState.CANCELLING) } }
        changed(); return st.get(id) }
    fun stopAll(c: Context) = store(c).all().filter { !it.state.over }.forEach { stop(c, it.id) }

    fun remove(c: Context, id: String): Long { val st = store(c); val t = st.get(id) ?: return 0; if (!t.state.over) throw ToolException(ErrorCodes.EXECUTION_FAILED, "任务仍在运行，请先停止"); return st.remove(id).also { changed() } }

    private fun run(id: String) {
        val st = ready ?: return; val q = st.get(id) ?: return; if (q.state != PyState.QUEUED) return
        val attempt = q.attempt + 1
        st.update(id, q.attempt) { it.copy(state = PyState.STARTING, attempt = attempt, startedAt = System.currentTimeMillis(), seenAt = System.currentTimeMillis()) } ?: return; changed()
        val t = st.get(id)!!; val generation = t.generation
        fun asked() = stops[id]
        /** 权限收回后不再给读：级别降到仅对话，或者读手机文件的权限有过任何变化。 */
        fun chatOnly() = t.owner != USER && CageAccess.effective(ctx, t.owner) == app.fds.core.cage.CageNetworkPolicy.Level.CHAT
        fun gone(i: PyInput): String? = if (chatOnly()) "权限已收回，任务不能继续读取文件" else if (i.phone && CageAccess.generation(t.owner) != generation) "运行期间权限有变化，请重新提交任务" else null
        val lock = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fds:python").apply { setReferenceCounted(false) }
        fun stopped(how: String) = PyFault("cancelled", (if (chatOnly()) "提交任务的智能体权限已收回，任务已停止，" else "任务已停止，") + how)
        fun fail(state: PyState, f: PyFault) = end(id) { it.copy(state = state, fault = f) }
        try {
            lock.acquire(t.wallMs + 120_000)
            PyBroker(st, t, { asked() != null }, ::gone).use { b ->
                val start = org.json.JSONObject().put("inputs", org.json.JSONArray(t.inputs.map { it.alias })).put("checkpoint", b.checkpoint ?: org.json.JSONObject.NULL)
                var next = 0L
                val r = PyBox.task(ctx, st.code(id), start, t.wallMs, { val now = SystemClock.elapsedRealtime(); if (now >= next) { next = now + 1000; changed(); if (chatOnly()) stops.putIfAbsent(id, now) }
                    asked()?.let { now - it > GRACE_MS } == true }, b) { st.update(id, attempt) { it.copy(state = if (asked() != null) PyState.CANCELLING else PyState.RUNNING) }; changed() }
                when (r.how) {
                    PyBox.End.DONE -> if (r.out.optBoolean("ok") && asked() == null) {
                        val need = File(st.home(id), "out").walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        if (need > 0 && File(t.root).canonicalPath.startsWith(ctx.filesDir.canonicalPath) && File(t.root, "files").walkTopDown().filter { it.isFile }.sumOf { it.length() } + need > DataFiles.MAX_TOTAL) fail(PyState.FAILED, PyFault("no_space", "工作区空间不足（上限 1 GB），结果未保存。请清理后重试"))
                        else { val made = b.commit(); end(id) { it.copy(state = PyState.SUCCEEDED, files = made) } }
                    } else if (asked() != null) fail(PyState.CANCELLED, stopped("代码已自行结束")) else { val e = r.out.optString("error"); fail(PyState.FAILED, PyFault(if (e.startsWith("MemoryError")) "out_of_memory" else "script_error", if (e.startsWith("MemoryError")) "代码使用的内存超过上限（${PyBox.memoryText(PyBox.memory(ctx))}）。请改为分段处理，或由用户在「Python 工作台」中调高上限" else e.take(1500), r.out.optString("where").take(200), r.out.optString("source_line").take(200))) }
                    PyBox.End.CANCELLED -> fail(PyState.CANCELLED, stopped("隔离环境已关闭"))
                    PyBox.End.TIMEOUT -> fail(PyState.TIMED_OUT, PyFault("timeout", "运行超过 ${t.wallMs / 1000} 秒，已中止，隔离环境已关闭"))
                    PyBox.End.DIED -> fail(PyState.FAILED, PyFault("sandbox_died", r.message.ifEmpty { "隔离环境意外结束" }))
                }
            }
        } catch (e: PyBox.TaskHost.No) { fail(PyState.FAILED, PyFault(e.code, e.message)) }
        catch (_: PyBox.Unsupported) { fail(PyState.FAILED, PyFault("sandbox_unavailable", app.fds.tools.device.PySandbox.TOO_OLD_LIVE)) }
        finally { if (lock.isHeld) lock.release(); st.get(id)?.let { if (it.state == PyState.SUCCEEDED || it.state.over && it.checkpointAt == 0L) File(st.home(id), "out").deleteRecursively() } }
    }
}
