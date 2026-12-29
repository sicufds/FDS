package app.fds.browse

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 内置电脑版浏览器：每个智能体一个页面，放在 FDS 自己的一块看不见的屏幕上（宽 1280，和电脑一样；比电脑高，一屏能看更多），不占用户的屏幕，也不挡他的手。
 * 登录由用户自己做，登录状态存在手机里，下次还在。用户随时能打开看、伸手接着做、关掉。
 * 用户点了「常驻」的页面不会被收起来，手机重启后自己回到原来的地方，见 [BrowserService]。
 * 能不能进这个网站、能不能按这个按钮：先由权限管理判断，再过 [PageRules]。
 */
object Browser {
    const val W = 1280; const val H = 1600
    private const val MOST = 3
    private const val IDLE = 30 * 60_000L
    private const val CHANNEL = "fds_browser"; internal const val NOTE = 4310
    /** 用户自己打开的那一页。 */
    const val USER = "user"

    internal val main = Handler(Looper.getMainLooper())
    /** 用户正开着浏览器的页面看：他可能在登录，这时智能体截不到手机屏幕。 */
    internal val lookers: MutableSet<Any> = ConcurrentHashMap.newKeySet()
    internal val looking: Boolean get() = lookers.isNotEmpty()
    private val pages = ConcurrentHashMap<String, Page>()
    /** 收起来的页面：下次用时从这里重新打开。 */
    private val left = ConcurrentHashMap<String, String>()
    private lateinit var ctx: Context
    private lateinit var script: String; private lateinit var stub: String

    fun list(): List<Page> = pages.values.sortedByDescending { it.used }
    fun of(subject: String): Page? = pages[subject]
    /** 权限判断要知道现在在哪个网站。 */
    fun urlOf(subject: String): String = pages[subject]?.place ?: left[subject].orEmpty()

    @Synchronized fun open(c: Context, subject: String, name: String): Page {
        ctx = c.applicationContext; if (!::script.isInitialized) { fun read(n: String) = ctx.assets.open(n).use { it.readBytes().decodeToString() }
            script = read("page-read.js"); stub = read("page-frame.js").replace("/*PAGE*/", script) }
        pages[subject]?.let { if (!it.dead) return it.also { p -> p.used = System.currentTimeMillis() }; close(subject) }
        while (pages.size >= MOST) { val old = pages.values.filter { !it.watched && !it.keep }.minByOrNull { it.used } ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "已经开着 $MOST 个页面，都在用。请用户关掉一个"); put(old) }
        val p = onMain { Page(ctx, subject, name, script, stub) }; pages[subject] = p; note(); main.removeCallbacks(tick); main.postDelayed(tick, 60_000); return p
    }
    /** 收起来，记住停在哪。 */
    private fun put(p: Page) { if (p.place.isNotEmpty()) left[p.subject] = p.place; pages.remove(p.subject); main.post { p.destroy() } }
    fun lastOf(subject: String): String? = left.remove(subject)
    fun close(subject: String) { save(subject, null); left.remove(subject); pages.remove(subject)?.let { p -> main.post { p.destroy() } }; if (::ctx.isInitialized) note() }
    fun closeAll() { if (::ctx.isInitialized) store().edit().clear().apply(); left.clear(); pages.keys.toList().forEach(::close); if (::ctx.isInitialized) note() }

    // ---- 常驻 ----

    private fun store() = ctx.getSharedPreferences("fds_browser_keep", Context.MODE_PRIVATE)
    private fun save(subject: String, p: Page?) { if (!::ctx.isInitialized) return
        if (p == null) store().edit().remove(subject).apply() else if (p.place.isNotEmpty()) store().edit().putString(subject, p.name + "\n" + p.place).apply() }
    fun keep(p: Page, on: Boolean) { p.keep = on; save(p.subject, p.takeIf { on }); note() }
    /** FDS 启动时：把常驻的页面打开，回到原来的地方。付款、账号这类网站不自己打开。 */
    fun restore(c: Context) { ctx = c.applicationContext; val all = store().all
        for ((subject, v) in all) { val (name, url) = (v as? String)?.split('\n', limit = 2)?.takeIf { it.size == 2 } ?: continue; val h = CageHost.of(url)
            if (pages[subject] != null || h.isEmpty() || PageRules.site(h) != null || PageRules.inside(h)) continue
            if (subject != USER && app.fds.OnBehalf.name(ctx, subject) == null) { save(subject, null); continue }
            try { open(ctx, subject, name).also { it.keep = true; note(); it.load(url) } } catch (_: Exception) { left[subject] = url } } }
    /** 测试用：像进程没了一样，页面都丢掉，常驻的记录留着。 */
    internal fun lose() { left.clear(); for (p in pages.values.toList()) { pages.remove(p.subject, p); onMain { p.destroy() } } }
    /** 常驻的页面崩溃了就重新打开。 */
    private fun revive() { val l = pages.values.filter { it.keep && it.dead && !it.watched }; if (l.isEmpty()) return
        Thread { for (p in l) try { val u = p.place; pages.remove(p.subject, p); main.post { p.destroy() }; open(ctx, p.subject, p.name).also { it.keep = true; if (u.isNotEmpty()) it.load(u) } } catch (_: Exception) { } }.start() }

    private val tick: Runnable = Runnable { revive(); val now = System.currentTimeMillis(); pages.values.filter { !it.watched && !it.keep && now - it.used > IDLE }.forEach(::put); note(); if (pages.isNotEmpty()) main.postDelayed(tick, 60_000) }

    internal fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val l = CountDownLatch(1); var v: Result<T>? = null; main.post { v = runCatching(block); l.countDown() }
        if (!l.await(15, TimeUnit.SECONDS)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "浏览器没有响应，稍后再试"); return v!!.getOrThrow()
    }

    internal fun note() { try {
        val nm = ctx.getSystemService(NotificationManager::class.java); val n = notice(); if (n == null) { BrowserService.stop(); nm.cancel(NOTE); return }
        // 有常驻的页面：用前台服务托着，不然切到后台一会儿系统就把它关了
        if (list().any { it.keep }) { if (BrowserService.show(ctx, n)) return } else BrowserService.stop()
        nm.notify(NOTE, n)
        // 刚从前台服务换成普通通知时，系统移走旧的可能比这条新的还晚，会把新的一起带走：过一会儿看一眼，没了就补上
        main.postDelayed({ try { if (list().none { it.keep } && nm.activeNotifications.none { it.id == NOTE }) notice()?.let { nm.notify(NOTE, it) } } catch (_: Exception) { } }, 1_000)
    } catch (_: Exception) { } }
    internal fun notice(): Notification? { val nm = ctx.getSystemService(NotificationManager::class.java); val l = list(); if (l.isEmpty()) return null
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "内置浏览器", NotificationManager.IMPORTANCE_LOW))
        fun go(code: Int, close: Boolean) = PendingIntent.getActivity(ctx, code, Intent(ctx, BrowserActivity::class.java).putExtra("close", close).putExtra("page", l[0].subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view).setOngoing(true).setOnlyAlertOnce(true).setContentTitle("内置浏览器开着 ${l.size} 个网页")
            .setContentText(l.joinToString("；") { it.name + "：" + it.host.ifEmpty { "空白页" } }).setContentIntent(go(11, false)).addAction(Notification.Action.Builder(null, "全部关掉", go(12, true)).build()).build()
    }

    /** 一个页面。除了写明的，都要在主线程调用。 */
    @SuppressLint("SetJavaScriptEnabled")
    class Page internal constructor(private val c: Context, val subject: String, val name: String, private val script: String, stub: String) {
        @Volatile var used = System.currentTimeMillis()
        /** 用户正打开着看。 */
        @Volatile var watched = false
        /** 用户伸过手了：他离开之前，智能体不动。 */
        @Volatile var yours = false
        /** 用户要它一直开着。 */
        @Volatile var keep = false
        @Volatile var dead = false; private set
        @Volatile var url = ""; private set
        @Volatile var title = ""; private set
        /** 最后一个真正的网址。空白页、网页自己拼出来的页面，都算在它原来的网站头上。 */
        @Volatile var place = ""; private set
        val host: String get() = CageHost.of(place)
        private fun at(u: String) { url = u; if (u.startsWith("http")) { place = u; if (keep) save(subject, this) } }
        /** 用户自己在用时，网页问「确定吗」就给他看。 */
        @Volatile internal var asker: ((String, (Boolean) -> Unit) -> Unit)? = null
        /** 这个智能体不能去的网站，每次动手前更新。空 = 用户自己在用，不限制。 */
        @Volatile internal var banned: (String) -> String? = { null }
        /** 上一次被拦下的跳转、网页弹过的话，说一次就清掉。 */
        @Volatile internal var said = ""
        @Volatile private var starts = 0
        /** 换过几次页面。 */
        internal val turn get() = starts
        /** 网页要给的一个文件，还没有下载。智能体做下一步之前不换：用户同意的是哪个，下的就是哪个。 */
        @Volatile internal var file: PageFiles.Offer? = null
        /** 用户自己在用时：网页给文件、要文件，都直接问他。 */
        @Volatile internal var taker: ((PageFiles.Offer) -> Unit)? = null
        @Volatile internal var picker: ((Intent, (Array<android.net.Uri>?) -> Unit) -> Boolean)? = null
        /** 智能体准备交给网页的文件，网页来要时给它，只给一次。 */
        @Volatile internal var give: android.net.Uri? = null

        private val sink = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2).apply { setOnImageAvailableListener({ r -> try { r.acquireLatestImage()?.close() } catch (_: Exception) { } }, back) }
        private val display: VirtualDisplay = c.getSystemService(DisplayManager::class.java).createVirtualDisplay("fds-browser", W, H, 160, sink.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION)
        private val room = Presentation(c, display.display, android.R.style.Theme_Material_Light_NoActionBar)
        internal val web: WebView
        /** 嵌在网页里、属于别的网站的框。 */
        internal val frames: Frames

        init {
            web = WebView(room.context)
            web.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false; setSupportMultipleWindows(false); mediaPlaybackRequiresUserGesture = true
                useWideViewPort = true; loadWithOverviewMode = true; builtInZoomControls = true; displayZoomControls = false; setGeolocationEnabled(false); mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                // 按电脑上的 Chrome 来，网站才会给电脑版页面。版本号用手机上这个内核真实的
                val v = Regex("Chrome/([\\d.]+)").find(userAgentString)?.groupValues?.get(1) ?: "130.0.0.0"
                userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$v Safari/537.36" }
            CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
            frames = Frames(web).also { it.start(stub) }
            web.webViewClient = object : WebViewClient() {
                override fun onPageStarted(v: WebView, u: String, icon: Bitmap?) { starts++; frames.clear(); at(u) }
                override fun doUpdateVisitedHistory(v: WebView, u: String, reload: Boolean) { at(u); title = v.title.orEmpty() }
                override fun onPageFinished(v: WebView, u: String) { at(v.url ?: u); title = v.title.orEmpty(); CookieManager.getInstance().flush(); note(); if (u.startsWith("http")) hook() }
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { val u = r.url
                    // 嵌在网页里的预览（例如 PDF）常是网页自己拼出来的，不是要打开别的应用
                    if (!r.isForMainFrame && u.scheme in setOf("about", "data", "blob")) return false
                    if (r.isForMainFrame && (u.scheme == "blob" || u.scheme == "data")) { grab(u.toString(), "", 0); return true }
                    if (u.scheme != "https" && u.scheme != "http") { said = "网页想打开别的应用，没有让它打开"; return true }
                    if (!r.isForMainFrame) return false
                    val no = stop(u.host.orEmpty()) ?: return false; said = "没有去 ${u.host}：$no"; return true }
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                    if (PageRules.inside(r.url.host.orEmpty()) && (r.url.scheme == "http" || r.url.scheme == "https")) WebResourceResponse("text/plain", "utf-8", 403, "No", emptyMap(), "".byteInputStream()) else null
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { dead = true; return true }
            }
            web.setDownloadListener { u, _, how, mime, size -> val o = PageFiles.offer(u, how, mime, size); if (o != null) offer(o) else if (u.startsWith("blob:") || u.startsWith("data:")) grab(u, mime.orEmpty(), 0) else offer(null) }
            web.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(v: WebView, r: android.webkit.ValueCallback<Array<android.net.Uri>>, p: FileChooserParams): Boolean {
                    val mine = give; val ask = picker; give = null
                    if (mine != null) r.onReceiveValue(arrayOf(mine))
                    else if (yours && ask != null) { val i = p.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.mode == FileChooserParams.MODE_OPEN_MULTIPLE); if (!ask(i) { r.onReceiveValue(it) }) r.onReceiveValue(null) }
                    else { said = "网页在要一个文件，已经取消。用 browser.upload 写上编号和手机里的文件"; r.onReceiveValue(null) }
                    return true }
                override fun onReceivedTitle(v: WebView, t: String?) { title = t.orEmpty() }
                override fun onPermissionRequest(r: PermissionRequest) = r.deny()
                override fun onJsAlert(v: WebView, u: String, m: String, r: JsResult): Boolean { if (yours) asker?.invoke(m.take(500)) { } else said = "网页弹出：" + m.take(200); r.confirm(); return true }
                // 智能体在用时，网页问「确定吗」一律当作取消：多半是删除、离开这类不好恢复的事
                override fun onJsConfirm(v: WebView, u: String, m: String, r: JsResult): Boolean { val a = asker; if (yours && a != null) { a(m.take(500)) { if (it) r.confirm() else r.cancel() }; return true }; said = "网页问「${m.take(200)}」，已经替你选了取消。要确定的话请用户自己来"; r.cancel(); return true }
                override fun onJsPrompt(v: WebView, u: String, m: String, d: String?, r: android.webkit.JsPromptResult): Boolean { said = "网页要你填：" + m.take(200) + "，已经取消"; r.cancel(); return true }
                override fun onJsBeforeUnload(v: WebView, u: String, m: String, r: JsResult): Boolean { r.confirm(); return true }
            }
            room.window!!.apply { setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE); setBackgroundDrawable(android.graphics.drawable.ColorDrawable(-1)) }
            room.setContentView(web, android.view.ViewGroup.LayoutParams(-1, -1)); room.show(); web.viewTreeObserver.addOnDrawListener { fresh = true }
        }
        private fun offer(o: PageFiles.Offer?) { val t = taker
            if (o == null) { said = "网页给了一个文件，但是拿不出来，存不下来。看看它有没有别的下载方式"; if (yours) t?.invoke(PageFiles.NONE) }
            else if (yours && t != null) t(o) else if (file == null) { file = o; said = "网页要下载「${o.name}」${o.sized()}，还没有下。要的话用 browser.download，会先问用户" } }
        /** 网页自己拼出来的文件：先让网页留住它，名字和大小记下来。 */
        private fun grab(u: String, mime: String, turn: Int) { if (dead) return
            web.evaluateJavascript("(function(){try{return ${if (turn == 0) "__fdsp.grab(${JsonPrimitive(u)})" else "__fdsp.grabbed()"}}catch(e){return null}})()") { v ->
                val r = try { Json.parseToJsonElement((Json.parseToJsonElement(v) as JsonPrimitive).content) as JsonObject } catch (_: Exception) { null }
                if (r?.yes("wait") == true && turn < 20) main.postDelayed({ grab(u, mime, turn + 1) }, 150) else if (r?.yes("again") == true) Unit /* 同一次点击已经说过了 */ else offer(if (r == null || r.num("size") == null) null else PageFiles.made(r.str("name"), mime.ifEmpty { r.str("type") }, r.num("size")!!.toLong(), place)) } }
        /** 网页刚做好一个文件要给人，系统却没有说：在这里接住。wait = 等名字和大小记下来再走。在后台线程调用。 */
        internal fun made(wait: Boolean) { if (!js("__fdsp.want()").yes("want")) return; main.post { grab("", "", 0) }
            val end = SystemClock.uptimeMillis() + 3_000; while (wait && file == null && said.isEmpty() && SystemClock.uptimeMillis() < end) Thread.sleep(30) }
        /** 存下网页给的文件，返回名字和大小。在后台线程调用。 */
        internal fun save(o: PageFiles.Offer, agent: String, from: String = place, stop: (String) -> String? = { null }): Pair<String, Long> = if (!o.made) PageFiles.save(c, o, agent, from, stop)
            else PageFiles.keep(c, o) { k, size -> val end = SystemClock.uptimeMillis() + 20_000; var v: String? = null
                while (v == null) { val r = js("__fdsp.piece($k,$size)"); if (r.yes("gone") || SystemClock.uptimeMillis() > end) throw ToolException(ErrorCodes.EXECUTION_FAILED, "网页已经换了，这个文件没有了。回到那一页重新点一次下载"); if (r.yes("wait")) Thread.sleep(15) else v = r.str("v") }
                android.util.Base64.decode(v, android.util.Base64.DEFAULT) }

        /** 这个网站进不进得去。用户自己动手时只拦本机和局域网。 */
        internal fun stop(h: String): String? = if (PageRules.inside(h)) "不能访问本机或局域网地址" else if (yours || subject == USER) null else PageRules.site(CageHost.normal(h)) ?: banned(CageHost.normal(h))

        internal fun destroy() { dead = true; CookieManager.getInstance().flush(); try { web.stopLoading(); room.setContentView(android.view.View(c)); web.destroy() } catch (_: Exception) { }
            try { room.dismiss() } catch (_: Exception) { }; display.release(); sink.close() }

        /** 上次拿走画面以后，网页又画过新的。 */
        @Volatile internal var fresh = true
        /** 把现在的画面拷一份给用户看，拷完在主线程回来。不把这块屏幕直接接过去：有的手机那样是黑的，而拷出来的在哪都有。 */
        internal fun copy(to: Bitmap, done: (Boolean) -> Unit) { if (dead) return done(false); fresh = false
            try { android.view.PixelCopy.request(room.window!!, to, { r -> main.post { done(r == android.view.PixelCopy.SUCCESS) } }, back) } catch (_: Exception) { main.post { done(false) } } }
        /** 正给用户看这一页的是谁。只有他能说「不看了」：连开两次时，先开的退下去不能把后开的画面收走。 */
        @Volatile internal var viewer: Any? = null
        /** 用户在看时，网页里的视频也画进这一份画面里，不单独成一层，不然拷不到。 */
        internal fun seen(on: Boolean) { watched = on; if (!dead) web.setLayerType(if (on) android.view.View.LAYER_TYPE_HARDWARE else android.view.View.LAYER_TYPE_NONE, null) }
        internal fun hook() { if (!dead) web.evaluateJavascript(script) { } }
        /** 用户的手。坐标已经换算成页面这块屏幕上的。 */
        fun touch(e: MotionEvent) { if (!dead) web.dispatchTouchEvent(e) }

        // ---- 下面这些在后台线程调用 ----

        internal fun js(code: String): JsonObject {
            val l = CountDownLatch(1); var out: String? = null; val at = starts
            main.post { try { web.evaluateJavascript(script) { }; web.evaluateJavascript("(function(){try{return $code}catch(e){return JSON.stringify({error:String(e)})}})()") { out = it; l.countDown() } } catch (_: Exception) { l.countDown() } }
            if (!l.await(12, TimeUnit.SECONDS)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "网页没有响应，可以用 browser.go 重新载入")
            val s = try { (Json.parseToJsonElement(out ?: "null") as? JsonPrimitive)?.contentOrNull } catch (_: Exception) { null }
            return try { Json.parseToJsonElement(s!!) as JsonObject } catch (_: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, if (at != starts) "页面刚刚换了，重新读一次" else "这个页面读不出来") }
        }
        /** 问这一层：frame 空 = 网页自己，不空 = 嵌着的框。 */
        internal fun ask(frame: Frames.Frame?, what: String, vararg a: kotlinx.serialization.json.JsonElement): JsonObject = if (frame != null) frames.call(frame, what, *a) else js("__fdsp.$what(${a.joinToString(",")})")
        /** 光标、手指停在嵌着的框上时，一层层往里问，直到问到真正的那个东西。返回它在哪一层。 */
        internal fun deep(what: String, vararg a: kotlinx.serialization.json.JsonElement): Pair<Frames.Frame?, JsonObject> { var at: Frames.Frame? = null; var r = ask(null, what, *a)
            repeat(4) { val f = r["frame"] as? JsonObject ?: return at to r; at = frames.wait(f, at, System.currentTimeMillis() + 800) ?: return at to JsonObject(mapOf("none" to JsonPrimitive(true), "closed" to JsonPrimitive(true)))
                r = if ("x" in r) ask(at, what, r["x"]!!, r["y"]!!) else ask(at, what, *a) }; return at to r }
        /** 等页面载入、内容不再大变。最多等 most 毫秒。 */
        internal fun settle(most: Long, first: Long = 250, frame: Frames.Frame? = null) { val end = SystemClock.uptimeMillis() + most; Thread.sleep(first); var last = -1; var calm = 0
            while (SystemClock.uptimeMillis() < end) { if (dead) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这个页面崩溃了，重新打开试试")
                val o = try { js("__fdsp.state()") } catch (_: ToolException) { null }; val n = (o?.num("moved")?.toInt() ?: -2) + (if (frame == null) 0 else try { frames.call(frame, "state").num("moved")?.toInt() ?: 0 } catch (_: ToolException) { return settle(maxOf(500, end - SystemClock.uptimeMillis()), 300) })
                if (o?.str("ready") == "complete" && kotlin.math.abs(n - last) <= 3) { if (++calm >= 2) return } else calm = 0
                last = n; Thread.sleep(200) } }
        internal fun load(u: String) { val before = starts; onMain { web.loadUrl(u) }; val end = SystemClock.uptimeMillis() + 8_000; while (starts == before && said.isEmpty() && SystemClock.uptimeMillis() < end) Thread.sleep(50); settle(12_000) }
        /** 等画面跟上网页现在的样子。刚滚动完就点，手指会落在旧位置上，等于没点。返回 false = 等了 2 秒还没跟上，这时不能点。 */
        internal fun drawn(): Boolean { val l = CountDownLatch(1); onMain { web.postVisualStateCallback(0, object : WebView.VisualStateCallback() { override fun onComplete(id: Long) { web.postOnAnimation { web.postOnAnimation { l.countDown() } } } }) }
            if (!l.await(2, TimeUnit.SECONDS)) return false; Thread.sleep(60); return true }
        /** 像手指点了一下。 */
        internal fun tap(x: Float, y: Float) = onMain { val t = SystemClock.uptimeMillis()
            // 按下和松开一次发完，相隔 60 毫秒写在事件里：分两次发，手机一卡就隔得太久，网页会当成长按，等于没点
            for ((act, at) in listOf(MotionEvent.ACTION_DOWN to t - 60, MotionEvent.ACTION_UP to t)) MotionEvent.obtain(t - 60, at, act, x, y, 0).let { it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; web.dispatchTouchEvent(it); it.recycle() } }
        internal fun key(code: Int) = onMain { web.requestFocus(); web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
        internal fun shot(): Bitmap? { val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); val l = CountDownLatch(1); var ok = false
            main.post { try { android.view.PixelCopy.request(room.window!!, b, { ok = it == android.view.PixelCopy.SUCCESS; l.countDown() }, back) } catch (_: Exception) { l.countDown() } }
            l.await(5, TimeUnit.SECONDS); return b.takeIf { ok } }
    }
    private val back by lazy { Handler(HandlerThread("fds-browser").apply { start() }.looper) }

    internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    internal fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    internal fun JsonObject.yes(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
    internal fun JsonObject.item() = PageRules.Item(str("kind"), str("label"), str("value"), yes("secret"), yes("search"), yes("submit"), str("to"), yes("off"), if (this["on"] is JsonPrimitive) yes("on") else null)
}

internal object CageHost {
    fun normal(h: String) = h.lowercase().trimEnd('.')
    fun of(url: String): String = try { android.net.Uri.parse(url).host?.let(::normal).orEmpty() } catch (_: Exception) { "" }
}
