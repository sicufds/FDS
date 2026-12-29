package app.fds.net

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fds.browse.CageHost
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import app.fds.tools.device.WebHop
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 后台下载。和页面无关：切页面、退出 FDS 都照样下。进度存在手机里，FDS 被系统关掉后再打开会从断的地方接着下。
 * 暂停和出错都留着已经下好的部分；只有用户自己确认删除（[delete]）才会删。
 */
object Downloads {
    enum class Phase { RUN, PAUSED, FAILED, DONE }
    /** 下完以后放哪：MODEL = 本地模型，KEEP = 留在 FDS 里等下一步（安装包），PHONE = 手机「下载/FDS」。 */
    enum class Kind { MODEL, KEEP, PHONE }
    data class Item(
        val id: String, val title: String, val urls: List<String>, val kind: Kind, val name: String, val sha: String = "", val cap: Long = Long.MAX_VALUE,
        /** 内置浏览器里的下载要带的：浏览器标识、哪个网页给的。登录状态每次现取，不存。 */
        val agent: String = "", val from: String = "", /** 这几个网站不能去（派下载的智能体的禁令）。 */ val banned: Set<String> = emptySet(), /** 智能体在用户的浏览器里要下的：付款、登录、网页 AI 的网站不去。 */ val strict: Boolean = false,
        val phase: Phase = Phase.RUN, val done: Long = 0, val total: Long = 0, val tag: String = "", val note: String = "", /** 存好以后真正的名字。 */ val saved: String = "", val at: Long = 0) {
        val percent: Int get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        val sized: String get() = Transfer.human(done) + if (total > 0) " / " + Transfer.human(total) else ""
    }

    private const val KEY = "downloads_v1"; private const val SPARE = 100L shl 20; private const val AT_ONCE = 2
    /** 页面直接读这个，变了会自己刷新。 */
    var items by mutableStateOf<List<Item>>(emptyList()); private set
    private lateinit var own: Context
    private val lock = Any()
    private val working = HashSet<String>()
    /** 系统说后台下载的时间用完了：先停下，状态不变，下次打开 FDS 再接着下。 */
    @Volatile private var held = false

    private fun prefs() = own.getSharedPreferences("fds_downloads", Context.MODE_PRIVATE)
    private fun dir() = File(own.filesDir, "downloads").apply { mkdirs() }
    fun part(i: Item) = File(dir(), safe(i.id) + ".part")
    /** 下好、等下一步的文件（KEEP）。 */
    fun file(i: Item) = File(dir(), safe(i.id) + "-" + i.name)
    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').take(80)

    /** FDS 每次起来都调用：把记录读回来。中断过的由 [resume] 接上。 */
    fun init(c: Context) { synchronized(lock) { if (::own.isInitialized) return; own = c.applicationContext
        items = decode(prefs().getString(KEY, null)).map { i -> val p = part(i); if (i.phase == Phase.DONE) i else i.copy(done = if (p.isFile) p.length() else 0) }.filter { it.phase != Phase.DONE || it.kind != Kind.KEEP || file(it).isFile } } }
    fun find(id: String) = items.firstOrNull { it.id == id }
    val active get() = items.filter { it.phase == Phase.RUN }

    /** 打开 FDS、恢复联网时调用：该下而没在下的，从断的地方接着下。 */
    fun resume(c: Context) { init(c); held = false; pump() }

    /** 开始或接着下。同一件已经在下就不重复。 */
    fun start(c: Context, i: Item): Item { init(c); held = false
        val now = synchronized(lock) { val old = find(i.id)
            val n = if (old == null || old.phase == Phase.DONE) i.copy(phase = Phase.RUN, at = System.currentTimeMillis()) else i.copy(phase = Phase.RUN, done = old.done, total = old.total, tag = old.tag, at = old.at)
            put(n); n }
        pump(); return now }
    fun go(id: String) { find(id)?.let { if (it.phase != Phase.DONE) { held = false; change(id) { i -> i.copy(phase = Phase.RUN, note = "") }; pump() } } }
    /** 停下，已经下好的留着。 */
    fun pause(id: String) { change(id) { if (it.phase == Phase.RUN) it.copy(phase = Phase.PAUSED, note = "") else it } }
    /** 用户确认后才调用：连同已经下好的部分一起删掉。 */
    fun delete(id: String) { val i = synchronized(lock) { val i = find(id) ?: return; items = items - i; store(); i }
        // 还在写的那条线程发现记录没了会自己停，停下时再删一次
        if (synchronized(lock) { id !in working }) wipe(i) }
    /** 用完了、或已经放到该放的地方：从清单里去掉。 */
    fun clear(id: String) { val i = find(id) ?: return; if (i.phase == Phase.DONE) delete(id) }
    private fun wipe(i: Item) { part(i).delete(); if (i.kind == Kind.KEEP) file(i).delete() }

    private fun change(id: String, f: (Item) -> Item) { synchronized(lock) { val i = find(id) ?: return; val n = f(i); if (n != i) put(n) } }
    private fun put(n: Item) { items = if (items.any { it.id == n.id }) items.map { if (it.id == n.id) n else it } else items + n; store() }
    private fun store() { prefs().edit().putString(KEY, encode(items)).apply() }

    private fun pump() { val next = synchronized(lock) { if (held) return; active.filter { it.id !in working }.take((AT_ONCE - working.size).coerceAtLeast(0)).onEach { working.add(it.id) } }
        if (active.isNotEmpty()) DownloadService.show(own)
        for (i in next) Thread({ try { work(i.id) } catch (e: Throwable) { change(i.id) { it.copy(phase = Phase.FAILED, note = e.message ?: e.javaClass.simpleName) } }
            finally { synchronized(lock) { working.remove(i.id) }; if (find(i.id) == null) wipe(i); pump(); DownloadService.refresh(own) } }, "fds-download").start() }

    private fun stopped(id: String) = held || find(id)?.phase != Phase.RUN
    private fun online(): Boolean = try { own.getSystemService(ConnectivityManager::class.java).activeNetwork != null } catch (_: Exception) { true }
    private fun nap(id: String, ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { if (stopped(id)) return; Thread.sleep(300) } }

    private fun work(id: String) {
        val i = find(id) ?: return; val p = part(i); val s = Transfer.State(i.tag, i.total); var bad = 0; var no = 0; var last = 0L; var turn = 0
        while (true) {
            if (stopped(id)) return
            if (!online()) { change(id) { it.copy(note = "没有网络，联网后接着下") }; nap(id, 3_000); continue }
            val before = if (p.isFile) p.length() else 0L
            try {
                val url = i.urls[turn % i.urls.size]; if (i.sha.isNotEmpty()) s.tag = ""   // 下完会核对内容，换到镜像也能接着下
                Transfer.once(p, s, i.cap, { h -> connect(i, url, h) }, { dir().usableSpace - SPARE }, { stopped(id) }) { n -> val t = System.currentTimeMillis()
                    if (t - last > 700) { last = t; change(id) { it.copy(done = n, total = s.total, tag = s.tag, note = "") }; DownloadService.refresh(own) } }
                break
            } catch (e: Transfer.Stopped) { note(id, p, s); return }
            catch (e: Exception) {
                note(id, p, s)
                val fatal = e is Transfer.Fatal || e is ToolException && e.code != ErrorCodes.EXECUTION_FAILED
                // 几个地址轮着来：这一个不行，也许别的行
                turn++; if (p.isFile && p.length() > before) bad = 0 else bad++; if (fatal) no++ else no = 0
                if (no >= i.urls.size || bad >= 60) { change(id) { it.copy(phase = Phase.FAILED, note = (e.message ?: "下载失败").take(200)) }; return }
                change(id) { it.copy(note = "连接断了，正在自动重试") }; nap(id, if (fatal) 0 else minOf(30_000L, 2_000L * bad.coerceAtLeast(1)))
            }
        }
        finish(i, p, s)
    }
    private fun note(id: String, p: File, s: Transfer.State) = change(id) { it.copy(done = if (p.isFile) p.length() else 0, total = s.total, tag = s.tag) }

    private fun connect(i: Item, url: String, head: Map<String, String>): HttpURLConnection {
        val u = URL(url); if (u.protocol != "https" && i.agent.isEmpty()) throw Transfer.Fatal("只支持 https 链接")
        return WebHop.open(u, 8) { h -> val host = CageHost.normal(h.url.host)
            if (i.banned.any { app.fds.core.cage.CageTarget.within(app.fds.core.cage.Kind.SITE, host, it) }) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "用户禁止该智能体访问 $host，没有继续")
            if (i.strict) app.fds.browse.PageRules.site(host)?.let { throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, it) }
            h.connectTimeout = 15_000; h.readTimeout = 30_000; h.setRequestProperty("User-Agent", i.agent.ifEmpty { "FDS-Android" }); head.forEach(h::setRequestProperty)
            if (i.from.isNotEmpty()) { if (CageHost.of(i.from) == host) h.setRequestProperty("Referer", i.from); android.webkit.CookieManager.getInstance().getCookie(h.url.toString())?.let { h.setRequestProperty("Cookie", it) } } }.also { h ->
            if (i.from.isNotEmpty() && h.responseCode < 300 && h.contentType.orEmpty().startsWith("text/html", true) && !i.name.contains(".htm", true)) { h.disconnect(); throw Transfer.Fatal("网站给的是网页，不是文件。多半要先登录，或者链接过期了") } }
    }

    private fun finish(i: Item, p: File, s: Transfer.State) {
        if (i.sha.isNotEmpty()) { change(i.id) { it.copy(done = s.total, total = s.total, note = "正在校验") }
            if (sha(p) { stopped(i.id) } != i.sha) { if (stopped(i.id)) return
                // 整个下完了却不对：这份接不上也用不了，下次从头来
                p.delete(); change(i.id) { it.copy(phase = Phase.FAILED, done = 0, tag = "", note = "文件校验没通过，内容不对。点继续会重新下载") }; return } }
        if (stopped(i.id)) return
        val saved = when (i.kind) {
            Kind.MODEL -> { val to = File(File(own.filesDir, "models").apply { mkdirs() }, i.name); synchronized(app.fds.local.LocalModels) { if (to.exists()) throw Transfer.Fatal("已有同名模型"); if (!p.renameTo(to)) throw Transfer.Fatal("保存失败") }; i.name }
            Kind.KEEP -> { val to = file(i); to.delete(); if (!p.renameTo(to)) throw Transfer.Fatal("保存失败"); i.name }
            Kind.PHONE -> { change(i.id) { it.copy(note = "正在存进「下载/FDS」") }; publish(i, p).also { p.delete() } }
        }
        change(i.id) { it.copy(phase = Phase.DONE, done = s.total, total = s.total, note = "", saved = saved) }; DownloadService.finished(own, i.copy(saved = saved))
        // 放进手机里的留着最近几条，别的地方查得到；太旧的去掉（只是记录）
        synchronized(lock) { items.filter { it.phase == Phase.DONE && it.kind != Kind.KEEP }.dropLast(20).forEach { items = items - it }; store() }
    }

    /** 写完整了才让别的应用看见。返回真正的名字（重名时系统会加编号）。 */
    private fun publish(i: Item, p: File): String { val r = own.contentResolver
        val at = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, i.name); put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FDS"); put(MediaStore.Downloads.IS_PENDING, 1) }) ?: throw Transfer.Fatal("手机不让存进「下载/FDS」")
        var ok = false
        try { r.openOutputStream(at)!!.use { o -> p.inputStream().use { it.copyTo(o, 1 shl 17) } }; r.update(at, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null); ok = true
            return r.query(at, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: i.name
        } catch (e: java.io.IOException) { throw Transfer.Fatal("存进「下载/FDS」时出错，可能空间不够：" + e.message.orEmpty().take(80)) } finally { if (!ok) try { r.delete(at, null, null) } catch (_: Exception) { } } }

    internal fun sha(f: File, stop: () -> Boolean = { false }): String { val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 17)
        f.inputStream().use { i -> while (!stop()) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }; return md.digest().joinToString("") { "%02x".format(it) } }

    fun key(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    /** 给工具用：开始（或接着）下，最多等 40 秒。没下完也不算失败，下载在后台继续。 */
    fun fetch(c: Context, i: Item): JsonObject { start(c, i); val end = System.currentTimeMillis() + 40_000
        while (find(i.id)?.phase == Phase.RUN && System.currentTimeMillis() < end) try { Thread.sleep(250) } catch (e: InterruptedException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止等待。下载还在后台继续，用户可以在「存储与数据」页暂停或删除") }
        val n = find(i.id) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "用户删除了这个下载")
        if (n.phase == Phase.FAILED) throw ToolException(ErrorCodes.EXECUTION_FAILED, "没有下完：" + n.note + if (n.done > 0) "。已经下好的 ${Transfer.human(n.done)} 留着，再下一次会接着下" else "")
        return buildJsonObject { put("saved", n.phase == Phase.DONE); put("filename", n.saved.ifEmpty { n.name })
            if (n.phase == Phase.DONE) { put("size", Transfer.human(n.done)); put("folder", "下载/FDS") } else { put("progress", n.sized); put("percent", n.percent); put("note", if (n.phase == Phase.PAUSED) "用户暂停了下载，不要替他继续" else "还在后台下载，中断了会自己接着下。过一会儿用 fds.status 看进度，不要重复下载") }
            if (n.phase == Phase.DONE && n.name.endsWith(".apk", true)) put("note", "这是安装包，请让用户自己打开并点「安装」，你不要替他点。") } }

    /** 系统收回了后台下载的时间。 */
    internal fun hold() { held = true; for (i in active) change(i.id) { it.copy(note = "系统今天不让再在后台下了，打开 FDS 会接着下") } }

    internal fun encode(l: List<Item>): String = JsonArray(l.map { i -> buildJsonObject { put("id", i.id); put("title", i.title); put("urls", JsonArray(i.urls.map(::JsonPrimitive))); put("kind", i.kind.name); put("name", i.name); put("sha", i.sha); put("cap", i.cap)
        put("strict", i.strict); put("agent", i.agent); put("from", i.from); put("banned", JsonArray(i.banned.map(::JsonPrimitive))); put("phase", i.phase.name); put("done", i.done); put("total", i.total); put("tag", i.tag); put("note", i.note); put("saved", i.saved); put("at", i.at) } }).toString()
    internal fun decode(s: String?): List<Item> = try { if (s == null) emptyList() else Json.parseToJsonElement(s).jsonArray.mapNotNull { e -> try { val o = e as JsonObject
        fun t(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun n(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: 0L
        fun l(k: String) = (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        Item(t("id"), t("title"), l("urls").ifEmpty { return@mapNotNull null }, Kind.valueOf(t("kind")), t("name"), t("sha"), n("cap"), t("agent"), t("from"), l("banned").toSet(), t("strict") == "true", Phase.valueOf(t("phase")), n("done"), n("total"), t("tag"), t("note"), t("saved"), n("at")) } catch (_: Exception) { null } } } catch (_: Exception) { emptyList() }
}
