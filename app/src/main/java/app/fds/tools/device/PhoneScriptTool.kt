package app.fds.tools.device

import android.content.Context
import android.os.SystemClock
import app.fds.BuildConfig
import app.fds.core.execution.ScopedResourceContext
import app.fds.core.ai.ScriptCapable
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 手机脚本：AI 写一小段 Python，一次交给 FDS 执行很多步屏幕操作（打开应用、点文字、等文字出现、读屏幕）。
 * 脚本里每个 fds.* 调用都走 FDS 原有的屏幕工具，权限、确认、敏感页拦截一律照旧；
 * 这个工具本身每次运行前都要用户确认，并且由任务循环（AgentLoop）直接运行，不经过协调器的锁。
 */
class PhoneScriptTool(private val context: Context) : Tool, ScriptCapable {
    override val descriptor = ToolDescriptor(
        id = "code.phone", version = 1, name = "手机脚本",
        description = "写一小段 Python，一次执行多步手机操作，省得每点一下都来回问一次。适合：连续点击、翻页、等页面加载、读屏幕判断后再点。" +
            "脚本里先 import fds，可用：fds.open_app(包名)、fds.read()（返回 texts/tappable 等）、fds.elements()、fds.tap(text=文字 或 element=编号, index=第几个)、" +
            "fds.type_text(文字)、fds.scroll('down'或'up')、fds.back()、fds.wait_for(appears=文字, gone=文字, timeout=秒)、fds.sleep(秒)、fds.say(给用户看的进度)。" +
            "文件：fds.find(query, ext)、fds.import_file(手机路径)、fds.export_file('files/结果.xlsx', 手机路径)，脚本里可以直接用 openpyxl、pypdf、PIL。也可以 fds.call('screen.xxx', 参数=值) 调用已明确开放的屏幕工具。新工具不会自动开放。出错会抛 fds.FdsError，停在那一行并告诉你原因；用 try/except 可以自己处理。" +
            "更多：fds.swipe(x1,y1,x2,y2)、fds.long_press(text=…)、fds.ocr() 识别屏幕文字（游戏和图片界面用）、fds.tap_point(n=…)、fds.clipboard_get()/clipboard_set(文字)、fds.notifications()、fds.web_search(词)、fds.web_fetch(网址)、fds.ask(问题, 选项列表) 弹窗问用户。" +
            "写好的好脚本可以 code.write 存进工作区，下次用 code.phone 的 path 直接运行，不用重写。不要写死等待：用 wait_for 等页面出现。一个脚本最多执行 150 次操作、总共 4 分钟。" +
            "不能输入密码、不能付款发送：这些规则对脚本一样有效，遇到要用户亲自点的步骤，脚本先 fds.say 说明再结束。" +
            "每次运行前都会请用户确认，purpose 要用一句人话说清楚这段脚本要做什么。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("purpose", buildJsonObject { put("type", "string"); put("maxLength", 80) })
                put("code", buildJsonObject { put("type", "string"); put("maxLength", MAX_CODE) })
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 80) })
            })
            put("required", buildJsonArray { add("purpose") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH, requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS, timeoutMs = 130_000, readOnly = false
    )

    /** 脚本内容：直接给的 code；没有就读工作区里 path 指的脚本文件。 */
    override fun resolveCode(arguments: JsonObject): String {
        val code = (arguments["code"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (code.isNotBlank()) return code
        val path = (arguments["path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (path.isEmpty()) return ""
        return try {
            val f = CodeWorkspace.resolve(context, path)
            if (f.isFile && f.length() <= MAX_CODE) f.readText() else ""
        } catch (e: Exception) { "" }
    }

    override fun describeAction(arguments: JsonObject): String {
        val purpose = (arguments["purpose"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val code = resolveCode(arguments).trim()
        return "运行手机脚本：" + purpose + "。脚本里的每一步操作仍按原来的规则执行，你随时可以点“停止任务”。\n脚本内容：\n" + code.take(1200) +
            (if (code.length > 1200) "\n……（还有 " + (code.length - 1200) + " 字）" else "")
    }

    /** 不能经协调器运行（会和脚本里的工具调用互相等锁）；只由任务循环通过 ScriptCapable 运行。 */
    override fun execute(arguments: JsonObject): JsonObject =
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "手机脚本只能在任务里运行")

    override fun runScript(arguments: JsonObject, callTool: (String, JsonObject) -> String, isCancelled: () -> Boolean): JsonObject {
        // The legacy PySandbox service shares the app UID. Never downgrade a scoped
        // request or a signed Worker build into that environment.
        if (BuildConfig.FDS_WORKER_PRODUCTION || ScopedResourceContext.active()) {
            return buildJsonObject { put("ok", false); put("error", "当前执行环境不支持旧版手机脚本，不能降级运行") }
        }
        if (isCancelled()) return buildJsonObject { put("ok", false); put("error", "任务已停止") }
        val code = resolveCode(arguments)
        if (code.isBlank() || code.length > MAX_CODE) {
            return buildJsonObject { put("ok", false); put("error", "脚本为空或超过长度限制") }
        }
        val startMs = SystemClock.elapsedRealtime()
        val session = PhoneScriptSession(SystemClock::elapsedRealtime, isCancelled, MAX_CALLS, TOTAL_MS)
        fun denied(message: String): String = buildJsonObject {
            put("ok", false); put("message", message)
        }.toString()
        val j = try {
            PySandbox.run(context, CodeWorkspace.root(context).path, "_phone_script.py", TOTAL_MS, dispatch@{ tool, argText ->
                if (tool != "__say" && tool != "__fds" && !allowed(tool)) return@dispatch denied("脚本里不能用这个工具：" + tool)
                if (argText.length > 65_536) return@dispatch denied("参数超过长度限制")
                val parsed = try { kotlinx.serialization.json.Json.parseToJsonElement(argText) as? JsonObject } catch (e: Exception) { null }
                    ?: return@dispatch denied("参数格式不对")
                if (!session.enter()) return@dispatch denied("脚本已停止、超时、达到调用上限或有其他调用正在执行")
                try {
                    if (!session.live()) return@dispatch denied("脚本会话已结束")
                    // All device operations still flow through the existing AgentLoop/Core callback.
                    val result = callTool(tool, parsed)
                    if (session.live()) result else denied("脚本会话已结束")
                } finally {
                    session.leave()
                }
            }, isCancelled, inlineSource = code)
        } finally {
            session.close()
        }
        return buildJsonObject {
            put("ok", j.optBoolean("ok") && !isCancelled())
            put("steps", session.calls())
            put("seconds", (SystemClock.elapsedRealtime() - startMs) / 1000)
            for (k in listOf("output", "error", "where", "source_line")) {
                val v = j.optString(k, "")
                if (v.isNotEmpty()) put(k, v.take(3000))
            }
        }
    }

    companion object {
        /** 脚本里能调用的工具：屏幕、打开应用、找文件、文件进出工作区。想放开更多，在这里加（每个工具原有的用户确认仍然有效）。 */
        private val EXTRA_ALLOWED = setOf(
            "device.open_app", "device.list_apps", "fs.search", "fs.list", "ws.import", "ws.export",
            "clipboard.read", "clipboard.write", "notifications.read", "web.fetch", "web.search", "user.ask"
        )

        // Explicit allowlist: newly registered screen tools require security review.
        private val SCREEN_ALLOWED = setOf(
            "screen.back", "screen.capture", "screen.elements", "screen.label_icon", "screen.long_press",
            "screen.read", "screen.read_image", "screen.scroll", "screen.swipe", "screen.tap",
            "screen.tap_keys", "screen.tap_point", "screen.type_text", "screen.wait_for"
        )

        fun allowed(tool: String): Boolean = tool in SCREEN_ALLOWED || tool in EXTRA_ALLOWED

        const val MAX_CODE = 6000
        const val MAX_CALLS = 150
        const val TOTAL_MS = 240_000L
    }
}

/** Session-local admission gate, not a permission grant or an OS sandbox. */
internal class PhoneScriptSession(
    private val now: () -> Long,
    private val cancelled: () -> Boolean,
    private val maxCalls: Int,
    private val timeoutMs: Long
) {
    private val started = now()
    private val busy = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val used = AtomicInteger(0)

    fun live(): Boolean = runCatching {
        !closed.get() && !cancelled() && (now() - started) in 0L until timeoutMs
    }.getOrDefault(false)

    fun enter(): Boolean {
        if (!live() || !busy.compareAndSet(false, true)) return false
        if (!live() || used.get() >= maxCalls) {
            busy.set(false)
            return false
        }
        used.incrementAndGet()
        return true
    }

    fun leave() { busy.set(false) }
    fun close() { closed.set(true) }
    fun calls(): Int = used.get()
}
