package app.fds.tools.device

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.FdsAccessibilityService
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// 第二批小工具：都不联网、不付款、不发送；需要用户最后一步的（分享、导航）只负责打开，由用户自己按。

private fun schema(props: JsonObject, required: List<String> = emptyList()): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    if (required.isNotEmpty()) put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun str(max: Int): JsonObject = buildJsonObject {
    put("type", "string")
    put("maxLength", max)
}

private fun arg(a: JsonObject, key: String): String? = (a[key] as? JsonPrimitive)?.contentOrNull

private fun desc(
    id: String,
    name: String,
    description: String,
    schema: JsonObject,
    readOnly: Boolean = false,
    capability: Capability = Capability.LAUNCH_APPS,
    timeout: Long = 15_000
) = ToolDescriptor(
    id = id, version = 1, name = name, description = description, inputSchema = schema,
    risk = RiskLevel.LOW, requiredCapabilities = setOf(capability),
    approval = ApprovalMode.NEVER, timeoutMs = timeout, readOnly = readOnly
)

private fun launch(context: Context, intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "手机上没有能处理这个请求的应用")
    } catch (e: Exception) {
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "系统拒绝了这次打开请求")
    }
}

/** calc.eval：精确计算算式（+ - * / % ^、括号、sqrt），比心算可靠，比价、算折扣时用。 */
class CalcTool(private val context: Context) : Tool {
    override val descriptor = desc(
        "calc.eval", "计算器",
        "计算数学算式，支持 + - * / % ^ 、括号、小数、sqrt(x)。例如 (199-30)*0.85。比价、算折扣、算总价时用它，不要心算。",
        schema(buildJsonObject { put("expr", str(200)) }, listOf("expr")),
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "计算：" + (arg(arguments, "expr") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val expr = arg(arguments, "expr") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 expr")
        val v = try {
            if (context.packageName == "app.fds.android.securitytest")
                app.fds.core.isolation.IsolatedArithmeticClient.evaluate(context, expr)
            else app.fds.core.isolation.ArithmeticKernel.evaluate(expr)
        } catch (e: app.fds.core.isolation.IsolatedArithmeticClient.Unavailable) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "隔离计算服务不可用")
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "算式看不懂：" + expr)
        }
        if (v.isNaN() || v.isInfinite()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "结果无效（可能除以零）")
        val text = if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else String.format(java.util.Locale.US, "%.8f", v).trimEnd('0').trimEnd('.')
        return buildJsonObject { put("result", text) }
    }


}

/** flashlight.set：开关手电筒（不需要相机权限）。 */
class FlashlightTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = desc(
        "flashlight.set", "手电筒",
        "打开或关闭手电筒。on 为 true 开，false 关。",
        schema(buildJsonObject { put("on", buildJsonObject { put("type", "boolean") }) }, listOf("on"))
    )

    override fun describeAction(arguments: JsonObject): String =
        if (arg(arguments, "on") == "true") "打开手电筒" else "关闭手电筒"

    override fun execute(arguments: JsonObject): JsonObject {
        val on = arg(arguments, "on") == "true"
        try {
            val cm = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "这台手机没有可用的闪光灯")
            cm.setTorchMode(id, on)
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "手电筒操作失败")
        }
        return buildJsonObject { put("on", on) }
    }
}

/** media.control：控制正在播放的音乐/视频（播放暂停、下一首、上一首）。 */
class MediaControlTool(context: Context) : Tool {
    private val app = context.applicationContext
    private val keys = mapOf(
        "play_pause" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        "next" to KeyEvent.KEYCODE_MEDIA_NEXT,
        "previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS
    )
    override val descriptor = desc(
        "media.control", "媒体控制",
        "控制正在播放的音乐或视频。action 可选 play_pause（播放/暂停）、next（下一首）、previous（上一首）。",
        schema(buildJsonObject { put("action", str(20)) }, listOf("action"))
    )

    override fun describeAction(arguments: JsonObject): String = "媒体控制：" + (arg(arguments, "action") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val action = arg(arguments, "action") ?: ""
        val code = keys[action] ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 只能是 play_pause/next/previous")
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return buildJsonObject { put("sent", action) }
    }
}

/** share.text：打开系统分享面板，内容已填好，由用户自己选发给谁并按发送。 */
class ShareTextTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = desc(
        "share.text", "分享文字",
        "打开系统分享面板并填好文字，由用户自己选择发给谁、按发送。不会自动发出。",
        schema(buildJsonObject { put("text", str(2000)) }, listOf("text"))
    )

    override fun describeAction(arguments: JsonObject): String = "打开分享面板"

    override fun execute(arguments: JsonObject): JsonObject {
        val text = arg(arguments, "text") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 text")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        launch(app, Intent.createChooser(send, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return buildJsonObject { put("opened", true); put("note", "用户需要自己选择对象并按发送") }
    }
}

/** maps.search：在地图应用里搜索地点或导航；打开后由用户确认。 */
class MapsSearchTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = desc(
        "maps.search", "地图搜索",
        "在地图应用里搜索地点或查路线，例如“附近的咖啡店”“北京南站”。只负责打开，不会自动开始导航。",
        schema(buildJsonObject { put("query", str(100)) }, listOf("query"))
    )

    override fun describeAction(arguments: JsonObject): String = "地图搜索：" + (arg(arguments, "query") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val q = arg(arguments, "query") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 query")
        launch(app, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(q))))
        return buildJsonObject { put("opened", true) }
    }
}

private object UserFiles {
    fun dir(context: Context): File = File(context.applicationContext.filesDir, "userfiles").also { it.mkdirs() }

    fun file(context: Context, name: String?): File {
        val n = name?.trim().orEmpty()
        if (n.isEmpty() || n.length > 80 || !n.matches(Regex("[A-Za-z0-9_.\\-\\u4e00-\\u9fa5 ]+")) || n.startsWith(".")) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "文件名只能用中英文、数字、下划线、横线、点，且不能以点开头")
        }
        return File(dir(context), n)
    }
}

/** files.write：把文字存成文件（FDS 自己的“我的文件”文件夹，AI 碰不到手机其他文件）。 */
class FilesWriteTool(private val context: Context) : Tool {
    override val descriptor = desc(
        "files.write", "保存文件",
        "把文字保存到 FDS 的“我的文件”里（清单、方案、草稿等），name 是文件名，content 是内容（一次最多 20000 字）。同名会覆盖。" +
            "长文档请分几次写：第一次正常写开头，之后每次写一节、带 append=true 接在后面，免得一次写太长被截断。只能存在 FDS 自己的文件夹，碰不到手机其他文件。",
        schema(buildJsonObject {
            put("name", str(80)); put("content", str(20000))
            put("append", buildJsonObject { put("type", "boolean") })
        }, listOf("name", "content"))
    )

    override fun describeAction(arguments: JsonObject): String = "保存文件：" + (arg(arguments, "name") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = UserFiles.file(context, arg(arguments, "name"))
        val content = arg(arguments, "content") ?: ""
        if (UserFiles.dir(context).listFiles()?.size?.let { it >= 100 } == true && !f.exists()) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件太多了（上限 100 个），请先让用户清理")
        }
        val append = (arguments["append"] as? JsonPrimitive)?.booleanOrNull == true
        if (append && f.exists()) {
            if (f.length() + content.length * 3L > MAX_FILE_BYTES) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这个文件已经太大了（上限约 40 万字），请换一个文件名接着写")
            f.appendText(content)
        } else {
            f.writeText(content)
        }
        return buildJsonObject {
            put("saved", f.name)
            put("chars", content.length)
            if (append) put("total_chars", f.readText().length)
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 1_200_000L
    }
}

/** files.read：读“我的文件”里的文件；不传 name 则列出所有文件名。 */
class FilesReadTool(private val context: Context) : Tool {
    override val descriptor = desc(
        "files.read", "读取文件",
        "读取 FDS“我的文件”里的文件内容（一次 6000 字）；不传 name 就列出所有文件名和字数。文件更长时结果里有 next_offset，带上 offset 接着读。",
        schema(buildJsonObject {
            put("name", str(80))
            put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0) })
        }),
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读取文件"

    override fun execute(arguments: JsonObject): JsonObject {
        val name = arg(arguments, "name")
        if (name.isNullOrBlank()) {
            val files = UserFiles.dir(context).listFiles()?.sortedBy { it.name } ?: emptyList()
            return buildJsonObject { put("files", buildJsonArray { for (f in files) add(f.name + "（" + f.readText().length + " 字）") }) }
        }
        val f = UserFiles.file(context, name)
        if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个文件：" + name)
        val all = f.readText()
        val offset = ((arguments["offset"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, all.length)
        return Paging.page(all, offset, 6000)
    }
}

/** screen.wait_text：等屏幕上出现某段文字（最多 15 秒），用于等页面加载、等结果出来。 */
class WaitTextTool : Tool {
    override val descriptor = desc(
        "screen.wait_text", "等待文字出现",
        "最多等 15 秒，直到屏幕上出现 text 这段文字（用于等页面加载、等搜索结果）。返回是否出现。需要打开“读取屏幕文字”。",
        schema(buildJsonObject { put("text", str(40)); put("seconds", buildJsonObject { put("type", "integer") }) }, listOf("text")),
        readOnly = true,
        capability = Capability.ACCESSIBILITY_SERVICE,
        timeout = 20_000
    )

    override fun describeAction(arguments: JsonObject): String = "等待屏幕出现：" + (arg(arguments, "text") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val text = arg(arguments, "text")?.trim().orEmpty()
        if (text.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 text")
        val secs = (arg(arguments, "seconds")?.toIntOrNull() ?: 10).coerceIn(1, 15)
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "无障碍服务没开")
        val end = System.currentTimeMillis() + secs * 1000L
        var clear = true
        var observed = false
        fun out(found: Boolean) = buildJsonObject { put("appeared", found) }
            .also { if (observed && clear) app.fds.core.cage.NotificationFrame.markClear(it) }
        while (System.currentTimeMillis() < end) {
            val root = service.rootInActiveWindow
            if (root != null && !app.fds.core.cage.NotificationFrame.nodes(service, root.packageName?.toString())) clear = false
            if (root != null) {
                val found = contains(root, text, 0)
                observed = true
                if (!app.fds.core.cage.NotificationFrame.nodes(service, root.packageName?.toString())) clear = false
                if (found) return out(true)
            }
            try { Thread.sleep(500) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); break }
        }
        return out(false)
    }

    private fun contains(n: AccessibilityNodeInfo, text: String, depth: Int): Boolean {
        if (depth > 30) return false
        if (n.text?.toString()?.contains(text) == true || n.contentDescription?.toString()?.contains(text) == true) return true
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (contains(c, text, depth + 1)) return true
        }
        return false
    }
}
