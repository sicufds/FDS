package app.fds.tools.device

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.fds.DiagramActivity
import app.fds.core.isolation.JsBox
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.json.JSONTokener

private fun props(vararg p: Pair<String, JsonObject>): JsonObject = buildJsonObject { for ((k, v) in p) put(k, v) }
private fun sProp(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun argStr(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

// ---------------------------------------------------------------------------------------------
// diagram.draw：AI 画示意图（流程图、结构图、思维导图……），在 FDS 的画板里给用户看，也能存成图片。
// ---------------------------------------------------------------------------------------------

internal object DiagramSvg {
    class Node(val id: String, val label: String, val shape: String, val color: String?)
    class Edge(val from: String, val to: String, val label: String)

    private val hexColor = Regex("^#[0-9a-fA-F]{3,8}$")

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    private fun textW(s: String): Int {
        var w = 0
        for (ch in s) w += if (ch.code > 0x2E80) 15 else 8
        return w
    }

    private class Box(val node: Node, val w: Int, val h: Int, var cx: Double = 0.0, var cy: Double = 0.0)

    /** 圆点到矩形边界的距离因子：从中心沿 (dx,dy) 方向走到边框的比例。 */
    private fun edgeT(w: Int, h: Int, dx: Double, dy: Double): Double {
        val tx = if (abs(dx) < 1e-6) Double.MAX_VALUE else (w / 2.0) / abs(dx)
        val ty = if (abs(dy) < 1e-6) Double.MAX_VALUE else (h / 2.0) / abs(dy)
        return min(tx, ty)
    }

    fun build(title: String, nodes: List<Node>, edges: List<Edge>, leftToRight: Boolean): String {
        val n = nodes.size
        val index = HashMap<String, Int>()
        for ((i, nd) in nodes.withIndex()) index[nd.id] = i
        val level = IntArray(n)
        // 分层：最长路径；有环时用 n 次松弛封顶，不会死循环
        for (pass in 0 until n) {
            var changed = false
            for (e in edges) {
                val a = index[e.from] ?: continue
                val b = index[e.to] ?: continue
                if (a == b) continue
                if (level[b] < level[a] + 1 && level[a] + 1 < n) { level[b] = level[a] + 1; changed = true }
            }
            if (!changed) break
        }
        val boxes = nodes.map { nd ->
            val w = max(textW(nd.label) + 28, 84)
            val h = if (nd.shape == "diamond") 64 else 44
            Box(nd, w, h)
        }
        val layers = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) layers.getOrPut(level[i]) { mutableListOf() }.add(i)
        val layerKeys = layers.keys.sorted()
        val gapMain = if (leftToRight) 80 else 70
        val gapCross = if (leftToRight) 26 else 34

        var canvasW = 0.0
        var canvasH = 0.0
        if (leftToRight) {
            var x = 40.0
            val colH = HashMap<Int, Double>()
            for (k in layerKeys) {
                val ids = layers[k]!!
                val colW = ids.maxOf { boxes[it].w }
                var total = 0.0
                for (i in ids) total += boxes[i].h + gapCross
                total -= gapCross
                colH[k] = total
                for (i in ids) boxes[i].cx = x + colW / 2.0
                x += colW + gapMain
            }
            canvasW = x - gapMain + 40.0
            val maxH = colH.values.maxOrNull() ?: 0.0
            canvasH = maxH + 110.0
            for (k in layerKeys) {
                val ids = layers[k]!!
                var y = 70.0 + (maxH - colH[k]!!) / 2.0
                for (i in ids) { boxes[i].cy = y + boxes[i].h / 2.0; y += boxes[i].h + gapCross }
            }
        } else {
            var y = 70.0
            val rowW = HashMap<Int, Double>()
            for (k in layerKeys) {
                val ids = layers[k]!!
                val rowH = ids.maxOf { boxes[it].h }
                var total = 0.0
                for (i in ids) total += boxes[i].w + gapCross
                total -= gapCross
                rowW[k] = total
                for (i in ids) boxes[i].cy = y + rowH / 2.0
                y += rowH + gapMain
            }
            canvasH = y - gapMain + 40.0
            val maxW = rowW.values.maxOrNull() ?: 0.0
            canvasW = maxW + 80.0
            for (k in layerKeys) {
                val ids = layers[k]!!
                var x = 40.0 + (maxW - rowW[k]!!) / 2.0
                for (i in ids) { boxes[i].cx = x + boxes[i].w / 2.0; x += boxes[i].w + gapCross }
            }
        }
        canvasW = max(canvasW, textW(title) + 80.0)

        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ")
            .append(canvasW.toInt()).append(' ').append(canvasH.toInt())
            .append("\" preserveAspectRatio=\"xMidYMid meet\" font-family=\"sans-serif\" font-size=\"14\">")
        sb.append("<defs><marker id=\"ar\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"8\" markerHeight=\"8\" orient=\"auto-start-reverse\">")
            .append("<path d=\"M0,0 L10,5 L0,10 z\" fill=\"#475569\"/></marker></defs>")
        sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>")
        if (title.isNotBlank()) {
            sb.append("<text x=\"").append((canvasW / 2).toInt()).append("\" y=\"32\" text-anchor=\"middle\" font-size=\"18\" font-weight=\"bold\" fill=\"#0f172a\">")
                .append(esc(title)).append("</text>")
        }
        // 先画线，再画方框，线不会盖住文字
        for (e in edges) {
            val ai = index[e.from] ?: continue
            val bi = index[e.to] ?: continue
            if (ai == bi) continue
            val a = boxes[ai]; val b = boxes[bi]
            val dx = b.cx - a.cx; val dy = b.cy - a.cy
            val dist = max(Math.hypot(dx, dy), 1.0)
            val ta = edgeT(a.w, a.h, dx, dy) + 3.0 / dist
            val tb = edgeT(b.w, b.h, dx, dy) + 6.0 / dist
            val x1 = a.cx + dx * min(ta, 0.49)
            val y1 = a.cy + dy * min(ta, 0.49)
            val x2 = b.cx - dx * min(tb, 0.49)
            val y2 = b.cy - dy * min(tb, 0.49)
            sb.append("<line x1=\"").append(x1.toInt()).append("\" y1=\"").append(y1.toInt())
                .append("\" x2=\"").append(x2.toInt()).append("\" y2=\"").append(y2.toInt())
                .append("\" stroke=\"#475569\" stroke-width=\"1.6\" marker-end=\"url(#ar)\"/>")
            if (e.label.isNotBlank()) {
                val mx = ((x1 + x2) / 2).toInt(); val my = ((y1 + y2) / 2).toInt()
                val lw = textW(e.label) + 10
                sb.append("<rect x=\"").append(mx - lw / 2).append("\" y=\"").append(my - 10)
                    .append("\" width=\"").append(lw).append("\" height=\"18\" rx=\"4\" fill=\"#ffffff\" opacity=\"0.92\"/>")
                sb.append("<text x=\"").append(mx).append("\" y=\"").append(my + 4)
                    .append("\" text-anchor=\"middle\" font-size=\"12\" fill=\"#334155\">").append(esc(e.label)).append("</text>")
            }
        }
        for (bx in boxes) {
            val c = bx.node.color?.takeIf { hexColor.matches(it) }
            val fill = c ?: "#eef2ff"
            val stroke = if (c != null) "#334155" else "#4f46e5"
            val x = (bx.cx - bx.w / 2.0).toInt(); val y = (bx.cy - bx.h / 2.0).toInt()
            when (bx.node.shape) {
                "diamond" -> sb.append("<polygon points=\"")
                    .append(bx.cx.toInt()).append(',').append(y).append(' ')
                    .append(x + bx.w).append(',').append(bx.cy.toInt()).append(' ')
                    .append(bx.cx.toInt()).append(',').append(y + bx.h).append(' ')
                    .append(x).append(',').append(bx.cy.toInt())
                    .append("\" fill=\"").append(fill).append("\" stroke=\"").append(stroke).append("\" stroke-width=\"1.6\"/>")
                else -> sb.append("<rect x=\"").append(x).append("\" y=\"").append(y)
                    .append("\" width=\"").append(bx.w).append("\" height=\"").append(bx.h)
                    .append("\" rx=\"").append(if (bx.node.shape == "round") bx.h / 2 else 8)
                    .append("\" fill=\"").append(fill).append("\" stroke=\"").append(stroke).append("\" stroke-width=\"1.6\"/>")
            }
            sb.append("<text x=\"").append(bx.cx.toInt()).append("\" y=\"").append(bx.cy.toInt() + 5)
                .append("\" text-anchor=\"middle\" fill=\"#0f172a\">").append(esc(bx.node.label)).append("</text>")
        }
        sb.append("</svg>")
        return sb.toString()
    }

    /** 用户看到的页面：整张图缩放到一屏内，可以双指放大。 */
    fun page(svg: String): String =
        "<!doctype html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,minimum-scale=1,maximum-scale=6,user-scalable=yes\">" +
            "<style>html,body{margin:0;padding:0;background:#fff;height:100%}svg{display:block;width:100vw;height:100vh}</style>" +
            "</head><body>" + svg + "</body></html>"

    private val badSvg = Regex("(?i)<script|<foreignobject|<image|<use\\b|<iframe|<a\\b|\\son[a-z]+\\s*=|javascript:|href\\s*=|@import|url\\(\\s*['\"]?(https?:|data:|//)")

    /** AI 直接写的 SVG：只接受不带脚本、不带外部引用的。返回错误说明，null 表示可以用。 */
    fun checkRawSvg(svg: String): String? {
        val t = svg.trim()
        if (!t.startsWith("<svg")) return "svg 必须以 <svg 开头"
        if (!Regex("viewBox\\s*=").containsMatchIn(t.substringBefore('>'))) return "svg 标签里必须有 viewBox，例如 viewBox=\"0 0 600 400\""
        if (badSvg.containsMatchIn(t)) return "svg 里不能有脚本、链接、图片或外部引用，只能用 rect、circle、line、path、text、polygon 这类图形"
        return null
    }
}

class DiagramDrawTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "diagram.draw", version = 1, name = "画示意图",
        description = "给用户画示意图（流程图、结构图、关系图、思维导图、步骤图）并显示在 FDS 的画板里，用户可以放大、保存成图片。" +
            "两种用法，选一种：（1）画流程/关系：给 nodes（id、label、可选 shape=box|round|diamond、可选 color=#十六进制）和 edges（from、to、可选 label），" +
            "系统自动排版；layout 填 LR（从左到右，默认）或 TB（从上到下）。节点文字尽量短，最多 30 个节点。" +
            "（2）画其他图形：直接给 svg（以 <svg 开头，必须有 viewBox，只能用 rect、circle、line、path、text、polygon，不能有脚本和外部链接）。" +
            "画好后用一句话告诉用户图画了什么。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", props(
                "title" to sProp(40),
                "layout" to sProp(4),
                "nodes" to buildJsonObject {
                    put("type", "array")
                    put("maxItems", 30)
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", props("id" to sProp(20), "label" to sProp(30), "shape" to sProp(10), "color" to sProp(9)))
                        put("required", buildJsonArray { add("id"); add("label") })
                    })
                },
                "edges" to buildJsonObject {
                    put("type", "array")
                    put("maxItems", 60)
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", props("from" to sProp(20), "to" to sProp(20), "label" to sProp(20)))
                        put("required", buildJsonArray { add("from"); add("to") })
                    })
                },
                "svg" to sProp(30000)
            ))
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER, timeoutMs = 15_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "画示意图：" + (argStr(arguments, "title") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val title = argStr(arguments, "title")?.trim().orEmpty()
        val rawSvg = argStr(arguments, "svg")?.trim().orEmpty()
        val svg: String
        if (rawSvg.isNotEmpty()) {
            val bad = DiagramSvg.checkRawSvg(rawSvg)
            if (bad != null) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, bad)
            svg = rawSvg
        } else {
            val nodeArr = arguments["nodes"] as? JsonArray
            if (nodeArr == null || nodeArr.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "需要 nodes（节点列表）或 svg 其中一个")
            val nodes = ArrayList<DiagramSvg.Node>()
            val seen = HashSet<String>()
            for (el in nodeArr) {
                val o = el as? JsonObject ?: continue
                val id = argStr(o, "id")?.trim().orEmpty()
                val label = argStr(o, "label")?.trim().orEmpty()
                if (id.isEmpty() || label.isEmpty() || !seen.add(id)) continue
                nodes.add(DiagramSvg.Node(id, label, argStr(o, "shape")?.trim().orEmpty(), argStr(o, "color")?.trim()))
            }
            if (nodes.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "nodes 里没有有效节点（每个要有不重复的 id 和 label）")
            val edges = ArrayList<DiagramSvg.Edge>()
            for (el in (arguments["edges"] as? JsonArray) ?: JsonArray(emptyList())) {
                val o = el as? JsonObject ?: continue
                val f = argStr(o, "from")?.trim().orEmpty()
                val t = argStr(o, "to")?.trim().orEmpty()
                if (f in seen && t in seen) edges.add(DiagramSvg.Edge(f, t, argStr(o, "label")?.trim().orEmpty()))
            }
            val tb = argStr(arguments, "layout")?.trim()?.uppercase() == "TB"
            svg = DiagramSvg.build(title, nodes, edges, !tb)
        }
        val name = "图-" + app.fds.tools.device.WebTools.safeName(title.ifEmpty { "示意图" }).take(16)
        val file = File(WebTools.dir(context), "$name.html")
        try {
            file.writeText(DiagramSvg.page(svg))
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "未能保存示意图")
        }
        var shown = false
        try {
            context.startActivity(
                Intent(context, DiagramActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("path", file.absolutePath)
            )
            shown = true
        } catch (e: Exception) {
        }
        return buildJsonObject {
            put("saved_as", name)
            put("shown_to_user", shown)
            put("where", "也可以在「工具 → 我的工具」 里再打开")
        }
    }
}

// ---------------------------------------------------------------------------------------------
// code.run：在隔离的小环境里运行一段 JavaScript。不能联网、不能碰手机文件，有时间上限；每次都要用户确认。
// ---------------------------------------------------------------------------------------------

internal object JsSandbox {
    class Outcome(val ok: Boolean, val output: String, val result: String?, val error: String?, val stack: String = "")

    /** 隔离环境里只有 JavaScript 本身。这几样大家习惯了有，补上。 */
    private val EXTRAS = """(()=>{const g=globalThis,A='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const put=(k,v)=>{if(g[k]===undefined)Object.defineProperty(g,k,{value:v,writable:true,configurable:true})};
put('btoa',t=>{const s=String(t);let r='';for(let i=0;i<s.length;i+=3){const a=s.charCodeAt(i),b=s.charCodeAt(i+1),c=s.charCodeAt(i+2);if(a>255||b>255||c>255)throw new Error('btoa 只能处理单字节字符');
const n=a<<16|(b||0)<<8|(c||0);r+=A[n>>18]+A[n>>12&63]+(i+1<s.length?A[n>>6&63]:'=')+(i+2<s.length?A[n&63]:'=')}return r});
put('atob',t=>{const s=String(t).replace(/[\s=]/g,'');let r='',n=0,k=0;for(const c of s){const v=A.indexOf(c);if(v<0)throw new Error('atob：不是 Base64');n=(n<<6|v)&0xffffff;k+=6;if(k>=8){k-=8;r+=String.fromCharCode(n>>k&255)}}return r});
put('TextEncoder',class{encode(t=''){return Uint8Array.from(unescape(encodeURIComponent(String(t).toWellFormed?String(t).toWellFormed():String(t))),c=>c.charCodeAt(0))}});
put('TextDecoder',class{decode(b=[]){const u=b instanceof Uint8Array?b:ArrayBuffer.isView(b)?new Uint8Array(b.buffer,b.byteOffset,b.byteLength):new Uint8Array(b);let s='';for(let i=0;i<u.length;i+=8192)s+=String.fromCharCode(...u.subarray(i,i+8192));try{return decodeURIComponent(escape(s))}catch(e){throw new Error('不是 UTF-8 文字')}}});
put('structuredClone',v=>{const m=new Map();const f=x=>{if(typeof x==='function')throw new Error('函数不能复制');if(x===null||typeof x!=='object')return x;if(m.has(x))return m.get(x);let r;
if(x instanceof Date)return new Date(x);if(x instanceof RegExp)return new RegExp(x);if(ArrayBuffer.isView(x))return x.slice();if(x instanceof ArrayBuffer)return x.slice(0);
if(x instanceof Map){r=new Map();m.set(x,r);x.forEach((b,a)=>r.set(f(a),f(b)));return r}if(x instanceof Set){r=new Set();m.set(x,r);x.forEach(a=>r.add(f(a)));return r}
r=Array.isArray(x)?new Array(x.length):{};m.set(x,r);for(const k of Object.keys(x))r[k]=f(x[k]);return r};return f(v)});
})();"""

    /**
     * 执行一段返回字符串的代码。放在系统的隔离进程里；手机的 WebView 太旧、没有隔离环境时才用断网的网页内核，
     * 那时外部智能体要先问用户（见 CageGate.Query.jsIsolated）。message 可以直接给用户看。
     */
    fun eval(context: Context, script: String, timeoutMs: Long): String =
        if (!JsBox.supported) web(context, script, timeoutMs) else JsBox.eval(context, EXTRAS + script, timeoutMs)

    fun run(context: Context, code: String, timeoutMs: Long, input: String? = null, maxOut: Int = 4000): Outcome {
        val cap = maxOut.coerceIn(1, 65536)
        val script = "(function(){var out=[],remaining=$cap;" +
            "var con={log:function(){if(remaining<=0)return;var line=Array.prototype.slice.call(arguments).map(function(a){try{return typeof a==='object'?JSON.stringify(a):String(a)}catch(e){return String(a)}}).join(' ').slice(0,remaining);remaining-=line.length+1;out.push(line)}};" +
            "con.error=con.log;con.warn=con.log;con.info=con.log;" +
            "try{var f=new Function('console','input'," + JSONObject.quote(code) + ");var r=f(con," + (if (input == null) "undefined" else JSONObject.quote(input)) + ");" +
            "return JSON.stringify({ok:true,out:out,result:(r===undefined?null:(typeof r==='object'?JSON.stringify(r):String(r)))});}" +
            "catch(e){return JSON.stringify({ok:false,out:out,error:String(e),stack:String((e&&e.stack)||'')});}})()"
        val text = try { eval(context, script, timeoutMs) }
            // 外部智能体走到这里都先问过用户；隔离环境一次装不下就换网页内核
            catch (_: JsBox.TooBig) { try { web(context, script, timeoutMs) } catch (e: JsBox.Trouble) { return Outcome(false, "", null, e.message) } }
            catch (e: JsBox.Trouble) { return Outcome(false, "", null, e.message) }
        return try {
            val o = JSONObject(text)
            val lines = o.optJSONArray("out")
            val sb = StringBuilder()
            if (lines != null) for (i in 0 until lines.length()) sb.append(lines.optString(i)).append('\n')
            val res = if (o.isNull("result")) null else o.optString("result")
            Outcome(o.optBoolean("ok"), sb.toString().trimEnd().take(maxOut), res?.take(maxOut), if (o.has("error")) o.optString("error").take(500) else null, o.optString("stack").take(800))
        } catch (e: Exception) {
            Outcome(false, "", null, "读取运行结果失败")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun web(context: Context, script: String, timeoutMs: Long): String {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        val future = CompletableFuture<String?>()
        val holder = arrayOfNulls<WebView>(1)
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        main.post {
            try {
                if (future.isDone) return@post
                val wv = WebView(app)
                holder[0] = wv
                wv.settings.javaScriptEnabled = true
                wv.settings.blockNetworkLoads = true
                wv.settings.allowFileAccess = false
                wv.settings.allowContentAccess = false
                wv.settings.domStorageEnabled = false
                wv.settings.javaScriptCanOpenWindowsAutomatically = false
                wv.settings.setGeolocationEnabled(false)
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true

                    // 代码占满内存时系统会杀掉网页进程；不接这个回调，整个 FDS 会跟着闪退
                    override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean { future.complete(null); return true }

                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                        if (request?.url?.scheme == "about" || request?.url?.scheme == "data") null
                        else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (future.isDone || !started.compareAndSet(false, true)) return
                        view?.evaluateJavascript(script) { r -> future.complete(r) }
                    }
                }
                wv.loadDataWithBaseURL(null, "<html><head><meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; script-src 'unsafe-eval'; form-action 'none'; base-uri 'none'\"></head><body></body></html>", "text/html", "utf-8", null)
            } catch (e: Throwable) {
                future.complete(null)
            }
        }
        val raw: String? = try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            null
        } finally {
            future.cancel(false)
            main.post {
                try { holder[0]?.destroy() } catch (e: Throwable) { }
            }
        }
        if (raw == null) throw JsBox.Trouble("没有结果：代码运行超过 ${timeoutMs / 1000} 秒，可能存在死循环，已中止")
        return try { JSONTokener(raw).nextValue() as? String } catch (_: Exception) { null } ?: throw JsBox.Trouble("代码没有返回结果")
    }
}

class CodeRunTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.run", version = 1, name = "运行代码",
        description = "运行一小段 JavaScript 来计算或处理数据（复杂算术、统计、排序、日期换算、文本处理、验证想法）。" +
            "代码是同步的，不支持联网、setTimeout 和 Promise；想看过程用 console.log，想返回结果用 return。" +
            "处理手机中的文件：传 input_file（文件路径，如 Download/数据.csv），文件全文会放进变量 input（字符串，最大约 1.5MB），不用先把内容读出来再贴进代码，省很多字；" +
            "想把结果存成文件：传 save_to（如 Documents/结果.txt），return 的字符串（没有就用 console.log 的输出）会整个存进去，不会被截断，已有同名文件会先放进回收站。" +
            "这两项需要「文件管理」权限，读写路径都会在确认框里给用户看。" +
            "每次运行前都会请用户确认，运行不超过 10 秒。简单算术请用 calc.eval，不要用这个。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", props("code" to sProp(8000), "purpose" to sProp(60), "input_file" to sProp(300), "save_to" to sProp(300)))
            put("required", buildJsonArray { add("code") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 25_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val purpose = argStr(arguments, "purpose")?.trim().orEmpty()
        val code = (argStr(arguments, "code") ?: "").trim()
        val shown = if (code.length > 260) code.take(260) + "…（共 " + code.length + " 字）" else code
        val inF = argStr(arguments, "input_file")?.trim().orEmpty()
        val outF = argStr(arguments, "save_to")?.trim().orEmpty()
        val files = (if (inF.isNotEmpty()) "\n读取文件：$inF（只读）" else "") + (if (outF.isNotEmpty()) "\n把结果保存到：$outF" else "")
        return "运行一段 JavaScript" + (if (purpose.isNotEmpty()) "（$purpose）" else "") +
            "。代码在隔离环境中运行，不能联网，无法访问您的文件。" + files + "\n代码：\n" + shown
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val code = argStr(arguments, "code")?.trim().orEmpty()
        if (code.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "code 不能为空")
        val inPath = argStr(arguments, "input_file")?.trim().orEmpty()
        val outPath = argStr(arguments, "save_to")?.trim().orEmpty()
        var input: String? = null
        if (inPath.isNotEmpty()) {
            // 1.9.42：先在编程工作区找（files/bench/… 这类），再去手机存储找；以前只找手机存储，工作区的文件总说不存在
            val ws = try { CodeWorkspace.resolve(context, inPath.trimStart('/')) } catch (e: Exception) { null }
            val f = if (ws != null && ws.isFile) ws else app.fds.tools.files.FsGuard.resolve(context, inPath)
            if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "input_file 不存在：$inPath（工作区和手机存储中均未找到）")
            if (f.length() > 1_500_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件过大（超过 1.5MB），请先让代码只处理一部分，或换其他方式")
            val bytes = f.readBytes()
            if (bytes.take(512).count { it.toInt() == 0 } > 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这不是文字文件")
            input = app.fds.tools.files.DocText.decode(bytes)
        }
        var target: File? = null
        if (outPath.isNotEmpty()) {
            val t = app.fds.tools.files.FsGuard.resolve(context, outPath)
            app.fds.tools.files.FsGuard.requireNotRoot(t)
            if (t.isDirectory) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "save_to 是文件夹，请写到具体文件名")
            target = t
        }
        val r = JsSandbox.run(context, code, 10_000, input, if (target != null) 1_500_000 else 4000)
        var savedChars = -1
        if (r.ok && target != null) {
            val text = r.result ?: r.output
            if (text.isNotEmpty()) {
                target.parentFile?.mkdirs()
                if (target.exists()) app.fds.tools.files.moveToRecycle(context, target, true)
                target.writeText(text)
                savedChars = text.length
            }
        }
        return buildJsonObject {
            put("ok", r.ok)
            if (r.output.isNotEmpty()) put("output", r.output.take(4000))
            if (r.result != null) put("result", r.result.take(4000))
            if (r.error != null) put("error", r.error)
            if (savedChars >= 0) { put("saved_to", outPath); put("saved_chars", savedChars) }
            else if (target != null && r.ok) put("note", "代码没有返回内容，未保存文件")
        }
    }
}
