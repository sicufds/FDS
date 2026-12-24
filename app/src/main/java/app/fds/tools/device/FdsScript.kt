package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.json.JSONObject

/**
 * 普通 Python 里的 import fds（code.exec）。
 *
 * 分两步：code.exec 照常经过 Core 判断、询问和备份，但碰到 import fds 时只登记，不运行；
 * 调用它的入口（手机里的智能体、已配对的外部 AI）拿到登记号后，在 Core 外面运行脚本，
 * 脚本里的每一条命令再各自走一遍那个入口的完整检查。同意运行脚本不等于同意里面的操作。
 * 只在隔离进程里运行。系统 WebView 太旧时不降级到和 FDS 同一身份的旧进程，直接说明。
 */
internal object FdsScript {
    /** 执行脚本里的一步。由入口提供，权限都在里面。返回（成功没，结果或原因）。 */
    interface Host {
        fun command(text: String): Pair<Boolean, String>
        fun tool(id: String, args: JsonObject): Pair<Boolean, String>
        fun say(text: String) {}
        fun stopped(): Boolean
    }
    /** 能在 Core 外面运行登记过的代码的工具。 */
    interface Runner { fun runFds(job: Job, totalMs: Long, host: Host): JsonObject }
    class Job(val root: String, val main: String, val source: String?, val at: Long)

    private const val KEY = "fds_script"
    const val MAX_CALLS = 300
    private const val KEEP_MS = 60_000L
    private val IMPORT = Regex("""(?m)^[ \t]*(?:import[ \t]+(?:[\w.]+(?:[ \t]+as[ \t]+\w+)?[ \t]*,[ \t]*)*fds\b|from[ \t]+fds[ \t]+import\b)""")
    private val jobs = LinkedHashMap<String, Job>()

    fun uses(source: String) = IMPORT.containsMatchIn(source)

    fun offer(root: String, main: String, source: String?): JsonObject {
        val id = UUID.randomUUID().toString(); val now = System.nanoTime() / 1_000_000
        synchronized(jobs) { jobs.values.removeAll { now - it.at > KEEP_MS }; jobs[id] = Job(root, main, source, now) }
        return buildJsonObject { put("ok", false); put("error", "这个入口不能运行带 import fds 的代码，没有执行。"); put(KEY, id) }
    }

    /** 每个登记号只能用一次。 */
    fun take(result: JsonObject): Job? {
        val id = (result[KEY] as? JsonPrimitive)?.contentOrNull ?: return null
        return synchronized(jobs) { jobs.remove(id) }?.takeIf { System.nanoTime() / 1_000_000 - it.at <= KEEP_MS }
    }

    fun run(c: Context, job: Job, totalMs: Long, host: Host): JsonObject {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val r = PySandbox.run(c, job.root, job.main, totalMs, { tool, args -> step(host, tool, args, calls) }, host::stopped, inlineSource = job.source, isolatedOnly = true)
        return result(r)
    }

    internal fun step(host: Host, tool: String, raw: String, calls: java.util.concurrent.atomic.AtomicInteger): String {
        fun no(why: String) = buildJsonObject { put("ok", false); put("message", why) }.toString()
        if (host.stopped()) return no("已经停止")
        if (calls.incrementAndGet() > MAX_CALLS) return no("一段代码最多做 $MAX_CALLS 步，分几次做")
        if (raw.length > 200_000) return no("内容太长，分几次写")
        val a = try { Json.parseToJsonElement(raw) as? JsonObject } catch (_: Exception) { null } ?: return no("参数格式不对")
        fun s(k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val (ok, out) = when {
            tool == "__say" -> { host.say(s("text").take(120)); true to "{}" }
            tool == "__fds" -> host.command(s("command")).let { (ok, t) -> ok to if (ok) buildJsonObject { put("text", t) }.toString() else t }
            PhoneScriptTool.allowed(tool) -> host.tool(tool, a)
            else -> return no("代码里不能用这个工具：$tool")
        }
        if (!ok) return no(out)
        val data = try { Json.parseToJsonElement(out) as? JsonObject } catch (_: Exception) { null } ?: buildJsonObject { put("text", out) }
        return buildJsonObject { put("ok", true); put("data", data) }.toString()
    }

    /** Python 的运行结果整理成给 AI 看的样子；出错时抛出，写明在哪一行。 */
    fun result(j: JSONObject): JsonObject = buildJsonObject {
        if (!j.optBoolean("ok")) throw ToolException(ErrorCodes.EXECUTION_FAILED,
            CodeWorkspace.failText(j.optString("error", "没有结果"), j.optString("where", ""), j.optString("source_line", ""), j.optString("output", "")))
        put("ok", true)
        for (k in listOf("output", "error", "where", "source_line")) {
            val v = j.optString(k, "")
            // 1.9.47：太长时留开头和结尾（最后的结果和报错在尾巴上，以前被截掉）
            if (v.isNotEmpty()) put(k, if (v.length <= 4000) v else v.take(1500) + "\n…（中间省略 " + (v.length - 4000) + " 字，只打印关键结果就不会被省）…\n" + v.takeLast(2500))
        }
    }
}
