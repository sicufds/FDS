package app.fds.core.pytask

import android.content.Context
import android.os.Build
import app.fds.CageRuntime
import app.fds.core.isolation.PyBox
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.game.Game
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** python.*：提交、查看和停止本机 Python 后台任务。每个智能体只能看到自己提交的任务。 */
internal object PyTaskTools {
    val IDS = setOf("python.info", "python.task_start", "python.task_list", "python.task_status", "python.task_logs", "python.task_stop", "python.task_resume", "python.result", "python.task_delete")
    /** 顺便在后台把登记簿读出来：上次没跑完的在这时记成中断。 */
    fun all(c: Context): List<Tool> = listOf(info(c), start(c), list(c), status(c), logs(c), stop(c), resume(c), result(c), delete(c)).also { Thread({ try { PyTasks.store(c) } catch (_: Exception) { } }, "fds-python-store").start() }

    private class Simple(override val descriptor: ToolDescriptor, private val say: (JsonObject) -> String, private val check: (JsonObject) -> String? = { null }, private val run: (JsonObject) -> JsonObject) : Tool {
        override fun describeAction(arguments: JsonObject) = say(arguments)
        override fun problem(arguments: JsonObject) = check(arguments)
        override fun execute(arguments: JsonObject) = run(arguments)
    }
    private fun s(a: JsonObject, k: String) = Game.s(a, k)
    private fun long(a: JsonObject, k: String, d: Long) = (a[k] as? JsonPrimitive)?.longOrNull ?: d
    private fun JsonObjectBuilder.long(k: String) = put(k, buildJsonObject { put("type", "integer") })
    private fun JsonObjectBuilder.id() = with(Game) { str("task_id", 40) }

    /** 谁提交的：由权限核心写明，参数改不了。 */
    private fun owner() = CageRuntime.caller()?.subject?.ifEmpty { null } ?: ("local:" + app.fds.Workspaces.currentId())
    private fun mine(c: Context, a: JsonObject): PyTask { val o = owner(); return PyTasks.store(c).get(s(a, "task_id"))?.takeIf { it.owner == o } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个任务，或任务不属于当前智能体。用 python.task_list 查询") }

    fun brief(t: PyTask) = buildJsonObject {
        put("task_id", t.id); put("title", t.title); put("state", t.state.code); put("state_text", t.state.label); put("attempt", t.attempt); put("created_at", t.createdAt)
        if (t.state == PyState.QUEUED) put("ahead", PyTasks.active.count { it.createdAt < t.createdAt })
        put("elapsed_ms", t.ranMs(System.currentTimeMillis()))
        if (t.done > 0 || t.total != null) put("progress", buildJsonObject { put("done", t.done); t.total?.let { put("total", it) }; if (t.stage.isNotEmpty()) put("stage", t.stage) })
        t.fault?.let { f -> put("error", buildJsonObject { put("code", f.code); put("message", f.message); if (f.where.isNotEmpty()) put("where", f.where); if (f.line.isNotEmpty()) put("source_line", f.line); put("retryable", f.code in setOf("interrupted", "timeout", "sandbox_died", "no_space")) }) }
        if (t.resumable) put("resumable", true)
    }
    private fun full(t: PyTask) = JsonObject(brief(t) + buildJsonObject { put("read_bytes", t.read); put("written_bytes", t.written); put("wall_limit_ms", t.wallMs); if (t.seenAt > 0) put("last_seen_at", t.seenAt); if (t.checkpointAt > 0) put("checkpoint_at", t.checkpointAt)
        if (!t.state.over) put("background_protected", PyTaskService.protectedNow)
        put("inputs", buildJsonArray { t.inputs.forEach { add(buildJsonObject { put("alias", it.alias); put("source", it.source); put("size", it.size) }) } }) })
    private fun answer(c: Context, t: PyTask): JsonObject { val f = File(PyTasks.store(c).home(t.id), "result.json")
        return buildJsonObject { put("task_id", t.id); put("state", t.state.code)
            if (t.state == PyState.SUCCEEDED && f.isFile) put("result", Json.parseToJsonElement(f.readText())) else if (t.state == PyState.SUCCEEDED) put("note", "代码没有调用 fds.result，没有结果数据")
            if (t.files.isNotEmpty()) put("files", buildJsonArray { t.files.forEach { add(buildJsonObject { put("name", it.name); put("path", it.path); put("bytes", it.bytes); put("sha256", it.sha256) }) } })
            (t.outputs - t.files.map { it.name }.toSet()).takeIf { it.isNotEmpty() && t.state == PyState.SUCCEEDED }?.let { l -> put("not_written", buildJsonArray { l.forEach { add(it) } }) } } }

    private fun info(c: Context): Tool = Simple(with(Game) { tool("python.info", "Python 运行环境", "查看本机 Python 后台任务是否可用、版本、可用的库和各项上限。", RiskLevel.LOW, true, emptyList()) { } }, { "查看 Python 运行环境" }) {
        buildJsonObject { put("api_version", 1); put("enabled", PyBox.maybe && PyBox.interactive != false); if (!PyBox.maybe || PyBox.interactive == false) put("reason", app.fds.tools.device.PySandbox.TOO_OLD_LIVE)
            put("runtime", "CPython 3.14.2（WebAssembly）"); put("abi", "wasm32"); put("device_abi", Build.SUPPORTED_ABIS.firstOrNull().orEmpty()); put("isolation", "系统 WebView 的隔离进程：无网络、无手机文件、无 FDS 权限，只能读写任务登记的输入和输出")
            put("libraries", buildJsonArray { listOf("标准库（含 sqlite3、zipfile、lzma、bz2、compression.zstd）", "Pillow 12.2.0", "openpyxl 3.1.5", "pypdf 7.4.2", "NumPy 2.4.6", "lz4 4.4.5", "msgpack 1.1.2", "protobuf 7.34.1", "construct 2.10.70").forEach { add(it) } })
            put("limits", buildJsonObject { put("concurrent", 1); put("queue", PyTasks.QUEUE); put("wall_ms_default", PyTasks.WALL); put("wall_ms_max", PyTasks.WALL_MAX); put("output_bytes_default", PyTasks.QUOTA); put("output_bytes_max", PyTasks.QUOTA_MAX); put("memory_bytes", PyBox.memory(c).toLong() shl 20); put("result_bytes", 65536); put("log_bytes", 1 shl 20); put("keep_days", 7) })
            put("script_api", "import fds；fds.open_input(别名)、fds.stat、fds.copy_input、fds.iter_entries、fds.open_entry(别名, by_id= 或 by_name=)、fds.open_output(文件名)、fds.progress(done, total, stage)、fds.cancelled()、fds.checkpoint(数据)、fds.load_checkpoint()、fds.result(数据)") }
    }

    private fun start(c: Context): Tool = Simple(with(Game) { tool("python.task_start", "提交 Python 后台任务", "在本机的隔离环境中运行 Python 代码，适合处理大文件和耗时的分析；切换应用后继续运行。代码不能联网、不能操作手机，只能通过 import fds 读写登记过的文件：" +
        "with fds.open_input('sample') as f 分段读取（支持 seek，文件不受大小限制）；fds.iter_entries('pack') 列出压缩包或 NPK 中的文件，fds.open_entry('pack', by_id=0) 或 by_name='…' 打开其中一个；fds.open_output('a.csv') 顺序写结果文件；fds.progress(done, total, '阶段')；fds.checkpoint(数据) 与 fds.load_checkpoint() 用于中断后继续；fds.result(数据) 交回不超过 64 KB 的 JSON。" +
        "inputs 写 [{\"alias\":\"sample\",\"source\":\"files/a.bin\"}]，source 为工作区路径 files/…，或手机路径 Download/…。outputs 写要生成的文件名，完成后存入工作区 files/python/任务编号/。code 与 script（工作区中的 .py）二选一。" +
        "相同的 request_id 只运行一次。wait_ms 为提交后等待的毫秒数（最多 8000），超时返回 task_id，任务继续运行。",
        RiskLevel.MEDIUM, false, emptyList()) { str("request_id", 80); str("title", 60); str("code", PyTasks.CODE_MAX); str("script", 300)
            put("inputs", buildJsonObject { put("type", "array"); put("maxItems", PyTasks.INPUTS_MAX); put("items", buildJsonObject { put("type", "object"); put("properties", buildJsonObject { str("alias", 40); str("source", 600) }); put("required", buildJsonArray { add("alias"); add("source") }) }) })
            put("outputs", buildJsonObject { put("type", "array"); put("maxItems", PyTasks.OUTPUTS_MAX); put("items", buildJsonObject { put("type", "string"); put("maxLength", 100) }) })
            long("wall_ms"); long("output_bytes"); long("wait_ms") } },
        { a -> val l = try { PyTasks.wanted(a) } catch (_: ToolException) { emptyList() }; val code = s(a, "code").trim()
            "在隔离环境中运行 Python 任务「${s(a, "title").ifEmpty { "Python 任务" }}」。" + (if (l.isEmpty()) "不读取任何文件" else "读取：" + l.joinToString("、") { it.second }) + (a["outputs"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { o -> "；写出：" + o.joinToString("、") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } }.orEmpty() +
                "。代码不能联网，不能操作手机。" + if (code.isNotEmpty()) "\n代码（共 ${code.length} 字）：\n" + code.take(400) else "\n脚本：" + s(a, "script") + (try { "\n" + app.fds.tools.device.CodeWorkspace.resolve(c, s(a, "script")).takeIf { it.isFile && it.length() < 1_000_000 }?.readText()?.trim()?.take(400).orEmpty() } catch (_: Exception) { "" }) },
        { a -> if (s(a, "code").isBlank() == s(a, "script").isBlank()) "code 与 script 必须且只能写一个" else if ("这一步已经做完" in s(a, "code") && "原文" in s(a, "code")) "code 里有历史记录的省略号，请写完整代码" else try { PyTasks.wanted(a); null } catch (e: ToolException) { e.message } }) { a ->
        val code = s(a, "code").ifBlank { val f = app.fds.tools.device.CodeWorkspace.resolve(c, s(a, "script")); if (!f.isFile || f.length() > 4L * PyTasks.CODE_MAX) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区中没有这个脚本，或脚本过大：" + s(a, "script")); f.readText() }
        val outs = (a["outputs"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }.orEmpty()
        val (t, fresh) = PyTasks.start(c, PyTasks.Spec(owner(), s(a, "title"), s(a, "request_id"), code, PyTasks.wanted(a), outs, long(a, "wall_ms", PyTasks.WALL), long(a, "output_bytes", PyTasks.QUOTA)))
        val end = System.currentTimeMillis() + long(a, "wait_ms", 3000).coerceIn(0, 8000)
        while (System.currentTimeMillis() < end && PyTasks.store(c).get(t.id)?.state?.over == false) Thread.sleep(80)
        val now = PyTasks.store(c).get(t.id) ?: t
        JsonObject(brief(now) + buildJsonObject { put("spec_hash", now.specHash); if (!fresh) put("reused", true) } + (if (now.state.over) answer(c, now) else JsonObject(emptyMap())) + if (now.state.over) tail(c, now) else buildJsonObject { put("hint", "任务在后台继续。用 python.task_status 查看进度，完成后用 python.result 取结果") }) }
    /** 日志的最后一小段，省去再查一次。 */
    private fun tail(c: Context, t: PyTask) = buildJsonObject { val l = PyTasks.store(c).log(t.id); val n = l.end(); if (n > 0) { val p = l.page(maxOf(0, n - 3000), 3000); put("log_tail", p.text); if (p.from > 0) put("log_note", "仅显示末尾，完整日志用 python.task_logs 读取") } }

    private fun list(c: Context): Tool = Simple(with(Game) { tool("python.task_list", "列出 Python 任务", "列出当前智能体提交的 Python 任务，最新的在前。state 只看一种状态，offset/limit 翻页。", RiskLevel.LOW, true, emptyList()) { str("state", 20); int("offset"); int("limit") } }, { "列出 Python 任务" }) { a ->
        val o = owner(); val all = PyTasks.store(c).all().filter { it.owner == o && (s(a, "state").isEmpty() || it.state.code == s(a, "state")) }; val from = Game.n(a, "offset", 0).coerceAtLeast(0); val page = all.drop(from).take(Game.n(a, "limit", 20).coerceIn(1, 50))
        buildJsonObject { put("count", all.size); put("tasks", buildJsonArray { page.forEach { add(brief(it)) } }); if (from + page.size < all.size) put("next_offset", from + page.size) } }

    private fun status(c: Context): Tool = Simple(with(Game) { tool("python.task_status", "查看 Python 任务状态", "查看一个 Python 任务的状态、进度、耗时、读写量和失败原因。wait_ms 为最多等待多久再返回（不超过 60000），任务结束时立即返回。", RiskLevel.LOW, true, listOf("task_id")) { id(); long("wait_ms") } }, { "查看 Python 任务 " + s(it, "task_id") }) { a ->
        mine(c, a); val end = System.currentTimeMillis() + long(a, "wait_ms", 0).coerceIn(0, 60_000); while (System.currentTimeMillis() < end && !mine(c, a).state.over) Thread.sleep(200); full(mine(c, a)) }

    private fun logs(c: Context): Tool = Simple(with(Game) { tool("python.task_logs", "读取 Python 任务日志", "读取任务运行时打印的内容。cursor 从 0 开始，接着读时写上次返回的 next_cursor。最多保留最近 1 MB。", RiskLevel.LOW, true, listOf("task_id")) { id(); long("cursor"); int("limit_bytes") } }, { "读取 Python 任务日志 " + s(it, "task_id") }) { a ->
        val t = mine(c, a); val p = PyTasks.store(c).log(t.id).page(long(a, "cursor", 0), Game.n(a, "limit_bytes", 8192).coerceIn(256, 32768))
        buildJsonObject { put("task_id", t.id); put("cursor", p.from); put("text", p.text); put("next_cursor", p.next); put("eof", p.eof && t.state.over); if (p.lost) put("truncated", true); if (p.eof && !t.state.over) put("note", "任务仍在运行，稍后可用 next_cursor 继续读取") } }

    private fun stop(c: Context): Tool = Simple(with(Game) { tool("python.task_stop", "停止 Python 任务", "停止排队中或运行中的任务。先通知代码收尾，3 秒后仍未结束时直接关闭隔离环境。重复调用没有影响。", RiskLevel.LOW, false, listOf("task_id")) { id() } }, { "停止 Python 任务 " + s(it, "task_id") }) { a ->
        val t = mine(c, a); PyTasks.stop(c, t.id); val end = System.currentTimeMillis() + 8_000; while (System.currentTimeMillis() < end && !mine(c, a).state.over) Thread.sleep(80)
        val n = mine(c, a); JsonObject(brief(n) + ("exit_confirmed" to JsonPrimitive(n.state.over))) }

    private fun resume(c: Context): Tool = Simple(with(Game) { tool("python.task_resume", "继续 Python 任务", "从检查点继续已中断、超时、失败或停止的任务。代码和输入必须未变；没有检查点的任务不能继续，请重新提交。", RiskLevel.MEDIUM, false, listOf("task_id")) { id() } },
        { a -> val t = PyTasks.store(c).get(s(a, "task_id")); "从检查点继续 Python 任务" + (t?.let { "「${it.title}」" + if (it.inputs.isEmpty()) "" else "，读取：" + it.inputs.joinToString("、") { i -> i.source } } ?: "") }) { a -> brief(PyTasks.resume(c, mine(c, a).id)) }

    private fun result(c: Context): Tool = Simple(with(Game) { tool("python.result", "读取 Python 任务结果", "读取已完成任务的结果数据，以及生成的文件在工作区中的路径、大小和 SHA-256。文件内容用 file.read 读取。", RiskLevel.LOW, true, listOf("task_id")) { id() } }, { "读取 Python 任务结果 " + s(it, "task_id") }) { a ->
        val t = mine(c, a); if (t.state != PyState.SUCCEEDED) JsonObject(brief(t) + ("note" to JsonPrimitive(if (t.state.over) "任务未成功完成，没有结果" else "任务尚未完成"))) else answer(c, t) }

    private fun delete(c: Context): Tool = Simple(with(Game) { tool("python.task_delete", "删除 Python 任务记录", "删除一个已结束任务的代码、日志、检查点和结果数据，释放空间。已存入工作区 files/python/ 的文件不受影响。", RiskLevel.LOW, false, listOf("task_id")) { id() } }, { "删除 Python 任务记录 " + s(it, "task_id") }) { a ->
        val t = mine(c, a); buildJsonObject { put("task_id", t.id); put("deleted", true); put("freed_bytes", PyTasks.remove(c, t.id)) } }
}
