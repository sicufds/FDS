package app.fds.browse

import android.view.MotionEvent
import app.fds.CageRuntime
import app.fds.browse.Browser.str
import kotlinx.serialization.json.*
import org.junit.Assert.*

/** 内置浏览器在看不见的屏幕上真的能看、能点、能填、能截图；不用联网，网页是现写的。 */
internal object BrowserCheck {
    private const val HTML = """<!doctype html><meta name=viewport content="width=device-width"><title>一</title><body style="margin:0;background:#2040ff"><h1>你好</h1>
<button id=b style="width:200px;height:60px" onclick="document.title='点到了';this.textContent='点过'">按我</button><input id=i placeholder="名字" oninput="document.title='填了'+this.value"><input type=password placeholder="密码">
<form action="/no" onsubmit="document.title='提交了';return false"><input name=q placeholder="搜索"></form><button id=c onclick="document.title=confirm('删掉？')?'删了':'没删'">删</button>
<a href="https://www.alipay.com/">付款去</a><a href="http://192.168.1.1/">路由器</a><button onclick="document.title='发出去了'">点赞</button><div style="height:4000px"></div><button onclick="document.title='底下'">底下</button></body>"""

    fun run(c: android.content.Context, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        val me = "local:web-test"; val tools = BrowserTool.all(c).associateBy { it.descriptor.id.removePrefix("browser.") }
        fun use(id: String, vararg p: Pair<String, Any>) = CageRuntime.calledBy(me, Any()) { tools.getValue(id).execute(buildJsonObject { p.forEach { (k, v) -> when (v) { is Int -> put(k, v); is Boolean -> put(k, v); else -> put(k, v.toString()) } } }) }
        fun why(id: String, vararg p: Pair<String, Any>) = runCatching { use(id, *p) }.exceptionOrNull()?.message.orEmpty()
        fun number(text: String, word: String) = Regex("\\[(\\d+)] [^\\n\\[]*$word").find(text)?.groupValues?.get(1)?.toInt() ?: throw AssertionError("no $word in $text")
        try {
            assertTrue("尚未打开" in why("read"))
            val t = System.nanoTime(); val p = Browser.open(c, me, "测试"); note("browser: page in ${(System.nanoTime() - t) / 1_000_000} ms")
            fun put(base: String) { onMain { p.web.loadDataWithBaseURL(base, HTML, "text/html", "utf-8", base) }; p.settle(15_000, 800); assertEquals(CageHost.of(base), p.host) }
            put("https://page.example.com/a")
            note("browser: " + p.js("JSON.stringify({w:innerWidth,h:innerHeight,r:devicePixelRatio,v:document.visibilityState,ua:navigator.userAgent})")); assertEquals("visible", p.js("JSON.stringify({v:document.visibilityState})").str("v"))
            val text = use("read").str("text"); note("browser: read " + text.replace('\n', '|').take(500)); assertTrue(text, "你好" in text)
            val hit = use("click", "n" to number(text, "按我")); assertEquals("点到了", hit.str("title")); assertTrue(hit.str("text"), "点过" in hit.str("text"))
            assertEquals("只说变化: $hit", "true", hit.str("changed_only")); assertTrue(hit.str("text"), "名字" !in hit.str("text")); var now = use("read").str("text"); assertEquals("编号不变", number(text, "名字"), number(now, "名字")); use("read", "find" to "密码").str("text").let { assertTrue(it, "密码" in it && "提交" !in it && it.length < 200) }; val typed = use("type", "n" to number(now, "名字"), "text" to "小明 abc"); note("browser: typed $typed"); assertEquals("true", typed.str("typed")); assertEquals("填了小明 abc", p.js("JSON.stringify({t:document.title})").str("t"))
            assertTrue("本人填写" in why("type", "n" to number(now, "密码"), "text" to "x"))
            use("type", "n" to number(now, "搜索"), "text" to "词"); assertEquals("提交了", use("go", "action" to "enter").str("title"))
            now = use("read").str("text"); val asked = use("click", "n" to number(now, "「删」")); assertEquals("没删", asked.str("title")); assertTrue(asked.toString(), "取消" in asked.str("notice"))
            // 点不过去的地方：付款网站、局域网
            now = use("read").str("text"); for (w in listOf("付款去", "路由器")) { val r = runCatching { use("click", "n" to number(now, w)) }; note("browser: $w -> ${r.getOrNull()?.str("notice") ?: r.exceptionOrNull()?.message}"); assertEquals("page.example.com", p.host); now = use("read").str("text") }
            // 画面
            val far = use("click", "n" to number(now, "底下")); assertEquals("底下", far.str("title")); val shot = p.shot()!!; val blue = (0 until 100).count { shot.getPixel(700 + it, 400) and 0xffffff == 0x2040ff }; note("browser: shot ${shot.width}x${shot.height}, blue $blue"); assertTrue(blue > 80)
            assertEquals("true", use("go", "action" to "up").str("moved"))
            // 给用户看的那一份：不管网页动没动，拷出来都是真的画面
            val copied = java.util.concurrent.CountDownLatch(1); val seen = android.graphics.Bitmap.createBitmap(Browser.W, Browser.H, android.graphics.Bitmap.Config.ARGB_8888); var got = false
            onMain { p.seen(true); p.copy(seen) { got = it; copied.countDown() } }; assertTrue("copied", copied.await(5, java.util.concurrent.TimeUnit.SECONDS) && got); assertEquals(0x2040ff, seen.getPixel(900, 500) and 0xffffff); onMain { p.seen(false) }
            // 用户伸手：智能体停下；他走了再继续
            p.yours = true; assertTrue("正在使用" in why("read")); p.yours = false
            // 社交网站只看不发，同一个页面换个地址
            put("https://x.com/home"); now = use("read").str("text"); assertTrue("只看不发" in why("click", "n" to number(now, "点赞"))); assertEquals("一", p.js("JSON.stringify({t:document.title})").str("t"))
            // 搜索框里写的是热搜词，也认得出来；评论、弹幕照样不替用户写
            onMain { p.web.loadDataWithBaseURL("https://www.bilibili.com/", "<form id=nav-searchform onsubmit=\"document.title='搜'+q.value;return false\"><div class=nav-search-content><input class=nav-search-input name=q placeholder=今天的热词></div></form><div class=comment-box><div class=search-x><input placeholder=发一条评论></div></div><textarea placeholder=写点什么></textarea>", "text/html", "utf-8", "https://www.bilibili.com/") }; p.settle(15_000, 800)
            now = use("read").str("text"); use("type", "n" to number(now, "今天的热词"), "text" to "安卓 智能体").let { assertEquals("true", it.str("typed")) }; assertEquals("搜安卓 智能体", use("go", "action" to "enter").str("title"))
            for (w in listOf("发一条评论", "写点什么")) assertTrue(w, "只看不发" in why("type", "n" to number(now, w), "text" to "x"))
            put("https://www.alipay.com/"); assertTrue(why("read"), "付款或银行" in why("read"))
            assertEquals("true", use("close").str("closed")); assertTrue(Browser.of(me) == null); assertTrue("尚未打开" in why("read"))
        } finally { Browser.close(me) }
    }

    private fun page(p: Browser.Page, html: String, onMain: (() -> Unit) -> Unit) { onMain { p.web.loadDataWithBaseURL("https://page.example.com/a", html, "text/html", "utf-8", "https://page.example.com/a") }; p.settle(15_000, 800) }
    private fun wait(what: String, ms: Long = 15_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(100) } }

    /** 网页来要文件：准备好的那一个交给它，它真的读得到内容；没准备就取消。网页给文件：先记下来，要了才下，带着后缀存好。 */
    fun files(c: android.content.Context, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        val me = "local:web-test"
        try {
            val p = Browser.open(c, me, "测试")
            page(p, """<body style="margin:0"><button style="width:300px;height:100px" onclick="f.click()">上传</button><input type=file id=f style="display:none" onchange="const r=new FileReader();r.onload=()=>document.title=this.files[0].name+'='+r.result;r.readAsText(this.files[0])"><a style="display:block;height:100px;width:300px" href="https://codeload.github.com/sicufds/fds-relay/zip/refs/heads/main">下载</a></body>""", onMain)
            p.tap(100f, 50f); wait("asked without a file: ${p.said}") { "browser.upload" in p.said }; p.said = ""
            val f = java.io.File(c.cacheDir, "share").apply { mkdirs() }.let { java.io.File(it, "测试 文件.txt") }.apply { writeText("你好 abc") }
            p.give = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f); p.tap(100f, 50f)
            wait("page reads the file: ${p.js("JSON.stringify({t:document.title})")}") { p.js("JSON.stringify({t:document.title})").str("t") == "测试 文件.txt=你好 abc" }; assertNull(p.give)
            val online = try { java.net.InetAddress.getByName("codeload.github.com"); true } catch (_: Exception) { false }; note("browser: online $online"); assertTrue("no network", online)
            p.tap(100f, 150f); wait("offers a file: ${p.said}", 30_000) { p.file != null }; val o = p.file!!; note("browser: offered ${o.name} ${o.sized()} from ${o.host}"); assertTrue(o.name, o.name.endsWith(".zip")); assertTrue(p.said, "browser.download" in p.said)
            val saved = app.fds.net.Downloads.fetch(c, PageFiles.job(o, "Mozilla/5.0", p.place, emptySet(), true)); assertEquals("$saved", "true", saved["saved"].toString()); val name = saved.str("filename"); val size = app.fds.net.Downloads.items.last { it.saved == name }.done; note("browser: saved $name $size"); assertTrue(size > 1000)
            val got = c.contentResolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf("_id", "_size"), "_display_name=?", arrayOf(name), null)!!.use { assertTrue(it.moveToFirst()); it.getLong(0) to it.getLong(1) }; assertEquals(size, got.second)
            val at = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, got.first); assertEquals("PK", c.contentResolver.openInputStream(at)!!.use { s -> ByteArray(2).also { s.read(it) }.decodeToString() }); c.contentResolver.delete(at, null, null)
            assertTrue("本机或局域网" in runCatching { app.fds.net.Downloads.fetch(c, PageFiles.job(PageFiles.Offer("http://127.0.0.1/a.zip", "a.zip", "", 0), "x", p.place, emptySet(), false)) }.exceptionOrNull()!!.message!!)
            assertTrue("自己的网站不许去时停下", "禁止" in runCatching { app.fds.net.Downloads.fetch(c, PageFiles.job(PageFiles.Offer(o.url, "b.zip", "", 0), "x", p.place, setOf(o.host), false)) }.exceptionOrNull()!!.message!!)
        } finally { Browser.close(me) }
    }

    /** 嵌着别的网站的框：智能体读得到、点得到、填得进，密码照样不填；用户点了再打字也填得进。网页自己拼出来的文件，地址马上作废了也存得完整。 */
    fun boxes(c: android.content.Context, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        val me = "local:web-test"; val tools = BrowserTool.all(c).associateBy { it.descriptor.id.removePrefix("browser.") }
        fun use(id: String, vararg p: Pair<String, Any>) = CageRuntime.calledBy(me, Any()) { tools.getValue(id).execute(buildJsonObject { p.forEach { (k, v) -> if (v is Int) put(k, v) else put(k, v.toString()) } }) }
        fun number(text: String, word: String) = Regex("\\[(\\d+)] [^\\n\\[]*$word").find(text)?.groupValues?.get(1)?.toInt() ?: throw AssertionError("no $word in $text")
        try {
            val p = Browser.open(c, me, "测试"); note("browser: frames on ${p.frames.on}, webview ${android.webkit.WebView.getCurrentWebViewPackage()?.versionName}"); assertTrue("new enough", p.frames.on || android.os.Build.VERSION.SDK_INT < 34)
            // data: 开头的框和外面不是一家，外面的代码读不进去
            val box = android.net.Uri.encode("<meta charset=utf-8><body style='margin:0'><input style='width:300px;height:60px' placeholder=账号><input type=password placeholder=密码><button style='height:60px' onclick=\"this.textContent='点过'\">登录</button><select><option>甲<option>乙</select><div style='height:900px'></div><button onclick=\"this.textContent='到底'\">最下面</button></body>")
            page(p, """<body style="margin:0"><script>window.ev=[];for(const k of ['pointerdown','pointercancel','click','scroll'])addEventListener(k,e=>{ev.push(k+" "+(e.target.id||e.target.nodeName)+" "+Math.round(scrollY)+" "+Math.round(e.clientY||0))},true);addEventListener('error',e=>ev.push("error "+e.message))</script><h1>外面</h1><div style="height:2500px"></div><iframe style="width:900px;height:400px;margin-left:50px;border:5px solid" src="data:text/html,$box"></iframe><p>后面</p>
<button id=e onclick="const d=new Uint8Array(2000000);for(let i=0;i<d.length;i++)d[i]=i%251;const a=document.createElement('a');a.href=window.URL.createObjectURL(new Blob([d]));a.download='销量 表.csv';a.click();window.URL.revokeObjectURL(a.href)">导出</button><iframe src="https://example.com/" style="width:600px;height:300px"></iframe></body>""", onMain)
            var t = use("read").str("text"); note("browser: boxes " + t.replace('\n', '|').take(700)); if (!p.frames.on) assertTrue(t, "无法读取，可以截图看" in t) else {
            assertTrue(t, t.indexOf("外面") < t.indexOf("账号") && t.indexOf("账号") < t.indexOf("后面"))
            assertEquals("true", use("type", "n" to number(t, "账号"), "text" to "小明 abc").str("typed")); assertTrue("本人填写" in runCatching { use("type", "n" to number(t, "密码"), "text" to "x") }.exceptionOrNull()!!.message!!)
            assertEquals("true", use("type", "n" to number(t, "下拉"), "text" to "乙").str("typed"))
            for ((w, then) in listOf("登录" to "点过", "最下面" to "到底")) { val r = use("click", "n" to number(t, "「$w")); note("browser: $w -> ${r.str("text").take(200)}"); assertEquals("true", r.str("changed_only")); assertTrue(r.str("text"), then in r.str("text")) }
            t = use("read").str("text"); assertTrue(t, "小明 abc" in t && "现在是「乙」" in t && "点过" in t)
            // 用户的手点一下账号框，再从下面的框里打字
            val f = p.frames.byNumber(number(t, "账号"))!!; val at = p.ask(f, "at", JsonPrimitive(1)); val out = p.ask(null, "through", JsonPrimitive(f.id), at["cx"]!!, at["cy"]!!); p.tap(out.str("x").toFloat(), out.str("y").toFloat())
            wait("cursor in the box") { p.deep("active").second.str("label") == "账号" }; assertEquals("true", p.deep("fill", JsonPrimitive("好")).second.str("ok")); assertTrue("好" in p.ask(f, "tell", JsonPrimitive(1)).str("value"))
            // 真的网站
            if (try { java.net.InetAddress.getByName("example.com"); true } catch (_: Exception) { false }) assertTrue(t, "〔嵌着的 example.com〕" in t && "example.com 到这里" in t) else note("browser: offline, real box not checked") }
            // 网页自己拼出来的文件
            note("browser: export -> " + use("click", "n" to number(t, "导出")).str("notice")); try { wait("offers", 15_000) { if (p.file == null) use("read"); p.file != null } } catch (_: AssertionError) { throw AssertionError("no file: ${p.said} ${p.js("JSON.stringify({ev:ev.slice(-30),y:scrollY,at:document.getElementById('e').getBoundingClientRect().top})")}") }; val o = p.file!!; note("browser: made ${o.name} ${o.sized()} ${o.host}"); assertEquals("销量 表.csv", o.name); assertEquals(2_000_000L, o.size); assertTrue(o.made)
            val s = System.nanoTime(); val (name, size) = p.save(o); note("browser: made file saved as $name $size in ${(System.nanoTime() - s) / 1_000_000} ms"); assertEquals(2_000_000L, size)
            val id = c.contentResolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf("_id"), "_display_name=?", arrayOf(name), null)!!.use { assertTrue(it.moveToFirst()); it.getLong(0) }; val u = android.content.ContentUris.withAppendedId(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
            val got = c.contentResolver.openInputStream(u)!!.use { it.readBytes() }; c.contentResolver.delete(u, null, null); assertEquals(2_000_000, got.size); assertTrue("content", got.indices.all { (got[it].toInt() and 255) == it % 251 })
            // 真的 https 网页上，系统自己会不会说有下载：只记下来，两种都行
            if (p.frames.on) { onMain { p.web.loadUrl("https://example.com/") }; p.settle(15_000, 1_500); p.file = null; p.said = ""
                p.js("(function(){const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['你好']));a.download='a.txt';a.click();return '{}'})()"); val told = runCatching { wait("", 4_000) { p.file != null } }.isSuccess; p.made(true); note("browser: ${p.host} told by the system $told, file ${p.file?.name} ${p.file?.size}"); assertEquals(6L, p.file?.size) }
            page(p, "换了", onMain); assertTrue("重新点击" in runCatching { p.save(o) }.exceptionOrNull()!!.message!!)
        } finally { Browser.close(me) }
    }

    /** 滚到位以后网页才变：挪了位置就点新位置，被盖住就不点，更不会点到盖在上面的东西；一直在动的也不点。 */
    fun moves(c: android.content.Context, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        val me = "local:web-test"; val tools = BrowserTool.all(c).associateBy { it.descriptor.id.removePrefix("browser.") }
        fun use(id: String, vararg p: Pair<String, Any>) = CageRuntime.calledBy(me, Any()) { tools.getValue(id).execute(buildJsonObject { p.forEach { (k, v) -> if (v is Int) put(k, v) else put(k, v.toString()) } }) }
        fun number(text: String) = Regex("\\[(\\d+)] [^\\n\\[]*目标").find(text)?.groupValues?.get(1)?.toInt() ?: throw AssertionError("no target in $text")
        try { val p = Browser.open(c, me, "测试")
            fun hits() = p.js("JSON.stringify({hit:String(window.hit||0),wrong:String(window.wrong||0)})").let { it.str("hit") to it.str("wrong") }
            fun show(then: String) = page(p, """<body style="margin:0"><div style="height:3000px">上面</div><button id=b style="position:relative;width:300px;height:80px" onclick="window.hit=(window.hit||0)+1">目标</button><div style="height:3000px"></div><script>let n=0;addEventListener('scroll',()=>{if(n++)return;$then})</script></body>""", onMain)
            show("b.style.top='200px'"); use("click", "n" to number(use("read").str("text"))); note("browser: moved -> ${hits()}"); assertEquals("1" to "0", hits())
            show("const d=document.createElement('div');d.textContent='广告';d.style='position:fixed;inset:0;background:#fff';d.onclick=()=>window.wrong=1;document.body.append(d)")
            val covered = runCatching { use("click", "n" to number(use("read").str("text"))) }.exceptionOrNull()?.message.orEmpty(); note("browser: covered -> $covered ${hits()}"); assertTrue(covered, "遮挡" in covered); assertEquals("0" to "0", hits())
            show("let y=0;setInterval(()=>{y=y?0:200;b.style.top=y+'px'},40)")
            val moving = runCatching { use("click", "n" to number(use("read").str("text"))) }.exceptionOrNull()?.message; note("browser: moving -> $moving ${hits()}"); assertEquals("0", hits().second)
        } finally { Browser.close(me) }
    }

    /** 常驻的页面：FDS 重新启动以后自己回来；有它在时前台服务托着，关掉就都没了。 */
    fun pinned(c: android.content.Context, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        fun served() = c.getSystemService(android.app.NotificationManager::class.java).activeNotifications.firstOrNull { it.id == Browser.NOTE }?.let { it.notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE != 0 }
        try {
            c.startActivity(android.content.Intent(c, app.fds.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); Thread.sleep(3_000)
            val p = Browser.open(c, Browser.USER, "我"); page(p, "<title>一</title>你好", onMain); wait("plain note", 5_000) { served() == false }
            onMain { Browser.keep(p, true) }; wait("kept by a service") { served() == true }
            // 像进程没了一样：页面都丢掉，记录还在
            Browser.lose(); assertNull(Browser.of(Browser.USER)); Browser.restore(c); val q = Browser.of(Browser.USER); note("browser: came back ${q?.place} keep=${q?.keep}"); assertNotNull(q); assertNotSame(p, q); assertTrue(q!!.keep); assertEquals("page.example.com", q.host); wait("kept again") { served() == true }
            onMain { Browser.keep(q, false) }; wait("plain again") { served() == false }; Browser.lose(); Browser.restore(c); assertNull(Browser.of(Browser.USER))
        } finally { Browser.closeAll() }
        wait("nothing left") { served() == null }
    }

    /** 用户的手点网页里的下拉：FDS 给一个能点的清单，选了就写回网页。藏在同一网站的框里也一样，而且不能把 FDS 弄崩。 */
    fun picks(c: android.content.Context, ui: android.app.UiAutomation, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        val p = Browser.open(c, Browser.USER, "我")
        page(p, """<body style="margin:0"><select style="position:absolute;left:0;top:0;width:900px;height:300px" onchange="document.title='选'+this.value"><option value=a>甲</option><option value=b>乙乙乙</option></select>
<iframe style="position:absolute;left:0;top:400px;width:900px;height:300px;border:0" srcdoc="<body style='margin:0'><select style='width:900px;height:300px' onchange='parent.document.title=`框`+this.value'><option>x</option><option>yyy</option></select>"></iframe></body>""", onMain)
        // 不经过 FDS 的清单，直接点一下：系统自己的小窗弹不出来也不能崩
        for (y in listOf(150f, 550f)) { p.tap(450f, y); Thread.sleep(700) }; assertFalse(p.dead)
        c.startActivity(android.content.Intent(c, BrowserActivity::class.java).putExtra("page", Browser.USER).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        fun nodes(): Sequence<android.view.accessibility.AccessibilityNodeInfo> = sequence { val q = ArrayDeque(ui.windows.mapNotNull { it.root }); while (q.isNotEmpty()) { val n = q.removeFirst(); yield(n); for (i in 0 until n.childCount) n.getChild(i)?.let(q::add) } }
        fun find(t: String) = nodes().firstOrNull { it.text?.toString() == t || it.contentDescription?.toString() == t }?.let { android.graphics.Rect().also(it::getBoundsInScreen) }
        fun touch(x: Float, y: Float) { val t = android.os.SystemClock.uptimeMillis(); for ((a, d) in listOf(0 to 0L, 1 to 60L)) { val e = MotionEvent.obtain(t, t + d, a, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }; assertTrue(ui.injectInputEvent(e, true)); e.recycle(); Thread.sleep(60) } }
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS }
        try {
            var box: android.graphics.Rect? = null; wait("browser shown: ${nodes().mapNotNull { it.text }.take(20).toList()}", 25_000) { box = find("网页画面"); (box?.height() ?: 0) > 100 }; Thread.sleep(1_000); val b = box!!; note("browser: screen $b")
            fun title() = p.js("JSON.stringify({t:document.title})").str("t")
            for ((y, name, want) in listOf(Triple(150, "乙乙乙", "选b"), Triple(550, "yyy", "框yyy"))) {
                touch(b.left + b.width() * 450f / Browser.W, b.top + b.height() * y.toFloat() / Browser.H)
                var r: android.graphics.Rect? = null; wait("list with $name", 10_000) { r = find(name); r != null }; Thread.sleep(500); find(name)!!.let { touch(it.exactCenterX(), it.exactCenterY()) }; wait("page got $want, has ${title()}", 10_000) { title() == want } }
            assertFalse(p.dead)
        } finally { Browser.closeAll(); onMain { } }
    }

    /** 用户眼睛看到的：真的在手机屏幕上截一张图，网页的颜色得在上面，换了颜色也跟着换；密码框只显示圆点；这时智能体截不到。 */
    fun eyes(c: android.content.Context, ui: android.app.UiAutomation, onMain: (() -> Unit) -> Unit, note: (String) -> Unit) {
        val p = Browser.open(c, Browser.USER, "我"); page(p, "<body style='margin:0;background:#2040ff'><input id=p type=password style='position:absolute;left:0;top:0;width:900px;height:200px;background:#2040ff;border:0'><input id=t style='position:absolute;left:0;top:1000px;width:900px;height:200px;background:#2040ff;border:0'></body>", onMain)
        c.startActivity(android.content.Intent(c, BrowserActivity::class.java).putExtra("page", Browser.USER).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS }
        fun box(): android.graphics.Rect? { val q = ArrayDeque(ui.windows.mapNotNull { it.root }); while (q.isNotEmpty()) { val n = q.removeFirst(); if (n.contentDescription?.toString() == "网页画面") return android.graphics.Rect().also(n::getBoundsInScreen); for (i in 0 until n.childCount) n.getChild(i)?.let(q::add) }; return null }
        fun near(a: Int, b: Int) = listOf(16, 8, 0).all { kotlin.math.abs((a shr it and 255) - (b shr it and 255)) < 12 }
        fun part(want: Int): Int { val b = box() ?: return 0; val s = ui.takeScreenshot()?.let { it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) } ?: return 0
            return (1..9).sumOf { x -> (4..9).count { y -> near(s.getPixel(b.left + b.width() * x / 10, b.top + b.height() * y / 10), want) } } }
        try {
            wait("browser shown", 25_000) { (box()?.height() ?: 0) > 100 }
            wait("blue on the real screen: ${part(0x2040ff)}/54", 10_000) { part(0x2040ff) > 45 }; note("browser: user sees blue ${part(0x2040ff)}/54")
            onMain { p.web.evaluateJavascript("document.body.style.background='#e08020'") { } }; wait("then orange: ${part(0xe08020)}/54", 10_000) { part(0xe08020) > 35 }; note("browser: then orange ${part(0xe08020)}/54")
            // 从通知、对话里再打开一次：画面不能变黑
            repeat(2) { c.startActivity(android.content.Intent(c, BrowserActivity::class.java).putExtra("page", Browser.USER).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK)); Thread.sleep(2_500) }
            wait("opened again: ${part(0xe08020)}/54", 10_000) { part(0xe08020) > 35 }; assertTrue(p.watched)
            // 停一会儿不动，画面还在
            Thread.sleep(3_000); assertTrue("still there", part(0xe08020) > 35)
            fun hint(t: String): Boolean { val q = ArrayDeque(ui.windows.mapNotNull { it.root }); while (q.isNotEmpty()) { val n = q.removeFirst(); if (n.hintText?.toString()?.contains(t) == true) return true; for (i in 0 until n.childCount) n.getChild(i)?.let(q::add) }; return false }
            onMain { p.web.evaluateJavascript("document.getElementById('p').focus()") { } }; wait("dots for a password", 8_000) { hint("输入密码") }
            onMain { p.web.evaluateJavascript("document.getElementById('t').focus()") { } }; wait("plain again", 8_000) { hint("点击网页输入框") }
            // 键盘出来：打字的框整个在键盘上面，网页还看得见
            fun all() = sequence { val q = ArrayDeque(ui.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root }); while (q.isNotEmpty()) { val n = q.removeFirst(); yield(n); for (i in 0 until n.childCount) n.getChild(i)?.let(q::add) } }
            fun typed() = all().firstOrNull { it.hintText?.toString()?.contains("点击网页输入框") == true }?.let { android.graphics.Rect().also(it::getBoundsInScreen) }
            val low = typed()!!; val t0 = android.os.SystemClock.uptimeMillis(); for ((a, d) in listOf(0 to 0L, 1 to 60L)) { val e = MotionEvent.obtain(t0, t0 + d, a, low.exactCenterX(), low.exactCenterY(), 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }; assertTrue(ui.injectInputEvent(e, true)); e.recycle(); Thread.sleep(60) }
            wait("the buttons make room for the keyboard", 15_000) { all().none { it.text?.toString() == "前往" } }; Thread.sleep(800)
            val keys = ui.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { android.graphics.Rect().also(it::getBoundsInScreen) }; val up = typed()!!; note("browser: field $low -> $up, keyboard $keys, page ${box()}")
            assertTrue("moved up", up.bottom < low.bottom - 50); assertTrue("above the keyboard", keys == null || up.bottom <= keys.top + 2 || keys.top == 0); assertTrue("page still there", box()!!.height() > 60)
            // 网页框里原有的字拿到下面来，能删能改；删光了也算；密码不拿下来，按删除键删
            fun edit() = all().firstOrNull { it.hintText?.toString()?.let { h -> "点击网页输入框" in h || "输入密码" in h } == true }
            fun shown() = edit()?.let { if (it.isShowingHintText) "" else it.text?.toString().orEmpty() }
            fun inPage(id: String) = p.js("JSON.stringify({v:document.getElementById('$id').value})").str("v")
            fun write(t: String) { assertTrue(edit()!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply { putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t) })); Thread.sleep(300); assertTrue(all().first { it.text?.toString() == "填写" }.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) }
            fun press(k: Int) { val t = android.os.SystemClock.uptimeMillis(); for (a in 0..1) assertTrue(ui.injectInputEvent(android.view.KeyEvent(t, t, a, k, 0, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD), true)) }
            onMain { p.web.evaluateJavascript("document.getElementById('t').value='1112'") { } }; wait("brought down: ${shown()}", 8_000) { shown() == "1112" }
            press(android.view.KeyEvent.KEYCODE_DEL); wait("one less: ${shown()}", 5_000) { shown() == "111" }; assertEquals("1112", inPage("t")); assertTrue(all().first { it.text?.toString() == "填写" }.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)); wait("changed: ${inPage("t")}", 5_000) { inPage("t") == "111" }
            write("改了"); wait("replaced: ${inPage("t")}", 5_000) { inPage("t") == "改了" }; write(""); wait("emptied: ${inPage("t")}", 5_000) { inPage("t") == "" }
            onMain { p.web.evaluateJavascript("document.getElementById('p').value='abc';document.getElementById('p').focus()") { } }; wait("password again", 8_000) { hint("输入密码") }; assertEquals("", shown())
            press(android.view.KeyEvent.KEYCODE_DEL); wait("password shorter: ${inPage("p").length}", 5_000) { inPage("p") == "ab" }; write("xyz"); wait("password replaced", 5_000) { inPage("p") == "xyz" }; wait("not kept", 5_000) { shown() == "" }; note("browser: editing ok")
            assertTrue(Browser.looking); c.startActivity(android.content.Intent(c, app.fds.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); wait("not looking", 10_000) { !Browser.looking }
        } finally { Browser.closeAll(); onMain { } }
    }
}
