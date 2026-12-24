package app.fds.webai

import app.fds.OnBehalf
import app.fds.tools.ext.isEcho as isEchoReply

import app.fds.tools.ext.ExtModels as WebImgModels

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.webai.config.WebSiteConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** 一次提问的结果。status：OK / NEED_LOGIN（要登录）/ NEED_HUMAN（要人工验证）/ LIMIT（额度用完或太频繁）/ TIMEOUT / ERROR。 */
/** raw：服务方给的原文（现在只有 ChatGPT 取得到）。页面文字会丢掉代码块的标记，也可能少几行，认命令时用原文。 */
class WebReply(val status: String, val text: String, val detail: String = "", val raw: String? = null)

/** 和一个网页版 AI 的对话。 */
interface WebPage {
    var cancelled: Boolean
    fun ask(text: String, newChat: Boolean, maxWaitMs: Long = 120_000, images: List<java.io.File> = emptyList(), chat: String? = null): WebReply
}

/**
 * 一个网站的网页会话：网页放在 FDS 自己的悬浮窗里，用你自己的账号登录。
 * 平时窗口是透明、点不到的（但网页保持“可见”，才能正常跑脚本）；需要你登录或看一眼时展开。
 * 网页被系统回收（内存吃紧）时会自动重建，登录状态保存在 Cookie 里。
 */
class WebAiSession(private val app: Context, val config: WebSiteConfig) : WebPage {
    private val main = Handler(Looper.getMainLooper())
    private val askLock = Any()

    @Volatile private var webView: WebView? = null
    @Volatile private var root: LinearLayout? = null
    @Volatile private var params: WindowManager.LayoutParams? = null
    @Volatile private var loaded = false
    @Volatile private var rendererGone = false
    @Volatile private var expanded = false

    // ---------- 主线程工具 ----------

    private class Box<T> { var v: T? = null; var e: Throwable? = null }

    private fun <T> onMain(timeoutMs: Long = 10_000, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        val box = Box<T>()
        main.post {
            try { box.v = block() } catch (t: Throwable) { box.e = t }
            latch.countDown()
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IllegalStateException("主线程忙，网页没响应")
        box.e?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return box.v as T
    }

    private fun evalJs(script: String, timeoutMs: Long = 10_000): String {
        val latch = CountDownLatch(1)
        val out = StringBuilder()
        main.post {
            try {
                val v = webView
                if (v == null) latch.countDown()
                else v.evaluateJavascript(script) { r -> out.append(r ?: ""); latch.countDown() }
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val raw = out.toString()
        if (raw.isEmpty() || raw == "null") return ""
        return try {
            val el = Json.parseToJsonElement(raw)
            (el as? JsonPrimitive)?.contentOrNull ?: raw
        } catch (e: Exception) {
            raw
        }
    }

    private fun evalObj(script: String): JsonObject? = try {
        Json.parseToJsonElement(evalJs(script)) as? JsonObject
    } catch (e: Exception) {
        null
    }

    // ---------- 网页和窗口 ----------

    @SuppressLint("SetJavaScriptEnabled", "InflateParams")
    private fun ensureView() {
        if (webView != null && !rendererGone) return
        onMain {
            destroyLocked()
            rendererGone = false
            loaded = false
            val wv = WebView(app)
            val s = wv.settings
            s.javaScriptEnabled = true
            s.domStorageEnabled = true
            s.allowFileAccess = false
            s.allowContentAccess = false
            s.setSupportMultipleWindows(false)
            s.mediaPlaybackRequiresUserGesture = true
            s.cacheMode = WebSettings.LOAD_DEFAULT
            // 去掉 “; wv” 标记：有的网站会拒绝内嵌网页登录
            s.userAgentString = s.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    loaded = true
                    CookieManager.getInstance().flush()
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val scheme = request?.url?.scheme ?: return true
                    return scheme != "https" && scheme != "http"
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    rendererGone = true
                    return true
                }
            }
            val bar = LinearLayout(app).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(0xFF222222.toInt())
                setPadding(24, 12, 24, 12)
            }
            bar.addView(TextView(app).apply {
                text = "网页大脑 · " + config.name + "（在这里登录或处理验证）"
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 13f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(Button(app).apply {
                text = "半屏"
                setOnClickListener {
                    fullScreen = !fullScreen
                    text = if (fullScreen) "半屏" else "全屏"
                    applyExpandedSize()
                }
            })
            bar.addView(Button(app).apply {
                text = "刷新"
                setOnClickListener { loaded = false; webView?.reload() }
            })
            bar.addView(Button(app).apply {
                text = "收起"
                setOnClickListener { show(false) }
            })
            val container = LinearLayout(app).apply { orientation = LinearLayout.VERTICAL }
            container.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            container.addView(wv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            bar.visibility = android.view.View.GONE
            val lp = WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (app.resources.displayMetrics.heightPixels * 0.72).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                COLLAPSED_FLAGS,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.BOTTOM
            lp.alpha = 0f
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.addView(container, lp)
            webView = wv
            root = container
            params = lp
            expanded = false
        }
    }

    /** 展开（给你登录、看一眼）或收起（透明、点不到，但网页保持运行）。 */
    fun show(on: Boolean) {
        // 网页因为空闲被释放了：先重建再展开（以前这里直接返回，点了没反应）
        if (on && root == null) {
            try { ensureView(); if (!loaded) navigate(config.url) } catch (e: Exception) { }
        }
        val r = root ?: return
        try {
            onMain {
                val lp = params ?: return@onMain
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                lp.flags = if (on) EXPANDED_FLAGS else COLLAPSED_FLAGS
                lp.alpha = if (on) 1f else 0f
                // 展开：铺满整个屏幕（登录、验证码要看得清）；键盘弹出时网页自动上移。收起：恢复原来的高度。
                lp.height = if (on && fullScreen) ViewGroup.LayoutParams.MATCH_PARENT else (app.resources.displayMetrics.heightPixels * 0.72).toInt()
                lp.softInputMode = if (on) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                val barView = r.getChildAt(0)
                barView.setPadding(24, if (on && fullScreen) statusBarHeight() + 12 else 12, 24, 12)
                (r.getChildAt(0)).visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
                expanded = on
                wm.updateViewLayout(r, lp)
                if (!on) CookieManager.getInstance().flush()
                if (on) idleHandler.removeCallbacks(idleRelease) else scheduleIdle()
            }
        } catch (e: Exception) {
        }
    }

    /** 展开状态下切换半屏 / 全屏。 */
    @Volatile private var fullScreen = true

    private fun applyExpandedSize() {
        try {
            onMain {
                val r = root ?: return@onMain
                val lp = params ?: return@onMain
                if (!expanded) return@onMain
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                lp.height = if (fullScreen) ViewGroup.LayoutParams.MATCH_PARENT else (app.resources.displayMetrics.heightPixels * 0.72).toInt()
                r.getChildAt(0).setPadding(24, if (fullScreen) statusBarHeight() + 12 else 12, 24, 12)
                wm.updateViewLayout(r, lp)
            }
        } catch (e: Exception) {
        }
    }

    private fun statusBarHeight(): Int {
        val id = app.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) app.resources.getDimensionPixelSize(id) else 0
    }

    /** 展开前确保网页已创建并打开了网址（给“打开网页（登录）”按钮用）。 */
    fun open(): WebReply {
        if (!Settings.canDrawOverlays(app)) return WebReply("ERROR", "", "需要先给 FDS 悬浮窗权限")
        return try {
            ensureView()
            if (!loaded) navigate(config.url)
            show(true)
            WebReply("OK", "", "已打开，请在网页里登录。登录好后点“收起”。")
        } catch (e: Exception) {
            WebReply("ERROR", "", "打不开网页：" + (e.message ?: ""))
        }
    }

    private fun navigate(url: String) {
        loaded = false
        onMain { webView?.loadUrl(url) }
    }

    /** 内存吃紧时释放网页；登录状态在 Cookie 里，下次提问会重建。 */
    fun release() {
        try { onMain { destroyLocked() } } catch (e: Exception) { }
    }

    private fun destroyLocked() {
        try {
            CookieManager.getInstance().flush()
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            root?.let { try { wm.removeView(it) } catch (e: Exception) { } }
            webView?.apply { stopLoading(); destroy() }
        } catch (e: Exception) {
        }
        webView = null
        root = null
        params = null
        loaded = false
    }

    // ---------- 提问 ----------

    private fun ensureDriver() {
        val has = evalJs("(function(){return !!(window.__fds&&window.__fds.v===" + WebAiDriver.VERSION + ")})()")
        if (has != "true") {
            evalJs(WebAiDriver.JS)
            if (config.quirkJs.isNotBlank()) evalJs(config.quirkJs)
        }
    }

    private fun status(): JsonObject? {
        ensureDriver()
        return evalObj("window.__fds&&window.__fds.status(" + config.toScriptJson() + ")")
    }

    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull ?: 0
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull ?: ""

    /** 用户点了停止：正在等网页的 ask() 马上结束，不用等到超时。 */
    @Volatile
    override var cancelled = false

    /** 最近一次提问走到哪一步了（给“诊断”看，卡住时能知道卡在哪）。 */
    @Volatile
    var trace: String = "还没提过问"
    private var traceStart = 0L

    /** 1.9.181：这一次提问的完整步骤（以前只留最后一步），发送失败时一起返回，不用人截图也知道卡在哪。 */
    private val traceLog = java.util.ArrayList<String>()
    private fun note(msg: String) {
        trace = "已过 " + ((System.currentTimeMillis() - traceStart) / 1000) + " 秒：" + msg
        synchronized(traceLog) { if (traceLog.size > 40) traceLog.removeAt(0); traceLog.add(trace) }
    }
    private fun traceDump(): String = synchronized(traceLog) { traceLog.joinToString("\n") }

    private fun sleep(ms: Long) {
        if (cancelled) throw IllegalStateException("已停止")
        try { Thread.sleep(ms) } catch (e: InterruptedException) {
            Thread.currentThread().interrupt(); throw IllegalStateException("已停止")
        }
    }

    /** 把一段话发给网页里的 AI，等它答完，返回回复文字。阻塞，要在后台线程调用。 */
    @Volatile
    var asking = false

    // 一阵子没人用就把网页收掉：一个后台常驻的整屏网页会一直耗电、拖慢整机。登录状态存在 Cookie 里，下次提问再自动重建。
    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val idleRelease = Runnable {
        if (!asking && !expanded) Thread { try { release() } catch (e: Exception) { } }.start()
    }

    private fun scheduleIdle() {
        idleHandler.removeCallbacks(idleRelease)
        idleHandler.postDelayed(idleRelease, IDLE_MS)
    }

    override fun ask(text: String, newChat: Boolean, maxWaitMs: Long, images: List<java.io.File>, chat: String?): WebReply = synchronized(askLock) {
        idleHandler.removeCallbacks(idleRelease)
        asking = true
        pendingImages = images
        targetChat = chat?.takeIf { allowedChat(it) }
        try {
            val r = OnBehalf.asking(app, config.id, maxWaitMs, { it.status == "OK" }) { askRounds(text, newChat && targetChat == null, maxWaitMs) }
            lastChat = currentHref()
            r
        } finally { asking = false; pendingImages = emptyList(); targetChat = null; scheduleIdle() }
    }

    // 指定对话：用上次回答时记下的对话网址，接着那一个对话问（不靠 FDS 自己记上下文）
    @Volatile private var targetChat: String? = null
    /** 最近一次问完时网页所在的对话网址。 */
    @Volatile var lastChat: String? = null
        private set

    /** 只允许同一网站的 https 对话网址，不能拿它去打开别的网站。 */
    fun allowedChat(url: String): Boolean = try {
        val u = java.net.URL(url); val home = java.net.URL(config.url)
        u.protocol == "https" && u.host.equals(home.host, ignoreCase = true) && url.length <= 500
    } catch (e: Exception) { false }

    /** 1.9.179：用真实的触摸点发送按钮（网页脚本的 click 有些网站不认）。点到了返回 true。 */
    private fun nativeTapSend(): Boolean = try {
        val r = evalObj("window.__fds.sendRect(" + config.toScriptJson() + ")")
        if (r == null || !r.bool("ok")) { note("没找到发送按钮位置：" + (r?.toString() ?: "脚本无返回")); false } else {
            val x = ((r["x"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: -1f)
            val y = ((r["y"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: -1f)
            val dpr = ((r["dpr"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: 1f)
            if (x < 0 || y < 0) false else {
                onMain {
                    val v = webView ?: return@onMain
                    val px = x * dpr; val py = y * dpr
                    val t0 = android.os.SystemClock.uptimeMillis()
                    val down = android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, px, py, 0)
                    val up = android.view.MotionEvent.obtain(t0, t0 + 60, android.view.MotionEvent.ACTION_UP, px, py, 0)
                    v.dispatchTouchEvent(down); v.dispatchTouchEvent(up)
                    down.recycle(); up.recycle()
                }
                note("用真实触摸点了发送按钮 @" + x + "," + y + " dpr=" + dpr)
                true
            }
        }
    } catch (e: Exception) { false }

    private fun currentHref(): String? = try {
        (evalObj("JSON.stringify({u:location.href})")?.get("u") as? JsonPrimitive)?.contentOrNull
    } catch (e: Exception) { null }

    /** 1.9.31：这一句要一起发给网页 AI 的图片。 */
    @Volatile private var pendingImages: List<java.io.File> = emptyList()

    /**
     * 把图片放进网页的输入区：先找网页里的「上传文件」控件直接塞进去；没有就模拟「粘贴一张图」。
     * 大多数网页版（DeepSeek、Kimi、豆包…）至少支持一种。返回放成功几张。
     */
    private fun attachImages(files: List<java.io.File>): Int {
        var ok = 0
        for (f in files.take(4)) {
            val b64: String = try { WebImgModels.jpegBase64(f) } catch (e: Throwable) { continue }
            val js = "(function(b64,name){try{" +
                "var bin=atob(b64),u=new Uint8Array(bin.length);for(var i=0;i<bin.length;i++)u[i]=bin.charCodeAt(i);" +
                "var file=new File([u],name,{type:'image/jpeg'});var dt=new DataTransfer();dt.items.add(file);" +
                "var ins=[].slice.call(document.querySelectorAll('input[type=file]'));" +
                "var inp=ins.filter(function(x){return (x.accept||'').indexOf('image')>=0})[0]||ins[0];" +
                "if(inp){inp.files=dt.files;inp.dispatchEvent(new Event('change',{bubbles:true}));inp.dispatchEvent(new Event('input',{bubbles:true}));return JSON.stringify({ok:true,via:'input'});}" +
                "var ed=document.querySelector('textarea,[contenteditable=true]');if(!ed)return JSON.stringify({ok:false,err:'no input'});" +
                "ed.focus();var ev=new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true});ed.dispatchEvent(ev);" +
                "return JSON.stringify({ok:true,via:'paste'});}catch(e){return JSON.stringify({ok:false,err:String(e)})}})(" +
                Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(b64)) + "," +
                Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(f.nameWithoutExtension.take(40) + ".jpg")) + ")"
            val r = evalObj(js)
            note("放图 " + f.name + "：" + (r?.toString()?.take(120) ?: "脚本没响应"))
            if (r != null && r.bool("ok")) ok++
            sleep(2500) // 等网页把图传上去
        }
        if (ok > 0) sleep(2000)
        return ok
    }

    private fun askRounds(text: String, newChat: Boolean, maxWaitMs: Long): WebReply {
        var r = askOnce(text, newChat, maxWaitMs, false)
        if (r.status == "PAGE_ERROR") {
            // The site showed its own error ("account switched", "something went wrong"): refresh the page once and send again.
            try { CookieManager.getInstance().flush() } catch (e: Exception) { }
            r = askOnce(text, newChat, maxWaitMs, !newChat)
            if (r.status == "PAGE_ERROR") {
                show(true)
                r = WebReply("ERROR", "", r.detail + "。刷新后还是这样，请在展开的网页里确认账号已登录、没有在别处切换账号，再重试。")
            }
        }
        return r
    }

    /** 上一句实际放进网页的图片张数。 */
    @Volatile var lastImagesSent = 0

    // ===== 1.9.38：取回网页 AI 画好的图（通用做法，不靠某个网站的选择器）=====
    // 发送前记下页面里已有的大图；回复完后再等一会儿，出现的新大图就是它画的。
    @Volatile private var harvestDir: java.io.File? = null
    @Volatile var harvested: List<java.io.File> = emptyList()
    private var baseImgs: Set<String> = emptySet()

    private val IMG_LIST_JS = "(function(){var o=[];[].slice.call(document.images).forEach(function(i){" +
        "if(i.naturalWidth>=200&&i.naturalHeight>=200){var r=i.getBoundingClientRect();o.push({s:i.currentSrc||i.src,w:i.naturalWidth,h:i.naturalHeight,c:i.complete,v:r.width>40})}});" +
        "return JSON.stringify({imgs:o})})()"

    private fun pageImgs(): List<JsonObject> = try {
        ((evalObj(IMG_LIST_JS)?.get("imgs")) as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
    } catch (e: Exception) { emptyList() }

    /** 先在网页里取（blob:、data:、同站地址都行），取不到再带着登录 Cookie 自己下载。 */
    private fun fetchImg(src: String, out: java.io.File): Boolean {
        val key = "__fdsimg" + (System.nanoTime() % 100000)
        val start = "(function(u){window." + key + "=null;fetch(u,{credentials:'include'}).then(function(r){return r.blob()}).then(function(b){" +
            "var f=new FileReader();f.onload=function(){window." + key + "=String(f.result)};f.readAsDataURL(b)})" +
            ".catch(function(e){window." + key + "='ERR'});return 'ok'})(" + Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(src)) + ")"
        evalJs(start)
        for (i in 0 until 40) {
            sleep(500)
            val len = evalJs("String((window.$key||'').length)").trim('"').toIntOrNull() ?: 0
            if (len == 3 && evalJs("window.$key").contains("ERR")) break
            if (len > 100) {
                // 分段读回来（evaluateJavascript 一次返回太长会被截断）
                val sb = StringBuilder(); var off = 0; val step = 400_000
                while (off < len) {
                    val part = evalJs("window.$key.substr($off,$step)", 20_000)
                    sb.append(try { Json.parseToJsonElement(part).let { (it as JsonPrimitive).content } } catch (e: Exception) { part.trim('"') })
                    off += step
                }
                evalJs("window.$key=null")
                val b64 = sb.toString().substringAfter("base64,", "")
                if (b64.isEmpty()) break
                return try { out.writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT)); out.length() > 1000 } catch (e: Exception) { false }
            }
        }
        if (!src.startsWith("http")) return false
        return try {
            val c = java.net.URL(src).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            CookieManager.getInstance().getCookie(src)?.let { c.setRequestProperty("Cookie", it) }
            webView?.settings?.userAgentString?.let { c.setRequestProperty("User-Agent", it) }
            c.inputStream.use { inp -> out.outputStream().use { inp.copyTo(it) } }
            out.length() > 1000
        } catch (e: Exception) { note("下载图片失败：" + e.message); false }
    }

    /** 回复写完后：等新的大图出现并加载完（画图比打字慢），再把它们存下来。 */
    private fun harvestImages(maxWaitMs: Long) {
        val dir = harvestDir ?: return
        dir.mkdirs()
        val deadline = System.currentTimeMillis() + maxWaitMs
        var lastSig = ""; var stableSince = System.currentTimeMillis()
        var fresh: List<JsonObject> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            sleep(2000)
            val now = pageImgs().filter { (it["s"] as? JsonPrimitive)?.contentOrNull?.let { s -> s !in baseImgs } == true }
            val sig = now.joinToString("|") { (it["s"] as JsonPrimitive).content + it["c"] }
            if (sig != lastSig) { lastSig = sig; stableSince = System.currentTimeMillis(); fresh = now; continue }
            val allDone = now.isNotEmpty() && now.all { it.bool("c") }
            if (allDone && System.currentTimeMillis() - stableSince >= 5000) break
        }
        note("新出现的大图 " + fresh.size + " 张")
        val got = ArrayList<java.io.File>()
        for ((i, im) in fresh.take(4).withIndex()) {
            val src = (im["s"] as? JsonPrimitive)?.contentOrNull ?: continue
            val f = java.io.File(dir, "web_" + System.currentTimeMillis() % 1000000 + "_" + i + ".png")
            if (fetchImg(src, f)) got.add(f) else f.delete()
        }
        harvested = got
    }

    /** 让网页 AI 画图，把画好的图存到 dir。返回回复和存下的图。 */
    fun askForImages(prompt: String, dir: java.io.File, maxWaitMs: Long = 240_000): Pair<WebReply, List<java.io.File>> = synchronized(askLock) {
        idleHandler.removeCallbacks(idleRelease)
        asking = true; harvestDir = dir; harvested = emptyList()
        try {
            val r = OnBehalf.asking(app, config.id, maxWaitMs, { it.status == "OK" }) { askRounds(prompt, true, maxWaitMs) }
            r to harvested
        } finally { asking = false; harvestDir = null; scheduleIdle() }
    }

    private fun askOnce(text: String, newChat: Boolean, maxWaitMs: Long, reload: Boolean): WebReply {
        traceStart = System.currentTimeMillis()
        synchronized(traceLog) { traceLog.clear() }
        note("开始，要发 " + text.length + " 字，newChat=" + newChat + "，reload=" + reload)
        if (!Settings.canDrawOverlays(app)) return WebReply("ERROR", "", "需要先给 FDS 悬浮窗权限（网页要放在悬浮窗里运行）")
        return try {
            ensureView()
            if (reload) { loaded = false; onMain { webView?.reload() } }
            else if (targetChat != null) { if (!loaded || currentHref() != targetChat) navigate(targetChat!!) }
            else if (newChat || !loaded) navigate(config.startUrl())
            note("等页面加载")
            // 等页面加载
            var waited = 0L
            while (!loaded && waited < 30_000) { sleep(300); waited += 300; if (rendererGone) break }
            if (rendererGone) return WebReply("ERROR", "", "网页被系统回收了，已准备重建，请重试")

            // 等输入框出现；没登录或要验证就停下来让你处理
            note("等输入框")
            var st: JsonObject? = null
            var ready = false
            waited = 0L
            while (waited < 25_000) {
                st = status()
                if (st != null && st.bool("human")) { show(true); return WebReply("NEED_HUMAN", "", "网站要求人工验证，请在展开的网页里完成后再试") }
                if (st != null && st.bool("ready") && !st.bool("loggedOut")) { ready = true; break }
                if (st != null && st.bool("loggedOut")) { show(true); return WebReply("NEED_LOGIN", "", "还没登录（或登录过期了），请在展开的网页里登录后再试") }
                sleep(1000); waited += 1000
            }
            if (!ready) {
                show(true)
                return WebReply("NEED_HUMAN", "", "网页里没找到输入框（可能没登录、有弹窗，或网站改版了）。已展开网页，看一眼；改版的话用“诊断”把结果发给我。")
            }

            val imgs = pendingImages
            if (imgs.isNotEmpty()) { val n = attachImages(imgs); note("图片放进去 $n/" + imgs.size + " 张"); lastImagesSent = n }
            note("正在写入并发送")
            if (harvestDir != null) baseImgs = pageImgs().mapNotNull { (it["s"] as? JsonPrimitive)?.contentOrNull }.toSet()
            val before = st!!.int("replies")
            val baseline = st.str("last")
            val sent = evalObj("window.__fds.send(" + config.toScriptJson() + "," + Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(text)) + ",'auto')")
            if (sent != null && sent.str("err") == "limit") return WebReply("LIMIT", "", "网站提示额度用完：" + sent.str("limit").take(120) + "（换一个对话或等额度恢复）")
            if (sent == null || !sent.bool("ok")) return WebReply("ERROR", "", "没能写进输入框：" + (sent?.str("err") ?: "脚本没响应"))

            // 保险：有的网站第二句话（在已有对话里）会没发出去。1.5 秒后检查，没发出去就补发，最多 3 次。
            val textJson = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(text))
            // 1.9.184：ChatGPT 写入文字后要过一会儿才把「听写」换成「发送」按钮，以前 3 秒内就放弃了。现在最多等 30 秒。
            for (k in 1..12) {
                sleep(2500)
                // 1.9.182：只看输入框里还有没有字。以前「回复数变多」就当成已发送——长对话里旧消息加载出来也会变多，结果从没补发。
                val so = evalObj("window.__fds.sentState(" + config.toScriptJson() + ")")
                val ss = so?.str("s") ?: "sent"
                note("发送状态：$ss")
                // 1.9.190：页面上写着额度用完——不再狂点发送，直接如实返回
                if (ss == "limit") return WebReply("LIMIT", "", "网站提示额度用完：" + (so?.str("t") ?: "").take(120) + "（换一个对话或等额度恢复）")
                if (ss == "sent") break
                note("发送没成功（$ss），补发第 $k 次")
                if (!nativeTapSend()) evalObj("window.__fds.kick(" + config.toScriptJson() + "," + textJson + ")")
            }
            // 1.9.172：确认我们这句真的出现在对话里。以前在长对话里发送失败时，会把页面上已有的旧回复当成新回复返回（假装问到了）。
            val probe = text.trim().lines().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(30)
            val probeJs = "(function(p){var u=[].slice.call(document.querySelectorAll('[data-message-author-role=user]'));" +
                "var box=document.querySelector('#prompt-textarea,textarea,[contenteditable=true]');var bt=box?(box.value||box.innerText||''):'';" +
                "if(bt.indexOf(p)>=0)return JSON.stringify({ok:false});" +
                "if(u.length){for(var i=u.length-1;i>=0&&i>=u.length-6;i--){if((u[i].innerText||'').indexOf(p)>=0)return JSON.stringify({ok:true})}}" +
                "var t=document.body.innerText||'';return JSON.stringify({ok:t.indexOf(p)>=0})})(" +
                Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(probe)) + ")"
            var posted = probe.isEmpty()
            for (k in 0 until 40) {
                if (posted) break
                posted = evalObj(probeJs)?.bool("ok") == true
                if (!posted) sleep(500)
            }
            if (!posted) {
                val btns = try { evalJs("(function(){var o=[];[].slice.call(document.querySelectorAll('button,[role=button]')).forEach(function(b){var r=b.getBoundingClientRect();if(r.width>0&&r.bottom>innerHeight-260)o.push((b.getAttribute('aria-label')||'')+'|'+(b.getAttribute('data-testid')||'')+'|'+(b.id||'')+'|'+(b.disabled?'dis':'')+'@'+Math.round(r.left)+','+Math.round(r.top))});return o.join(' ; ')})()").take(1500) } catch (e: Exception) { "" }
                note("输入框附近的按钮：" + btns)
                // 网页上有「额度用完 / 限制」之类的提示就直说，别报成发送失败
                val limit = try { evalObj("(function(){var t=(document.body.innerText||'').slice(-4000);" +
                    "var m=t.match(/[^\\n]*(额度已用完|使用额度|使用上限|次数已用完|请稍后再试|usage limit|reached the limit|limit reached|You've hit|rate limit|Too many requests)[^\\n]*/i);" +
                    "return JSON.stringify({ok:!!m,t:m?m[0].slice(0,200):''})})()") } catch (e: Exception) { null }
                if (limit?.bool("ok") == true) {
                    val why = (limit["t"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    return WebReply("ERROR", "", "这家网页 AI 的额度用完了（网页提示：$why）。不是 FDS 或连接的问题，等额度恢复或换一家。")
                }
                return WebReply("ERROR", "", "消息没发出去。步骤：\n" + traceDump())
            }
            note("已发送，等回复（发送前回复数 $before）")
            // 等回复出现并稳定
            val deadline = System.currentTimeMillis() + maxWaitMs
            var started = false
            var last = ""
            var lastGenerating = false
            var lastReplies = 0
            var stableSince = 0L
            var sawGenerating = false
            val afterJs = "(function(p){var u=[].slice.call(document.querySelectorAll('[data-message-author-role]'));if(!u.length)return JSON.stringify({known:false});" +
                "var k=-1;for(var i=u.length-1;i>=0;i--){if(u[i].getAttribute('data-message-author-role')==='user'&&u[i].innerText.indexOf(p)>=0){k=i;break}}" +
                "if(k<0)return JSON.stringify({known:false});var o=[];for(var j=k+1;j<u.length;j++){if(u[j].getAttribute('data-message-author-role')==='assistant')o.push(window.__fdsText?window.__fdsText(u[j]):u[j].innerText)}" +
                "return JSON.stringify({known:true,t:o.join('\\n')})})(" + Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(probe)) + ")"
            while (System.currentTimeMillis() < deadline) {
                sleep(1000)
                if (rendererGone) return WebReply("ERROR", last, "网页被系统回收了，请重试")
                val s = status() ?: continue
                if (s.bool("human")) { show(true); return WebReply("NEED_HUMAN", last, "网站要求人工验证，请在展开的网页里完成") }
                if (s.bool("loggedOut") && !started) { show(true); return WebReply("NEED_LOGIN", last, "登录过期了，请在展开的网页里重新登录后再试") }
                if (WebAiSignals.looksLikeLimit(s.str("limitText"))) return WebReply("LIMIT", last, "网站提示额度用完或请求太频繁：" + s.str("limitText").take(80))
                val pageError = s.str("pageError")
                if (pageError.isNotEmpty() && !started) return WebReply("PAGE_ERROR", "", "网页提示：$pageError")
                // 1.9.107：网页改版后，「最后一条」可能读到的是我们刚发的问题。这不算回复，继续等 AI 的新消息
                // 1.9.173：能分清发言人的网站（ChatGPT 等），只认我们这句之后的回复。
                // 长对话里旧消息会陆续加载，「回复数变多」和「最后一条变了」都可能是旧消息。
                val after = evalObj(afterJs)
                val anchored = after?.bool("known") == true
                val rawNow = if (anchored) after!!.str("t") else s.str("last")
                val now = if (isEchoReply(text, rawNow)) "" else rawNow
                note("等回复：回复数=" + s.int("replies") + "（发送前 $before），已读到 " + now.length + " 字，生成中=" + s.bool("generating") +
                    (if (s.bool("diffUsed")) "，用了文字差异兜底" else "") + (if (s.bool("genericUsed")) "，用了通用选择器" else "") + "，已开始=" + started)
                // 1.9.172：只有回复数变多、或看到「正在生成」后文字变了，才算新回复开始（长对话里旧回复慢慢加载出来也会让「最后一条」变化）
                if (s.bool("generating")) sawGenerating = true
                if (!started && (if (anchored) now.isNotBlank() else (s.int("replies") > before || (sawGenerating && now.isNotBlank() && now != baseline)))) started = true
                if (!started) continue
                if (now != last) { last = now; stableSince = System.currentTimeMillis(); continue }
                lastGenerating = s.bool("generating")
                lastReplies = s.int("replies")
                val still = System.currentTimeMillis() - stableSince
                // If the "still generating" sign never goes away (a wrong selector), trust a text that stopped changing for a good while.
                // 网页还显示「正在生成」时，对方可能只是在长时间思考/用工具（一答分好几段）：只有不动很久才当作选择器失效而收尾
                if (last.isNotBlank() && ((!lastGenerating && still >= config.stableSeconds * 1000L) || still >= maxOf(config.stableSeconds * 3000L, if (lastGenerating) 360_000L else 15_000L))) {
                    CookieManager.getInstance().flush()
                    if (WebAiSignals.looksLikeLimit(last)) return WebReply("LIMIT", last.trim(), "网站提示额度用完或请求太频繁：" + last.trim().take(80))
                    if (harvestDir != null) harvestImages(maxOf(30_000L, deadline - System.currentTimeMillis()))
                    // 1.9.127：网页只把长代码的前几十行放进页面，读不全。ChatGPT 先用你自己的登录取这条回复的原文。
                    val full = try { fullReply() } catch (e: Exception) { null }
                    if (fullPending && System.currentTimeMillis() < deadline - 5_000) {
                        note("页面文字停了，但服务方说还没写完，接着等")
                        stableSince = System.currentTimeMillis()
                        continue
                    }
                    if (full != null) {
                        // 以页面文字为准，只把被截断的代码换成原文里的完整代码（原文夹着网站自己的排版标记，不能直接用）
                        val merged = WebRich.merge(last, full)
                        if (merged != last) note("补全了被截断的代码：" + last.length + " → " + merged.length + " 字")
                        return WebReply("OK", merged.trim(), raw = full)
                    }
                    return WebReply("OK", last.trim())
                }
            }
            // 只出图不出字的回复不会触发上面的“文字稳定”，到这里再收一次图
            if (harvestDir != null) { harvestImages(20_000); if (harvested.isNotEmpty()) return WebReply("OK", last.trim()) }
            WebReply("TIMEOUT", last.trim(), (if (started) "超时，回复可能还没写完" else "超时，网页没有出现新回复（发送可能没成功，或回复的选择器没对上，用“诊断”看看）") +
                "（回复数 $lastReplies，生成中=$lastGenerating，已读到 ${last.length} 字）")
        } catch (e: Exception) {
            WebReply("ERROR", "", e.message ?: "未知错误")
        }
    }

    /**
     * 取最后一条回复的原文（只对 ChatGPT）。在网页里用你已登录的身份读本次对话，不经过 FDS 保存任何凭证。
     * 取不到就返回 null，照旧用页面上的文字。
     */
    @Volatile private var fullPending = false

    private fun fullReply(): String? {
        fullPending = false
        if (!config.url.contains("chatgpt.com") && !config.url.contains("chat.openai.com")) return null
        val key = "__fdsfull"
        evalJs("""(function(){window.$key=null;var m=location.pathname.match(/\/c\/([\w-]+)/);if(!m){window.$key='ERR';return 'no id';}
            fetch('/api/auth/session',{credentials:'include'}).then(function(r){return r.json()}).then(function(j){
              return fetch('/backend-api/conversation/'+m[1],{credentials:'include',headers:{Authorization:'Bearer '+j.accessToken}});
            }).then(function(r){return r.json()}).then(function(c){
              var map=c.mapping||{},id=c.current_node,out='',pend=false;var cur=map[id]&&map[id].message;
              if(!cur||(cur.author&&cur.author.role==='user')||(cur.status&&cur.status!=='finished_successfully'))pend=true;
              for(var g=0;id&&g<60;g++){var n=map[id];if(!n)break;var msg=n.message;
                if(msg&&msg.author&&msg.author.role==='user')break;
                if(msg&&msg.author&&msg.author.role==='assistant'&&msg.content&&msg.content.content_type==='text'){
                  var t=(msg.content.parts||[]).filter(function(x){return typeof x==='string'}).join('\n');
                  if(t.trim()){out=t;break;}
                }
                id=n.parent;}
              window.$key=out?((pend?'P|':'D|')+out):(pend?'P|':'ERR');
            }).catch(function(e){window.$key='ERR'});return 'ok'})()""")
        for (i in 0 until 20) {
            sleep(500)
            val len = evalJs("String(window.$key===null?-1:window.$key.length)").trim('"').toIntOrNull() ?: -1
            if (len < 0) continue
            if (len == 3 && evalJs("window.$key") == "ERR") return null
            val sb = StringBuilder(); var off = 0; val step = 200_000
            while (off < len) {
                sb.append(evalJs("window.$key.substr($off,$step)", 20_000))
                off += step
            }
            evalJs("window.$key=null")
            val raw = sb.toString()
            // 1.9.129：网页上的字停了不等于写完（它可能在中间想一会儿）。服务方说还没写完，就告诉调用方接着等。
            fullPending = raw.startsWith("P|")
            return WebRich.strip(raw.removePrefix("P|").removePrefix("D|")).ifBlank { null }
        }
        return null
    }

    /** 失败时看一眼页面结构：有哪些输入框、按钮、疑似回复的元素，方便调整配方。 */
    fun diagnose(): String {
        // While a question is being answered the page is busy: don't wait for it, just report how far it got.
        if (asking) return "【正在提问中，没有打断它】进度：" + trace
        return diagnoseLocked()
    }

    private fun diagnoseLocked(): String = synchronized(askLock) {
        try {
            ensureView()
            if (!loaded) navigate(config.url)
            var waited = 0L
            while (!loaded && waited < 20_000) { sleep(300); waited += 300 }
            sleep(1500)
            ensureDriver()
            "【最近一次提问】" + trace + "\n" + evalJs("window.__fds&&window.__fds.diagnose(" + config.toScriptJson() + ")").ifBlank { "脚本没有返回内容" }
        } catch (e: Exception) {
            "诊断失败：" + (e.message ?: "")
        }
    }

    companion object {
        private const val IDLE_MS = 60_000L
        private const val COLLAPSED_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        private const val EXPANDED_FLAGS = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }
}
