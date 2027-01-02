package app.fds.core.isolation

import android.content.Context
import android.util.Log
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateTerminatedException
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxDeadException
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Python 在系统的隔离进程里跑（CPython 的 WebAssembly 版，和 JavaScript 用同一个隔离环境，见 JsBox）。
 * 那里没有 FDS 的文件和权限，也不能联网。工作区的文件拷贝进去，跑完把改动收回来，由 PyTree 检查、备份、写入。
 * 需要的文件由 tools/pywasm/prepare.py 在打包时放进 assets/py。
 */
internal object PyBox {
    /** 这台手机的系统组件太旧，跑不了。 */
    class Unsupported : Exception()

    /** 一次运行最多用多少内存（MB）。用户在 Python 工作台里选，智能体只能看到，改不了。运行环境是 32 位的，最多 4 GB。 */
    val MEMORY = listOf(512, 1024, 2048, 4096)
    private const val MEMORY_KEY = "python_memory_mb"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    fun memory(c: Context): Int = try { prefs(c).getInt(MEMORY_KEY, MEMORY[0]).takeIf { it in MEMORY } ?: MEMORY[0] } catch (_: ClassCastException) { MEMORY[0] }
    fun setMemory(c: Context, mb: Int) { if (mb in MEMORY) prefs(c).edit().putInt(MEMORY_KEY, mb).apply() }
    fun memoryText(mb: Int) = if (mb < 1024) "$mb MB" else "${mb / 1024} GB"
    private const val START_MS = 25_000L
    /** 还没有存下启动好的内存时，第一次要从头编译，慢的手机上超过 25 秒。 */
    private const val COLD_MS = 45_000L
    /** 启动和收发文件另外给的时间。 */
    private const val GRACE_MS = 8_000L
    private const val PIECE = 3 * 1024 * 1024
    private const val TRIES = 8
    private const val AGAIN_MS = 10_000L
    private val NEEDED = listOf(JavaScriptSandbox.JS_FEATURE_WASM_COMPILATION, JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN,
        JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER, JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)

    /** null：还没连过，不知道。 */
    @Volatile private var able: Boolean? = null
    val maybe: Boolean get() = JsBox.supported && able != false

    /** demand：代码用到才带的库，import 的名字 → 文件。 */
    private class Kit(val id: String, val libs: List<String>, val demand: Map<String, String>, val info: JSONObject)
    @Volatile private var kit: Kit? = null
    private fun asset(c: Context, name: String) = c.assets.open("py/$name").use { it.readBytes() }
    private fun kit(c: Context): Kit = kit ?: JSONObject(String(asset(c, "box.json"))).let { o -> Kit(o.getString("id"), o.getJSONArray("libs").let { a -> (0 until a.length()).map(a::getString) }, o.getJSONObject("demand").let { d -> d.keys().asSequence().associateWith { d.getString(it) } }, o.getJSONObject("info")) }.also { kit = it }

    private fun store(c: Context) = File(c.filesDir, "pybox")
    private fun saved(c: Context, k: Kit, name: String) = File(store(c), "$name-${k.id}")

    private class Cancelled : Exception()

    /** 一个启动好的 Python，只用一次。 */
    private class Session(private val lease: JsBox.Lease, private val end: Long, private val cancelled: () -> Boolean) : AutoCloseable {
        fun give(name: String, data: ByteArray) = lease.isolate.provideNamedData(name, data)
        fun eval(js: String, limitMs: Long = Long.MAX_VALUE): String {
            val stop = minOf(end, if (limitMs == Long.MAX_VALUE) Long.MAX_VALUE else now() + limitMs)
            val f = lease.isolate.evaluateJavaScriptAsync(js)
            while (true) {
                if (cancelled()) throw Cancelled()
                val left = stop - now(); if (left <= 0) throw TimeoutException()
                try { return f.get(minOf(left, 200), TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { } catch (e: ExecutionException) {
                    when (val why = e.cause) {
                        is MemoryLimitExceededException -> { lease.dead(); throw JsBox.Trouble("代码用的内存过多，已中止") }
                        is SandboxDeadException -> { lease.dead(); throw JsBox.Trouble("隔离环境意外结束，可能是内存不足") }
                        is IsolateTerminatedException -> throw JsBox.Trouble("隔离环境意外结束，可能是内存不足")
                        is EvaluationResultSizeLimitExceededException -> throw JsBox.TooBig()
                        else -> throw JsBox.Trouble((why?.message ?: "Python 未能启动").take(500))
                    }
                }
            }
        }
        /** 取回脚本那边准备好的一长串内容。 */
        fun pull(total: Int): ByteArray {
            val out = ByteArray(total); var at = 0
            while (at < total) { val n = minOf(PIECE, total - at); val b = java.util.Base64.getDecoder().decode(eval("__box.pull($at,$n)")); if (b.size != n) throw JsBox.Trouble("返回结果不一致"); b.copyInto(out, at); at += n }
            return out
        }
        override fun close() = lease.close()
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun start(c: Context, k: Kit, end: Long, cancelled: () -> Boolean, make: Boolean = false, extra: ByteArray? = null, demand: Set<String> = emptySet()): Session {
        val memory = if (make) MEMORY[0] else memory(c); val lease = JsBox.open(c, memory * 1048576L)
        if (NEEDED.any { !lease.box.isFeatureSupported(it) }) { able = false; lease.close(); throw Unsupported() }
        able = true
        val s = Session(lease, end, cancelled)
        try {
            for (n in listOf("asm.js", "api.js", "python.wasm", "stdlib.zip")) s.give(n, asset(c, n))
            s.give("seed", ByteArray(65536).also { java.security.SecureRandom().nextBytes(it) })
            val libs = ArrayList(k.libs); for (n in k.libs) s.give(n, asset(c, n))
            var snapshot = false
            if (!make) {
                try { saved(c, k, "memory").takeIf { it.isFile }?.let { f -> s.give("snapshot", InflaterInputStream(f.inputStream().buffered(1 shl 16)).use { it.readBytes() }); snapshot = true } } catch (e: java.io.IOException) { saved(c, k, "memory").delete() }
                saved(c, k, "compiled").takeIf { it.isFile }?.let { s.give("compiled.zip", it.readBytes()); libs.add("compiled.zip") }
                for (n in demand) { s.give(n, asset(c, n)); libs.add(n) }
                if (extra != null) { s.give("extra.zip", extra); libs.add("extra.zip") }
            }
            if (!snapshot) s.give("quick.py", asset(c, "quick.py")); if (make) s.give("warm.py", asset(c, "warm.py"))
            val limit = if (snapshot) START_MS else COLD_MS
            s.eval(String(asset(c, "box.js")) + "\n;0", limit)
            val t = s.eval("__box.start(${JSONObject().put("libs", JSONArray(libs)).put("info", k.info).put("memory", memory).put("make", make).put("snapshot", snapshot)}).then(JSON.stringify)", limit)
            Log.i("FdsPython", "started $t snapshot=$snapshot")
            return s
        } catch (_: TimeoutException) { s.close(); if (!make) ready(c, k); throw JsBox.Trouble("Python 没有按时启动。FDS 正在后台准备，过一分钟再试会快很多") }
        catch (e: Throwable) {
            s.close(); if (e !is JsBox.Trouble || !saved(c, k, "memory").isFile || make) throw e
            // 存的内存用不了：删掉重做，这次从头启动
            Log.w("FdsPython", "snapshot dropped: " + e.message); saved(c, k, "memory").delete(); saved(c, k, "compiled").delete()
            return start(c, k, end, cancelled, false, extra, demand)
        }
    }

    /**
     * 运行工作区里的一个 .py。返回格式：{ok, output, error, where, source_line}。
     * before：写工作区之前备份这个文件，不能备份就返回原因。
     */
    fun run(c: Context, root: File, main: String, timeoutMs: Long, cancelled: () -> Boolean, before: (String) -> String?): JSONObject {
        if (!maybe) throw Unsupported()
        val app = c.applicationContext; val k = kit(app); val end = now() + timeoutMs + GRACE_MS + if (saved(app, k, "memory").isFile) 0 else COLD_MS - START_MS
        val asked = linkedSetOf(main)   // 代码真的要用的，每次重跑都带着
        val tree = PyTree.scan(root); val source = File(tree.root, main).takeIf { it.length() < 2_000_000 }?.readText().orEmpty()
        val fonts = if ("font" in source.lowercase()) File("/system/fonts").listFiles().orEmpty().filter { it.isFile && it.canRead() }.associateBy { it.path } else emptyMap()
        var give = PyTree.choose(tree, main, source); val giveFonts = LinkedHashSet<String>(fonts.keys.filter { it in source }); var extra = extras(app, source); val demand = wanted(k, source)
        fun bad(why: String) = JSONObject().put("ok", false).put("output", "").put("error", why).put("where", "").put("source_line", "")
        var began = 0L   // 代码真正开始跑的时刻：准备阶段超时不能怪代码
        try {
            // 补文件重跑是 FDS 的事，花的时间不算在代码头上，否则小程序也会被说成死循环
            for (n in 1..TRIES) start(app, k, end + minOf(n - 1, 3) * AGAIN_MS, cancelled, extra = extra, demand = demand).use { s ->
                val blob = ByteArray((give.sumOf { tree.files.getValue(it).size } + giveFonts.sumOf { fonts.getValue(it).length() } + 1).toInt()); var used = 0; val files = JSONArray()
                fun put(f: File, size: Long): Int = f.inputStream().use { i -> val n = size.toInt(); var got = 0; while (got < n) { val x = i.read(blob, used + got, n - got); if (x < 0) break; got += x }; if (got == n && i.read() < 0) used.also { used += n } else -1 }
                for (e in tree.files.values) {
                    var at = -1
                    // 清单列好以后又变了的，当成没给：打开时会补上重跑，写回时会发现对不上
                    if (e.path in give && e.size > 0) try { at = put(File(tree.root, e.path), e.size) } catch (_: java.io.IOException) { }
                    files.put(JSONArray().put(e.path).put(e.size).put(e.time).put(at))
                }
                val more = JSONArray(); for ((p, f) in fonts) { var at = -1; if (p in giveFonts) try { at = put(f, f.length()) } catch (_: java.io.IOException) { }; more.put(JSONArray().put(p).put(f.length()).put(f.lastModified()).put(at)) }
                s.give("manifest", JSONObject().put("root", tree.root.path).put("dirs", JSONArray(tree.dirs)).put("files", files).put("extra", more).toString().toByteArray()); s.give("blob", blob)
                s.eval("__box.mount().then(String)")
                began = now(); val r = JSONObject(s.eval("__box.run(${JSONObject.quote(main)})", timeoutMs)); val need = r.getJSONArray("need").let { a -> (0 until a.length()).map(a::getString) }
                if (need.isEmpty()) {
                    val out = JSONObject(r.getString("result"))
                    // 别的模块里用到的：带上它再跑
                    if (out.optString("error").startsWith("ModuleNotFoundError")) k.demand[out.optString("error").substringAfter('\'', "").substringBefore('\'').substringBefore('.')]?.let { if (demand.add(it)) return@use }
                    // 第一次用到「Python 加料包」里的库：带上它再跑
                    if (extra == null && out.optString("error").startsWith("ModuleNotFoundError")) { extras(app, "import " + out.optString("error").substringAfter('\'', "").substringBefore('\'').substringBefore('.'))?.let { extra = it; return@use } }
                    val (changes, size) = PyTree.parse(s.eval("__box.changes()"))
                    if (changes.isNotEmpty()) PyTree.apply(tree, changes, s.pull(size), before)
                    ready(app, k)
                    return out
                }
                val base = tree.root.path + "/"; val mine = need.filter { it.startsWith(base) }.map { it.substring(base.length) }.filter { it in tree.files }; val f = need.filter { it in fonts }
                if (mine.isEmpty() && f.isEmpty()) return bad("要读的文件不在工作区里：" + need.first().take(120))
                giveFonts.addAll(f); asked.addAll(mine); give = PyTree.more(tree, give, asked, wide = n > 1) ?: return bad("读取的文件合计超过 ${PyTree.BUDGET shr 20} MB，超出单次上限，请分次处理：" + mine.first())
            }
            return bad("读取的文件过多，补充 $TRIES 次后仍不完整。请分次处理，或在代码中直接写明文件名")
        } catch (_: Cancelled) { return bad("已停止，文件未改动") }
        catch (_: TimeoutException) { return bad(if (began > 0 && now() - began >= timeoutMs - 500) "代码运行超过 ${timeoutMs / 1000} 秒，可能存在死循环，已中止，文件未改动" else "手机当前较繁忙，代码未能及时运行，文件未改动。请稍后重试") }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); return bad("已停止，文件未改动") }
        catch (e: PyTree.Refused) { return bad(e.message.orEmpty()) }
        catch (e: JsBox.Trouble) { return bad(e.message + "，文件未改动") }
        catch (_: OutOfMemoryError) { return bad("手机内存不够，文件未改动。分几次处理") }
    }

    /** 这台手机的 WebView 能不能让 Python 停下来等回答。null：还没试过。 */
    @Volatile private var waits: Boolean? = null
    internal val interactive get() = waits
    /** 会往工作区里放文件或从里面拿文件的工具：前后要把两边对齐。 */
    private val SHARES = setOf("ws.import", "ws.export", "screen.capture", "screen.read_image")

    /**
     * 一边跑一边调用手机工具的脚本（手机脚本、文件程序）。callTool 由调用方负责权限，和旧的运行方式一样。
     * 不能重跑：调用过的工具已经生效。所以文件是打开时才现拿，不靠猜。
     * 还没开始就发现跑不了时抛出 [Unsupported]，由调用方说明原因，不换别的运行方式；开始以后出错就是出错。
     */
    fun runLive(c: Context, root: File, main: String, timeoutMs: Long, cancelled: () -> Boolean, callTool: (String, String) -> String, before: (String) -> String?): JSONObject {
        if (!maybe || waits == false) throw Unsupported()
        val app = c.applicationContext; val k = kit(app); val end = now() + timeoutMs + GRACE_MS + if (saved(app, k, "memory").isFile) 0 else COLD_MS - START_MS
        var tree = PyTree.scan(root); val source = File(tree.root, main).takeIf { it.length() < 2_000_000 }?.readText().orEmpty()
        val fonts = if ("font" in source.lowercase()) File("/system/fonts").listFiles().orEmpty().filter { it.isFile && it.canRead() }.associateBy { it.path } else emptyMap()
        var calls = 0
        fun bad(why: String) = JSONObject().put("ok", false).put("output", "").put("error", why + if (calls > 0) "。已做过的手机操作不会撤回" else "").put("where", "").put("source_line", "")
        val s = try { start(app, k, end, cancelled, extra = extras(app, source), demand = wanted(k, source)) } catch (e: JsBox.Trouble) { return bad("Python 未能启动：" + e.message) } catch (_: Cancelled) { return bad("已停止，文件未改动") }
        try { return s.use {
            if (s.eval("String(__box.canWait())") != "true") { waits = false; throw Unsupported() }
            waits = true
            val files = JSONArray(); for (e in tree.files.values) files.put(JSONArray().put(e.path).put(e.size).put(e.time).put(-1))
            val more = JSONArray(); for ((p, f) in fonts) more.put(JSONArray().put(p).put(f.length()).put(f.lastModified()).put(-1))
            s.give("manifest", JSONObject().put("root", tree.root.path).put("dirs", JSONArray(tree.dirs)).put("files", files).put("extra", more).toString().toByteArray()); s.give("blob", ByteArray(1))
            s.eval("__box.mount().then(String)"); s.eval("String(__box.live(${JSONObject.quote(main)}))", timeoutMs)
            fun keep() { val (changes, size) = PyTree.parse(s.eval("__box.changes()")); if (changes.isNotEmpty()) PyTree.apply(tree, changes, s.pull(size), before) }
            var given = 0
            while (true) {
                val batch = JSONArray(s.eval("__box.next()"))
                for (i in 0 until batch.length()) {
                    val m = batch.getJSONObject(i); val id = m.optInt("id"); fun answer(t: String) { s.eval("String(__box.answer($id,${JSONObject.quote(t)}))") }
                    when {
                        m.has("done") -> { keep(); ready(app, k); return@use JSONObject(m.getString("done")) }
                        m.has("sleep") -> { val until = now() + (m.getDouble("sleep").coerceIn(0.0, 600.0) * 1000).toLong()
                            while (now() < until) { if (cancelled()) throw Cancelled(); if (now() > end) throw TimeoutException(); Thread.sleep(minOf(100, maxOf(1, until - now()))) }; answer("") }
                        m.has("file") -> { val p = m.getString("file"); val base = tree.root.path + "/"
                            val e = if (p.startsWith(base)) tree.files[p.substring(base.length)] else null; val f = if (e != null) File(tree.root, e.path) else fonts[p] ?: throw JsBox.Trouble("要读的文件不在工作区里：" + p.take(120))
                            if (f.length() > PyTree.BUDGET) throw JsBox.Trouble("文件超过 ${PyTree.BUDGET shr 20} MB，无法读取：" + f.name)
                            val name = "f${++given}"; s.give(name, f.readBytes()); s.eval("__box.fill($id,${JSONObject.quote(p)},'$name').then(String)") }
                        else -> { val tool = m.getString("tool"); val shares = tool in SHARES
                            if (shares) { keep(); tree = PyTree.scan(root); s.eval("String(__box.settle())") }
                            calls++; val r = try { callTool(tool, m.getString("args")) } catch (e: Exception) { JSONObject().put("ok", false).put("message", "执行出错：" + (e.message ?: e.javaClass.simpleName).take(120)).toString() }
                            if (shares) { val was = tree; tree = PyTree.scan(root); val fresh = JSONArray()
                                for (e in tree.files.values) was.files[e.path].let { o -> if (o == null || o.size != e.size || o.time != e.time) fresh.put(JSONArray().put(e.path).put(e.size).put(e.time)) }
                                if (fresh.length() > 0) s.eval("String(__box.arrive($fresh))") }
                            answer(r) }
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE") bad("")
        } } catch (_: Cancelled) { return bad("已停止") }
        catch (_: TimeoutException) { return bad("脚本运行超过 ${timeoutMs / 1000} 秒，已中止") }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); return bad("已停止") }
        catch (e: PyTree.Refused) { return bad(e.message.orEmpty()) }
        catch (e: JsBox.Trouble) { return bad(e.message.orEmpty()) }
        catch (_: OutOfMemoryError) { return bad("手机内存不够。分几次处理") }
    }

    /** 后台任务要宿主做的事。每一次都由实现方核对任务、来源、位置和额度；隔离环境里说的话一概不信。 */
    interface TaskHost {
        fun ask(json: String): String
        /** 一段内容；空 = 到头了。不允许时抛 [No]。 */
        fun read(handle: Int, at: Long, n: Int): ByteArray
        fun write(name: String, at: Long, data: ByteArray)
        class No(val code: String, override val message: String) : Exception(message)
    }
    enum class End { DONE, CANCELLED, TIMEOUT, DIED }
    class Ended(val how: End, val out: JSONObject, val message: String = "")
    private const val TASK_ROOT = "/task"
    private const val TASK_PIECE = 4 * 1024 * 1024

    /**
     * 后台任务：没有工作区，只有登记过的输入和输出（见 fds_task.py）。started：Python 已启动，马上开始跑代码。
     * 结束时隔离环境一定已经关掉：超时、停止也一样。
     */
    fun task(c: Context, code: String, start: JSONObject, timeoutMs: Long, cancelled: () -> Boolean, host: TaskHost, started: () -> Unit): Ended {
        if (!maybe || waits == false) throw Unsupported()
        val app = c.applicationContext; val k = kit(app); val end = now() + timeoutMs + COLD_MS + GRACE_MS; val none = JSONObject()
        try {
            return start(app, k, end, cancelled, extra = extras(app, code), demand = wanted(k, code)).use { s ->
                if (s.eval("String(__box.canWait())") != "true") { waits = false; throw Unsupported() }
                waits = true
                val main = code.toByteArray(); val file = JSONArray().put("main.py").put(main.size).put(System.currentTimeMillis()).put(0)
                s.give("manifest", JSONObject().put("root", TASK_ROOT).put("dirs", JSONArray()).put("files", JSONArray().put(file)).put("extra", JSONArray()).toString().toByteArray()); s.give("blob", main)
                s.eval("__box.mount().then(String)"); started(); val stop = now() + timeoutMs
                fun left() = (stop - now()).also { if (it <= 0) throw TimeoutException() }
                fun no(e: TaskHost.No) = JSONObject().put("code", e.code).put("message", e.message).toString()
                s.eval("String(__box.task('$TASK_ROOT','main.py',${JSONObject.quote(start.toString())}))", left()); var given = 0
                while (true) {
                    val batch = JSONArray(s.eval("__box.next()", left()))
                    for (i in 0 until batch.length()) {
                        val m = batch.getJSONObject(i); val id = m.optInt("id"); fun answer(t: String) { s.eval("String(__box.answer($id,${JSONObject.quote(t)}))") }
                        when {
                            m.has("done") -> { ready(app, k); return@use Ended(End.DONE, JSONObject(m.getString("done"))) }
                            m.has("sleep") -> { val until = now() + (m.getDouble("sleep").coerceIn(0.0, 600.0) * 1000).toLong()
                                while (now() < until) { if (cancelled()) throw Cancelled(); left(); Thread.sleep(minOf(100, maxOf(1, until - now()))) }; answer("") }
                            m.has("read") -> { val r = m.getJSONArray("read"); val n = r.getInt(2)
                                val b = try { if (n !in 1..TASK_PIECE) throw TaskHost.No("invalid", "单次读取长度无效"); host.read(r.getInt(0), r.getLong(1), n).also { if (it.size != n) throw TaskHost.No("source_changed", "文件内容不完整，可能已被修改") } } catch (e: TaskHost.No) { answer(no(e)); null }
                                if (b != null) { val name = "r${++given}"; s.give(name, b); s.eval("__box.feed($id,'$name').then(String)") } }
                            m.has("write") -> { val w = m.getJSONArray("write"); val n = w.getInt(2); if (n !in 1..PIECE) throw JsBox.Trouble("写入长度无效")
                                val b = java.util.Base64.getDecoder().decode(s.eval("__box.grab($id)")); if (b.size != n) throw JsBox.Trouble("写入内容不一致")
                                answer(try { host.write(w.getString(0), w.getLong(1), b); "" } catch (e: TaskHost.No) { no(e) }) }
                            else -> answer(try { host.ask(m.getString("ask")) } catch (e: TaskHost.No) { no(e) })
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE") Ended(End.DIED, none)
            }
        } catch (_: Cancelled) { return Ended(End.CANCELLED, none) }
        catch (_: InterruptedException) { return Ended(End.CANCELLED, none) }
        catch (_: TimeoutException) { return Ended(End.TIMEOUT, none) }
        catch (e: JsBox.Trouble) { return Ended(End.DIED, none, e.message.orEmpty()) }
        catch (e: org.json.JSONException) { return Ended(End.DIED, none, "隔离环境返回的内容无效") }
        catch (_: OutOfMemoryError) { return Ended(End.DIED, none, "手机内存不足") }
    }

    private fun uses(source: String, name: String) = Regex("(?m)^\\s*(import|from)\\s[^#\\n]*\\b" + Regex.escape(name) + "\\b").containsMatchIn(source)
    private fun wanted(k: Kit, source: String): MutableSet<String> = k.demand.filterKeys { uses(source, it) }.values.toMutableSet()

    /** 用户装过「Python 加料包」，而且代码用到了里面的库，才带进去。 */
    private fun extras(c: Context, source: String): ByteArray? {
        val dir = File(c.filesDir, "pylib"); val tops = dir.listFiles().orEmpty().map { it.name.removeSuffix(".py") }
        if (tops.none { it.length > 1 && !it.contains('.') && uses(source, it) }) return null
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> z.setLevel(1); dir.walkTopDown().filter { it.isFile && it.extension != "pyc" && it.extension != "so" }.forEach { f -> z.putNextEntry(ZipEntry(f.relativeTo(dir).path)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() } }
        return out.toByteArray()
    }

    private val making = AtomicBoolean()
    /**
     * 第一次用过之后，在后台把启动好的内存和编译好的库存下来，以后启动快好几倍。每个版本做一次。
     * 做的时候隔离环境里只有我们自己的脚本，没有用户的代码。
     */
    private fun ready(c: Context, k: Kit) {
        if (saved(c, k, "compiled").isFile || saved(c, k, "failed").isFile || !making.compareAndSet(false, true)) return
        Thread({ try { make(c) } catch (e: Throwable) { Log.w("FdsPython", "snapshot: " + e.message); try { store(c).mkdirs(); saved(c, k, "failed").writeText("") } catch (_: Exception) { } } finally { making.set(false) } }, "fds-python-ready").apply { priority = Thread.MIN_PRIORITY; start() }
    }

    /** 一次只做一份：两边同时做会写到同一个临时文件里。已经有了就不重做。 */
    @Synchronized fun make(c: Context) {
        val kit = kit(c); val dir = store(c); dir.mkdirs(); val t = now()
        if (saved(c, kit, "memory").isFile && saved(c, kit, "compiled").isFile) return
        dir.listFiles().orEmpty().filter { !it.name.endsWith(kit.id) }.forEach { it.delete() }
        start(c, kit, now() + 180_000, { false }, make = true).use { s ->
            val memory = s.pull(s.eval("__box.freeze()").toInt()); val part = File(dir, "part")
            DeflaterOutputStream(part.outputStream(), java.util.zip.Deflater(1), 1 shl 16).use { it.write(memory) }
            check(part.renameTo(saved(c, kit, "memory")))
            val compiled = s.pull(s.eval("__box.compile()").toInt()); part.writeBytes(compiled); check(part.renameTo(saved(c, kit, "compiled")))
            Log.i("FdsPython", "made ${memory.size} -> ${saved(c, kit, "memory").length()}, ${compiled.size} in ${now() - t} ms")
        }
    }
}
