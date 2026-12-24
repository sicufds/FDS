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
        fun number(text: String, word: String) = Regex("\\[(\\d+)] [^\\n]*$word").find(text)?.groupValues?.get(1)?.toInt() ?: throw AssertionError("no $word in $text")
        try {
            assertTrue("还没有打开" in why("read"))
            val t = System.nanoTime(); val p = Browser.open(c, me, "测试"); note("browser: page in ${(System.nanoTime() - t) / 1_000_000} ms")
            fun put(base: String) { onMain { p.web.loadDataWithBaseURL(base, HTML, "text/html", "utf-8", base) }; p.settle(15_000, 800); assertEquals(CageHost.of(base), p.host) }
            put("https://page.example.com/a")
            note("browser: " + p.js("JSON.stringify({w:innerWidth,h:innerHeight,r:devicePixelRatio,v:document.visibilityState,ua:navigator.userAgent})")); assertEquals("visible", p.js("JSON.stringify({v:document.visibilityState})").str("v"))
            val text = use("read").str("text"); note("browser: read " + text.replace('\n', '|').take(500)); assertTrue(text, "你好" in text)
            val hit = use("click", "n" to number(text, "按我")); assertEquals("点到了", hit.str("title")); assertTrue(hit.str("text"), "点过" in hit.str("text"))
            var now = hit.str("text"); val typed = use("type", "n" to number(now, "名字"), "text" to "小明 abc"); note("browser: typed $typed"); assertEquals("true", typed.str("typed")); assertEquals("填了小明 abc", p.js("JSON.stringify({t:document.title})").str("t"))
            assertTrue("自己填" in why("type", "n" to number(now, "密码"), "text" to "x"))
            use("type", "n" to number(now, "搜索"), "text" to "词"); assertEquals("提交了", use("go", "action" to "enter").str("title"))
            now = use("read").str("text"); val asked = use("click", "n" to number(now, "」$|「删")); assertEquals("没删", asked.str("title")); assertTrue(asked.toString(), "取消" in asked.str("notice"))
            // 点不过去的地方：付款网站、局域网
            now = asked.str("text"); for (w in listOf("付款去", "路由器")) { val r = runCatching { use("click", "n" to number(now, w)) }; note("browser: $w -> ${r.getOrNull()?.str("notice") ?: r.exceptionOrNull()?.message}"); assertEquals("page.example.com", p.host); now = use("read").str("text") }
            // 画面
            val far = use("click", "n" to number(now, "底下")); assertEquals("底下", far.str("title")); val shot = p.shot()!!; val blue = (0 until 100).count { shot.getPixel(700 + it, 400) and 0xffffff == 0x2040ff }; note("browser: shot ${shot.width}x${shot.height}, blue $blue"); assertTrue(blue > 80)
            assertEquals("true", use("go", "action" to "up").str("moved"))
            // 画面接到用户看的地方，再收回来
            val seen = java.util.concurrent.CountDownLatch(1); val r = android.media.ImageReader.newInstance(Browser.W, Browser.H, android.graphics.PixelFormat.RGBA_8888, 2).apply { setOnImageAvailableListener({ it.acquireLatestImage()?.close(); seen.countDown() }, Browser.main) }
            onMain { p.showOn(r.surface) }; assertTrue("user sees it", seen.await(5, java.util.concurrent.TimeUnit.SECONDS)); assertNotNull(p.shot()); onMain { p.showOn(null) }; r.close(); assertNotNull(p.shot())
            // 用户伸手：智能体停下；他走了再继续
            p.yours = true; assertTrue("自己用" in why("read")); p.yours = false
            // 社交网站只看不发，同一个页面换个地址
            put("https://x.com/home"); now = use("read").str("text"); assertTrue("只看不发" in why("click", "n" to number(now, "点赞"))); assertEquals("一", p.js("JSON.stringify({t:document.title})").str("t"))
            put("https://www.alipay.com/"); assertTrue(why("read"), "付款或银行" in why("read"))
            assertEquals("true", use("close").str("closed")); assertTrue(Browser.of(me) == null); assertTrue("还没有打开" in why("read"))
        } finally { Browser.close(me) }
    }
}
