package app.fds.browse

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.fds.browse.Browser.num
import app.fds.browse.Browser.str
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 网页里嵌着的、属于别的网站的框（登录框、评论区、地图、文档都常这样做）。外面那一页读不进去，所以直接问框里的那一份 page-frame.js。
 * 框属于哪个网站由系统说，不听网页自己的；能不能看、能不能点，按那个网站的规矩再判断一次。
 */
internal class Frames(private val web: WebView) {
    /** parent = 外面那一层的框，空 = 直接嵌在网页里。hosts = 系统说的来源和它自己的网址，两个都要过规矩。 */
    class Frame(val id: String, val hosts: Set<String>, val url: String, val round: Int, val reply: JavaScriptReplyProxy) { @Volatile var parent: Frame? = null; val host get() = hosts.firstOrNull() ?: "没有写网址的一块" }

    private val known = ConcurrentHashMap<String, Frame>(); private val bases = ConcurrentHashMap<String, Int>(); private val mute = ConcurrentHashMap.newKeySet<String>()
    private val asks = ConcurrentHashMap<Int, (String?) -> Unit>(); private val count = java.util.concurrent.atomic.AtomicInteger(); private val lock = Object()
    /** 系统浏览器组件太旧就没有这个能力，那时和以前一样只能截图看。 */
    var on = false; private set

    /** 主线程调用，在打开第一个网页之前。 */
    fun start(script: String) { if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        try { WebViewCompat.addWebMessageListener(web, "__fdsq", setOf("*")) { _, m, from, isMain, reply -> if (!isMain) try { heard(Json.parseToJsonElement(m.data ?: return@addWebMessageListener) as JsonObject, from.toString(), reply) } catch (_: Exception) { } }
            WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*")); on = true } catch (_: Exception) { } }

    private fun heard(o: JsonObject, from: String, reply: JavaScriptReplyProxy) {
        o.num("q")?.let { asks.remove(it.toInt())?.invoke(o.str("v")); return }
        val id = o.str("id").take(20); if (id.isEmpty()) return; val hosts = listOf(CageHost.of(from), CageHost.of(o.str("url"))).filterTo(LinkedHashSet()) { it.isNotEmpty() }
        synchronized(lock) { if (known.size > 100) known.clear(); val old = known[id]; known[id] = Frame(id, hosts, o.str("url"), o.num("r")?.toInt() ?: 0, reply).also { it.parent = old?.parent }; mute.remove(id); lock.notifyAll() } }

    fun clear() { known.clear(); bases.clear(); mute.clear() }
    /** 框里的编号从这里往后数，和外面的不重。 */
    fun base(id: String) = synchronized(bases) { bases.getOrPut(id) { (bases.size + 1) * STEP } }
    fun byNumber(n: Int): Frame? = bases.entries.firstOrNull { it.value == n / STEP * STEP }?.let { known[it.key] }

    // ---- 下面这些在后台线程调用 ----

    /** 外面那一层刚给它报过名：等它答应。没答应过的下次不多等。 */
    fun wait(f: JsonObject, parent: Frame?, end: Long): Frame? { if (!on) return null; val id = f.str("id"); val r = f.num("r")?.toInt() ?: 0; val stop = if (id in mute) minOf(end, System.currentTimeMillis() + 60) else end
        synchronized(lock) { while (true) { known[id]?.takeIf { it.round >= r }?.let { it.parent = parent; return it }; val left = stop - System.currentTimeMillis(); if (left <= 0) { mute.add(id); return null }; lock.wait(left) } } }
    fun call(f: Frame, what: String, vararg args: JsonElement): JsonObject { val q = count.incrementAndGet(); val l = CountDownLatch(1); var out: String? = null; asks[q] = { out = it; l.countDown() }
        val m = buildJsonObject { put("q", q); put("f", what); put("a", JsonArray(args.toList())) }.toString()
        Browser.main.post { try { f.reply.postMessage(m) } catch (_: Exception) { l.countDown() } }
        val ok = l.await(5, TimeUnit.SECONDS); asks.remove(q); return try { Json.parseToJsonElement(if (ok) out!! else "") as JsonObject } catch (_: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "嵌在网页里的那一块（${f.host}）刚刚换了，用 browser.read 重新读一次") } }

    companion object { const val STEP = 10_000 }
}

/** 一页读到的东西：文字、编号各是什么、和上次比变了什么（空 = 换得太多，要整页看）。 */
internal class Seen(val lines: List<String>, val names: Map<Int, String>, val added: List<String>?, val gone: List<String>?) {
    /** 把框里的内容放回它在网页里的位置。inside 里没有的框（广告、空的）就去掉。 */
    fun with(inside: Map<String, Seen>): Seen {
        fun open(l: String): List<String> = if (l.startsWith(MARK)) inside[l.substring(1)]?.lines.orEmpty() else listOf(l)
        val fresh = added?.filter { it.startsWith(MARK) }?.map { it.substring(1) }.orEmpty().toSet(); val stay = inside.filterKeys { it !in fresh }.values
        return Seen(lines.flatMap(::open), names + inside.values.flatMap { it.names.entries }.associate { it.key to it.value },
            added?.let { a -> a.flatMap(::open) + stay.flatMap { it.added ?: it.lines } }, gone?.let { g -> g.map { if (it.startsWith(MARK)) "嵌在网页里的一块" else it } + stay.flatMap { it.gone.orEmpty() } })
    }
    companion object { const val MARK = "\u0001"
        fun of(o: JsonObject): Seen { fun l(d: JsonObject?, k: String) = (d?.get(k) as? JsonArray)?.map { (it as JsonPrimitive).content }
            val d = o["diff"] as? JsonObject
            return Seen(o.str("text").let { if (it.isEmpty()) emptyList() else it.split("\n") }, (o["names"] as? JsonObject).orEmpty().entries.associate { (k, v) -> k.toInt() to (v as JsonPrimitive).content }, l(d, "added"), l(d, "gone")) } }
}
