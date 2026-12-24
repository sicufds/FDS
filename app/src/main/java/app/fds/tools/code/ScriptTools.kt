package app.fds.tools.code

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import app.fds.core.tool.ApprovalMode
import app.fds.tools.device.CodeWorkspace
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/*
 * 编程环境：JavaScript 与 Lua。两者都在隔离环境里运行：不能联网、不能读写文件、调不到手机功能，
 * 只能计算并返回文字。需要动手机的事仍走 FDS 工具和授权。
 */

private fun codeSchema(): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject {
        put("code", buildJsonObject { put("type", "string"); put("maxLength", 100_000) })
        put("timeout_seconds", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 30) })
    })
    put("required", buildJsonArray { add("code") })
    put("additionalProperties", false)
}

private fun d(id: String, name: String, description: String) = ToolDescriptor(
    id = id, version = 1, name = name, description = description, inputSchema = codeSchema(),
    risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
    approval = ApprovalMode.NEVER, timeoutMs = 35_000, readOnly = true
)

private fun codeOf(a: JsonObject) = (a["code"] as? JsonPrimitive)?.contentOrNull
    ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 code")
private fun timeoutOf(a: JsonObject) = ((a["timeout_seconds"] as? JsonPrimitive)?.intOrNull ?: 10).coerceIn(1, 30)
private const val MAX_OUT = 20_000

/** code.js：在断网的浏览器内核里运行 JavaScript。console.log 的内容和最后一个表达式的值会返回。 */
class JsTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = d("code.js", "运行 JavaScript",
        "在隔离环境运行 JavaScript（ES2020+）。不能联网、不能读写文件。用 console.log 输出；最后一个表达式的值也会返回。" +
            "只支持同步代码。适合算法、数据处理、文本变换。")

    override fun describeAction(arguments: JsonObject) = "运行 JavaScript（" + (codeOf(arguments).lines().size) + " 行）"

    @SuppressLint("SetJavaScriptEnabled")
    override fun execute(arguments: JsonObject): JsonObject {
        val code = codeOf(arguments)
        val secs = timeoutOf(arguments)
        if (Looper.myLooper() == Looper.getMainLooper()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "不能在主线程运行")
        val main = Handler(Looper.getMainLooper())
        val done = CountDownLatch(1)
        val out = AtomicReference<String?>(null)
        val holder = AtomicReference<WebView?>(null)
        // 同步执行：evaluateJavascript 取不到 Promise 的结果
        val wrapped = "(()=>{const __o=[];const __s=v=>{try{return typeof v==='string'?v:JSON.stringify(v)}catch(e){return String(v)}};" +
            "globalThis.console={log:(...a)=>__o.push(a.map(__s).join(' ')),error:(...a)=>__o.push('[error] '+a.map(__s).join(' ')),warn:(...a)=>__o.push('[warn] '+a.map(__s).join(' '))};" +
            "let __r,__e=null;try{__r=(0,eval)(" + Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(code)) + ")}catch(e){__e=String(e&&e.stack||e)}" +
            "if(__r&&typeof __r.then==='function'){__r=undefined;__e='不支持异步：请用同步代码'}" +
            "return JSON.stringify({out:__o.join('\\n'),result:__r===undefined?null:__s(__r),error:__e})})()"
        main.post {
            try {
                val w = WebView(app)
                holder.set(w)
                // 代码占满内存时系统会杀掉网页进程；不接这个回调，整个 FDS 会跟着闪退
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                        out.set(null); done.countDown()
                        return true
                    }
                }
                w.settings.javaScriptEnabled = true
                w.settings.blockNetworkLoads = true
                w.settings.allowFileAccess = false
                w.settings.allowContentAccess = false
                w.settings.domStorageEnabled = false
                w.loadDataWithBaseURL("about:blank", "<html></html>", "text/html", "utf-8", null)
                w.evaluateJavascript(wrapped) { v -> out.set(v); done.countDown() }
            } catch (e: Throwable) { out.set(null); done.countDown() }
        }
        val finished = done.await(secs.toLong(), TimeUnit.SECONDS)
        main.post { holder.getAndSet(null)?.let { try { it.stopLoading(); it.destroy() } catch (_: Throwable) {} } }
        if (!finished) throw ToolException(ErrorCodes.EXECUTION_FAILED, "运行超过 $secs 秒，已停止")
        val raw = out.get() ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "JavaScript 环境不可用")
        return parse(raw)
    }

    private fun parse(raw: String): JsonObject {
        val inner = runCatching { (Json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull }.getOrNull()
        val obj = inner?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        return buildJsonObject {
            put("language", "javascript")
            if (obj == null) put("note", "异步结果未取回：请把结果用同步代码算出并 console.log") else {
                put("output", ((obj["out"] as? JsonPrimitive)?.contentOrNull ?: "").take(MAX_OUT))
                (obj["result"] as? JsonPrimitive)?.contentOrNull?.let { put("result", it.take(MAX_OUT)) }
                (obj["error"] as? JsonPrimitive)?.contentOrNull?.let { put("error", it.take(4000)) }
            }
        }
    }
}

/** code.lua：在隔离的 Lua 5.2 解释器里运行（无 io/os/require/文件加载）。 */
class LuaTool : Tool {
    override val descriptor = d("code.lua", "运行 Lua",
        "在隔离环境运行 Lua 5.2（只有 string/table/math/coroutine/bit32 库，没有 io、os、require）。用 print 输出，return 的值也会返回。")

    override fun describeAction(arguments: JsonObject) = "运行 Lua（" + (codeOf(arguments).lines().size) + " 行）"

    override fun execute(arguments: JsonObject): JsonObject {
        val code = codeOf(arguments)
        val secs = timeoutOf(arguments)
        val r = LuaSandbox.run(code, secs * 1000L)
        if (r.timedOut) throw ToolException(ErrorCodes.EXECUTION_FAILED, "运行超过 $secs 秒，已停止")
        return buildJsonObject {
            put("language", "lua")
            put("output", r.output)
            r.result?.let { put("result", it.take(MAX_OUT)) }
            r.error?.let { put("error", it.take(4000)) }
        }
    }
}


/**
 * ui.preview：把一段 HTML（或工作区里的 .html 文件）在后台画出来并截图，让 AI 自己看效果。
 * 断网、不读文件、不碰手机；只截这一个页面，不会拍到其他应用。截图存到 files/previews/。
 */
class PreviewTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = ToolDescriptor(
        id = "ui.preview", version = 1, name = "预览界面",
        description = "把 HTML 页面在后台渲染并截图，返回图片路径（再用 view_image 看）。html 直接给代码，或 path 给工作区里的 .html 文件。" +
            "页面断网运行，外链图片和脚本不会加载，请把样式和脚本写在同一个文件里。默认手机尺寸 390x844。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("html", buildJsonObject { put("type", "string"); put("maxLength", 300_000) })
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("width", buildJsonObject { put("type", "integer"); put("minimum", 200); put("maximum", 1600) })
                put("height", buildJsonObject { put("type", "integer"); put("minimum", 200); put("maximum", 3000) })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 30_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject) = "预览界面" + ((arguments["path"] as? JsonPrimitive)?.contentOrNull?.let { "：" + it } ?: "")

    @SuppressLint("SetJavaScriptEnabled")
    override fun execute(arguments: JsonObject): JsonObject {
        val path = (arguments["path"] as? JsonPrimitive)?.contentOrNull
        val html = (arguments["html"] as? JsonPrimitive)?.contentOrNull ?: path?.let { readWorkspace(it) }
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要给 html 或 path")
        val dm = app.resources.displayMetrics
        val wDp = ((arguments["width"] as? JsonPrimitive)?.intOrNull ?: 390).coerceIn(200, 1600)
        val hDp = ((arguments["height"] as? JsonPrimitive)?.intOrNull ?: 844).coerceIn(200, 3000)
        val scale = 2f.coerceAtMost(dm.density)
        val wPx = (wDp * scale).toInt(); val hPx = (hDp * scale).toInt()
        if (Looper.myLooper() == Looper.getMainLooper()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "不能在主线程运行")
        val main = Handler(Looper.getMainLooper())
        val done = CountDownLatch(1)
        val shot = AtomicReference<android.graphics.Bitmap?>(null)
        val holder = AtomicReference<WebView?>(null)
        main.post {
            try {
                val w = WebView(app)
                holder.set(w)
                w.settings.javaScriptEnabled = true
                w.settings.blockNetworkLoads = true
                w.settings.allowFileAccess = false
                w.settings.allowContentAccess = false
                w.settings.useWideViewPort = true
                w.setInitialScale((scale * 100).toInt())
                w.measure(android.view.View.MeasureSpec.makeMeasureSpec(wPx, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(hPx, android.view.View.MeasureSpec.EXACTLY))
                w.layout(0, 0, wPx, hPx)
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        // 给脚本和布局一点时间
                        main.postDelayed({
                            try {
                                val bmp = android.graphics.Bitmap.createBitmap(wPx, hPx, android.graphics.Bitmap.Config.ARGB_8888)
                                val cv = android.graphics.Canvas(bmp)
                                cv.drawColor(android.graphics.Color.WHITE)
                                view.draw(cv)
                                shot.set(bmp)
                            } catch (_: Throwable) { }
                            done.countDown()
                        }, 800)
                    }
                }
                w.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
            } catch (e: Throwable) { done.countDown() }
        }
        val ok = done.await(20, TimeUnit.SECONDS)
        main.post { holder.getAndSet(null)?.let { try { it.stopLoading(); it.destroy() } catch (_: Throwable) {} } }
        val bmp = shot.get()
        if (!ok || bmp == null) throw ToolException(ErrorCodes.EXECUTION_FAILED, "页面没渲染出来（超时或系统浏览器内核不可用）")
        // 存到工作区 files/previews/，和 view_image 用同一套路径
        val name = "preview_" + System.currentTimeMillis() + ".png"
        val f = CodeWorkspace.resolve(app, "files/previews/" + name)
        val dir = f.parentFile!!.apply { mkdirs() }
        dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(19)?.forEach { it.delete() }
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return buildJsonObject {
            put("path", "files/previews/" + f.name)
            put("size", "${wDp}x${hDp}")
            put("next", "用 view_image 看这张图；不满意就改代码后再预览一次")
        }
    }

    /** 只读工作区（files/ 或 repos/）里的 .html，不碰手机存储。 */
    private fun readWorkspace(rel: String): String {
        val clean = rel.trim().removePrefix("/")
        if (clean.contains("..") || !(clean.endsWith(".html") || clean.endsWith(".htm")))
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "path 只能是工作区里的 .html 文件")
        val roots = listOf(app.filesDir, java.io.File(app.filesDir, "code_ws"))
        val f = roots.map { java.io.File(it, clean) }.firstOrNull { it.isFile }
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "找不到 " + clean)
        if (f.length() > 300_000) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "文件太大")
        return f.readText()
    }
}
