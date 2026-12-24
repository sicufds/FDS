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

    private const val HEAP = 512L * 1024 * 1024
    private const val START_MS = 25_000L
    /** 还没有存下启动好的内存时，第一次要从头编译，慢的手机上超过 25 秒。 */
    private const val COLD_MS = 45_000L
    /** 启动和收发文件另外给的时间。 */
    private const val GRACE_MS = 8_000L
    private const val PIECE = 3 * 1024 * 1024
    private const val TRIES = 8
    private val NEEDED = listOf(JavaScriptSandbox.JS_FEATURE_WASM_COMPILATION, JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN,
        JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER, JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)

    /** null：还没连过，不知道。 */
    @Volatile private var able: Boolean? = null
    val maybe: Boolean get() = JsBox.supported && able != false

    private class Kit(val id: String, val libs: List<String>, val info: JSONObject)
    @Volatile private var kit: Kit? = null
    private fun asset(c: Context, name: String) = c.assets.open("py/$name").use { it.readBytes() }
    private fun kit(c: Context): Kit = kit ?: JSONObject(String(asset(c, "box.json"))).let { o -> Kit(o.getString("id"), o.getJSONArray("libs").let { a -> (0 until a.length()).map(a::getString) }, o.getJSONObject("info")) }.also { kit = it }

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
                        is MemoryLimitExceededException -> { lease.dead(); throw JsBox.Trouble("代码用的内存太多，已中止") }
                        is SandboxDeadException -> { lease.dead(); throw JsBox.Trouble("隔离环境意外结束，可能是内存不够") }
                        is IsolateTerminatedException -> throw JsBox.Trouble("隔离环境意外结束，可能是内存不够")
                        is EvaluationResultSizeLimitExceededException -> throw JsBox.TooBig()
                        else -> throw JsBox.Trouble((why?.message ?: "Python 没有跑起来").take(500))
                    }
                }
            }
        }
        /** 取回脚本那边准备好的一长串内容。 */
        fun pull(total: Int): ByteArray {
            val out = ByteArray(total); var at = 0
            while (at < total) { val n = minOf(PIECE, total - at); val b = java.util.Base64.getDecoder().decode(eval("__box.pull($at,$n)")); if (b.size != n) throw JsBox.Trouble("取回结果时对不上"); b.copyInto(out, at); at += n }
            return out
        }
        override fun close() = lease.close()
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun start(c: Context, k: Kit, end: Long, cancelled: () -> Boolean, make: Boolean = false, extra: ByteArray? = null): Session {
        val lease = JsBox.open(c, HEAP)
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
                if (extra != null) { s.give("extra.zip", extra); libs.add("extra.zip") }
            }
            if (!snapshot) s.give("quick.py", asset(c, "quick.py")); if (make) s.give("warm.py", asset(c, "warm.py"))
            val limit = if (snapshot) START_MS else COLD_MS
            s.eval(String(asset(c, "box.js")) + "\n;0", limit)
            val t = s.eval("__box.start(${JSONObject().put("libs", JSONArray(libs)).put("info", k.info).put("make", make).put("snapshot", snapshot)}).then(JSON.stringify)", limit)
            Log.i("FdsPython", "started $t snapshot=$snapshot")
            return s
        } catch (_: TimeoutException) { s.close(); if (!make) ready(c, k); throw JsBox.Trouble("Python 没有按时启动。FDS 正在后台准备，过一分钟再试会快很多") }
        catch (e: Throwable) {
            s.close(); if (e !is JsBox.Trouble || !saved(c, k, "memory").isFile || make) throw e
            // 存的内存用不了：删掉重做，这次从头启动
            Log.w("FdsPython", "snapshot dropped: " + e.message); saved(c, k, "memory").delete(); saved(c, k, "compiled").delete()
            return start(c, k, end, cancelled, false, extra)
        }
    }

    /**
     * 运行工作区里的一个 .py。返回的格式和旧的 PySandbox 一样：{ok, output, error, where, source_line}。
     * before：写工作区之前备份这个文件，不能备份就返回原因。
     */
    fun run(c: Context, root: File, main: String, timeoutMs: Long, cancelled: () -> Boolean, before: (String) -> String?): JSONObject {
        if (!maybe) throw Unsupported()
        val app = c.applicationContext; val k = kit(app); val end = now() + timeoutMs + GRACE_MS + if (saved(app, k, "memory").isFile) 0 else COLD_MS - START_MS
        val asked = linkedSetOf(main)   // 代码真的要用的，每次重跑都带着
        val tree = PyTree.scan(root); val source = File(tree.root, main).takeIf { it.length() < 2_000_000 }?.readText().orEmpty()
        val fonts = if ("font" in source.lowercase()) File("/system/fonts").listFiles().orEmpty().filter { it.isFile && it.canRead() }.associateBy { it.path } else emptyMap()
        var give = PyTree.choose(tree, main, source); val giveFonts = LinkedHashSet<String>(fonts.keys.filter { it in source }); var extra = extras(app, source)
        fun bad(why: String) = JSONObject().put("ok", false).put("output", "").put("error", why).put("where", "").put("source_line", "")
        try {
            for (n in 1..TRIES) start(app, k, end, cancelled, extra = extra).use { s ->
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
                val r = JSONObject(s.eval("__box.run(${JSONObject.quote(main)})", timeoutMs)); val need = r.getJSONArray("need").let { a -> (0 until a.length()).map(a::getString) }
                if (need.isEmpty()) {
                    val out = JSONObject(r.getString("result"))
                    // 第一次用到「Python 加料包」里的库：带上它再跑
                    if (extra == null && out.optString("error").startsWith("ModuleNotFoundError")) { extras(app, "import " + out.optString("error").substringAfter('\'', "").substringBefore('\'').substringBefore('.'))?.let { extra = it; return@use } }
                    val (changes, size) = PyTree.parse(s.eval("__box.changes()"))
                    if (changes.isNotEmpty()) PyTree.apply(tree, changes, s.pull(size), before)
                    ready(app, k)
                    return out
                }
                val base = tree.root.path + "/"; val mine = need.filter { it.startsWith(base) }.map { it.substring(base.length) }.filter { it in tree.files }; val f = need.filter { it in fonts }
                if (mine.isEmpty() && f.isEmpty()) return bad("要读的文件不在工作区里：" + need.first().take(120))
                giveFonts.addAll(f); asked.addAll(mine); give = PyTree.more(tree, give, asked, wide = n > 1) ?: return bad("要读的文件加起来超过 ${PyTree.BUDGET shr 20} MB，一次放不下。分几次处理：" + mine.first())
            }
            return bad("要读的文件太多，来回补了 $TRIES 次还不够。分几次处理，或者把文件名直接写在代码里")
        } catch (_: Cancelled) { return bad("已停止，文件没有改动") }
        catch (_: TimeoutException) { return bad("代码运行超过 ${timeoutMs / 1000} 秒（可能是死循环），已中止，文件没有改动") }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); return bad("已停止，文件没有改动") }
        catch (e: PyTree.Refused) { return bad(e.message.orEmpty()) }
        catch (e: JsBox.Trouble) { return bad(e.message + "，文件没有改动") }
        catch (_: OutOfMemoryError) { return bad("手机内存不够，文件没有改动。分几次处理") }
    }

    /** 用户装过「Python 加料包」，而且代码用到了里面的库，才带进去。 */
    private fun extras(c: Context, source: String): ByteArray? {
        val dir = File(c.filesDir, "pylib"); val tops = dir.listFiles().orEmpty().map { it.name.removeSuffix(".py") }
        if (tops.none { it.length > 1 && !it.contains('.') && Regex("(?m)^\\s*(import|from)\\s[^#\\n]*\\b" + Regex.escape(it) + "\\b").containsMatchIn(source) }) return null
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
