package app.fds.plugin

import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 压缩和解压。不认识插件和权限，只管把文件做对。说明可以直接给用户看。 */
internal object Zips {
    const val FILES = 5_000
    const val BYTES = 2L * 1024 * 1024 * 1024
    /** 给手机留的空间。 */
    private const val SPARE = 100L * 1024 * 1024

    class Item(val name: String, val file: File?, val text: String? = null)
    class Packed(val file: File, val count: Int)
    class Opened(val folder: File, val files: List<Pair<String, Long>>)

    /** 包里的名字：用 / 分层。跳出文件夹的、带怪字符的返回空。 */
    fun name(raw: String): String? {
        val s = raw.replace('\\', '/'); if (s.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(s)) return null
        val l = s.split('/').filter { it.isNotEmpty() && it != "." }
        return if (l.isEmpty() || l.size > 20 || l.any { p -> p == ".." || p.toByteArray().size > 200 || p != p.trim() || p.any { it.isISOControl() || it in ":*?\"<>|" } }) null else l.joinToString("/")
    }

    private fun copy(from: InputStream, to: java.io.OutputStream, most: Long, stopped: () -> Boolean): Long {
        val b = ByteArray(1 shl 16); var n = 0L
        while (true) { if (stopped()) throw IllegalStateException("已停止"); val r = from.read(b); if (r < 0) return n; n += r; if (n > most) throw IllegalStateException("过大，手机空间不足，或者超过了 2 GB"); to.write(b, 0, r) }
    }
    private fun room(dir: File) = minOf(BYTES, dir.usableSpace - SPARE)
    private fun folder(d: File) = check(d.isDirectory || d.mkdirs()) { "无法新建文件夹：${d.name}" }
    /** 重名时加 (1)、(2)。 */
    fun free(dir: File, name: String): File { val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else name.substring(0, dot) + " ($it)" + name.substring(dot)) }.first { !it.exists() } }

    /** 先写成临时文件，全部写完才改成正式的名字，中途停下不会留半个压缩包。 */
    fun pack(items: List<Item>, to: File, stopped: () -> Boolean): Packed {
        val all = LinkedHashMap<String, Item>(); val seen = HashSet<String>()
        fun add(n: String, i: Item) { val c = name(n) ?: throw IllegalStateException("「$n」不能当文件名"); check(seen.add(c.lowercase())) { "存在两个同名项「$c」。请用 { path, name } 为其中一个指定其他名称" }; all[c] = i; check(all.size <= FILES) { "最多放 $FILES 个文件" } }
        for (i in items) { val f = i.file
            if (f == null) add(i.name, i) else if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { add(i.name + "/" + it.relativeTo(f).path, Item("", it)) } else { check(f.isFile) { "没有这个文件：${f.name}" }; add(i.name, i) } }
        check(all.isNotEmpty()) { "没有可压缩的内容" }; check(all.values.sumOf { it.file?.length() ?: 0L } <= BYTES) { "合计超过 2 GB" }
        val dir = to.absoluteFile.parentFile!!; folder(dir); val part = File.createTempFile(".fds-", ".part", dir); var left = room(dir)
        try {
            ZipOutputStream(part.outputStream().buffered(1 shl 16)).use { z -> for ((n, i) in all) { z.putNextEntry(ZipEntry(n)); left -= copy(i.file?.inputStream() ?: i.text.orEmpty().byteInputStream(), z, left, stopped).coerceAtLeast(0); z.closeEntry() } }
            val out = free(dir, to.name); check(part.renameTo(out)) { "压缩包存不进去" }; return Packed(out, all.size)
        } finally { part.delete() }
    }

    /** 解到 parent 里的一个新文件夹，不碰已有的文件。出了任何问题，新文件夹整个去掉。 */
    fun unpack(zip: File, parent: File, title: String, stopped: () -> Boolean): Opened {
        // 中文 Windows 打的包，文件名常常不是 UTF-8
        val z = try { open(zip) } catch (_: ZipException) { throw IllegalStateException("无法打开：不是压缩包，或文件已损坏") }
        z.use { val l = it.entries().toList().filter { e -> !e.isDirectory }; check(l.isNotEmpty()) { "压缩包是空的" }; check(l.size <= FILES) { "里面超过 $FILES 个文件" }
            val names = l.map { e -> name(e.name) ?: throw IllegalStateException("压缩包里有不安全的文件名：${e.name.take(60)}") }; check(names.map { n -> n.lowercase() }.toSet().size == names.size) { "压缩包里有重名的文件" }
            folder(parent); val dir = free(parent, name(title)?.substringAfterLast('/') ?: "压缩包"); check(dir.mkdir()) { "无法新建文件夹：${dir.name}" }
            try { var left = room(parent); val got = ArrayList<Pair<String, Long>>()
                for ((i, e) in l.withIndex()) { val f = File(dir, names[i]); check(f.canonicalPath.startsWith(dir.canonicalPath + "/")) { "压缩包里有不安全的文件名" }; folder(f.parentFile!!)
                    val n = try { it.getInputStream(e).use { s -> java.nio.file.Files.newOutputStream(f.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE).use { o -> copy(s, o, left, stopped) } } }
                        catch (_: ZipException) { throw IllegalStateException("无法解压：压缩包已损坏，或设有密码") }
                    left -= n; got.add(names[i] to n) }
                return Opened(dir, got)
            } catch (e: Throwable) { dir.deleteRecursively(); throw e } }
    }
    private fun open(f: File): ZipFile = try { ZipFile(f).also { z -> try { z.entries().toList().firstOrNull { '\uFFFD' in it.name }?.let { throw IllegalArgumentException() } } catch (e: IllegalArgumentException) { z.close(); throw e } } } catch (e: Exception) { if (e is ZipException && e.cause == null && !mangled(e)) throw e; ZipFile(f, java.nio.charset.Charset.forName("GBK")) }
    private fun mangled(e: Exception) = e.message.orEmpty().let { "entry name" in it || "CEN" in it || "encoding" in it || "comment" in it }
}

/**
 * 插件的 file.zip、file.unzip、file.pick、file.share。文件都在这边搬，插件只拿到名字和大小。
 * 用户在系统窗口里亲手选的文件，先复制一份只给这次运行用，写成 picked:编号/名字；手机里的路径照常按这个插件的权限判断。
 */
internal class PluginFiles(private val host: Host) {
    interface Host {
        val stopped: Boolean
        fun step(tool: String, args: JsonObject): JsonObject
        /** 请用户选，复制进 into。返回空 = 没有选。 */
        fun pick(mime: String, many: Boolean, into: File): List<File>
        fun cache(): File
        fun real(path: String): String
    }
    private val picked = java.util.concurrent.ConcurrentHashMap<Int, File>(); private var count = 0; private var room: File? = null
    /** 用户同意之后要做的那一件，只由 LiveTools 里的几个文件工具取走。 */
    @Volatile private var job: ((List<File>, File?) -> Unit)? = null
    fun go(from: List<File>, to: File?) { (job ?: throw IllegalStateException("没有要做的事")).also { job = null }(from, to) }

    fun close() { picked.clear(); room?.let { it.deleteRecursively(); live.remove(it.name); it.parentFile?.delete() }; room = null }

    /** 用户选过的文件；普通路径返回空。 */
    fun mine(path: String): File? { if (!path.startsWith(HEAD)) return null; return picked[path.removePrefix(HEAD).substringBefore('/').toIntOrNull() ?: -1] ?: throw IllegalStateException("该文件为上次运行时选择，已不存在。请重新选择，或选择后用 save 保存") }

    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun show(f: File) = f.path.replace("/storage/emulated/0/", "/sdcard/")
    private fun need(p: String, what: String) = p.trim().ifEmpty { throw IllegalStateException(what) }

    /** 问用户，同意了就做 act。 */
    private fun <T> ask(tool: String, from: List<String>, to: String, title: String, act: (List<File>, File?) -> T): T {
        var out: Result<T>? = null; job = { f, t -> out = runCatching { act(f, t) }; out!!.getOrThrow() }
        try { host.step(tool, buildJsonObject { if (from.isNotEmpty()) put("paths", JsonArray(from.map { JsonPrimitive(host.real(it)) })); if (to.isNotEmpty()) put("to", host.real(to)); if (title.isNotEmpty()) put("title", title.take(200)) }) }
            // 做的时候出了错，用原来的说明
            catch (e: Exception) { out?.exceptionOrNull()?.let { throw it }; throw e } finally { job = null }
        return (out ?: throw IllegalStateException("没有做成")).getOrThrow()
    }

    fun act(op: String, o: JsonObject): JsonElement? = when (op) {
        "filePick" -> pick(o)
        "filePack" -> { val to = need(o.text("to"), "第一个参数为压缩包的保存位置，例如 \"/sdcard/Download/方案.zip\"").let { if (it.endsWith(".zip", true)) it else "$it.zip" }; val l = (o["items"] as? JsonArray).orEmpty(); check(l.size in 1..200) { "第二个参数为要压缩的内容，1 到 200 项" }
            class Want(val name: String, val path: String, val file: File?, val text: String?)
            val want = l.map { x -> val i = x as? JsonObject ?: throw IllegalStateException("压缩内容应为路径，或 { name, text }"); val name = i.text("name").trim()
                if (i["text"] != null) Want(need(name, "写 text 时也要写 name，比如 { name: \"设置.json\", text }"), "", null, i.text("text")) else { val p = need(i.text("path"), "压缩内容应为路径，或 { name, text }").trimEnd('/'); Want(name.ifEmpty { p.substringAfterLast('/') }, p, mine(p), null) } }
            check(want.sumOf { it.text?.length ?: 0 } <= 2_000_000) { "直接写的文字加起来最多 200 万字" }
            val phone = want.filter { it.path.isNotEmpty() && it.file == null }; val more = want.size - phone.size
            val r = ask("fs.pack", phone.map { it.path }, to, if (more > 0) "另外 $more 样：" + want.filter { it !in phone }.joinToString("、") { it.name }.take(150) else "") { f, t -> val at = phone.zip(f).toMap(); Zips.pack(want.map { w -> Zips.Item(w.name, w.file ?: at[w], w.text) }, t!!) { host.stopped } }
            buildJsonObject { put("path", show(r.file)); put("size", r.file.length()); put("count", r.count) } }
        "fileUnpack" -> { val p = need(o.text("path"), "请写明要解压的压缩包"); val own = mine(p); val title = (own?.name ?: p.trimEnd('/').substringAfterLast('/')).substringBeforeLast('.').trim().ifEmpty { "压缩包" }
            val to = o.text("to").trim().ifEmpty { if (own != null) "/sdcard/Download" else p.substringBeforeLast('/', "").ifEmpty { throw IllegalStateException("第二个参数为解压的目标文件夹") } }
            val r = ask("fs.unpack", if (own == null) listOf(p) else emptyList(), to, if (own != null) own.name else "") { f, t -> Zips.unpack(own ?: f.single(), t!!, title) { host.stopped } }
            var n = 0; val some = r.files.takeWhile { n += it.first.length + 20; n < REPLY }
            buildJsonObject { put("path", show(r.folder)); put("count", r.files.size); put("files", buildJsonArray { for ((a, s) in some) add(buildJsonArray { add(JsonPrimitive(a)); add(JsonPrimitive(s)) }) }) } }
        "fileKeep" -> { val f = mine(need(o.text("path"), "只有刚选的文件才用 save")) ?: throw IllegalStateException("只有刚选的文件才用 save"); val to = need(o.text("to"), "请写明保存的文件夹")
            val r = ask("fs.keep", emptyList(), to, f.name) { _, d -> val t = d!!; check(t.isDirectory || t.mkdirs()) { "无法新建文件夹" }; Zips.free(t, f.name).also { g -> try { java.nio.file.Files.copy(f.toPath(), g.toPath()) } catch (e: java.io.IOException) { g.delete(); throw IllegalStateException("保存失败，手机空间可能不足") } } }
            JsonPrimitive(show(r)) }
        "fileText" -> { val p = need(o.text("path"), "请写明要读取的文件"); val f = mine(p); JsonPrimitive(if (f != null) words(f) else ask("fs.text_read", listOf(p), "", "") { l, _ -> words(l.single()) }) }
        "fileShare" -> { val l = (o["paths"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.contentOrNull.orEmpty().trim() }; check(l.size in 1..50 && l.none { it.isEmpty() }) { "请写明要分享的文件，1 到 50 个" }; check(l.none { it.startsWith(HEAD) }) { "刚选的文件先用 save 存到手机里，再分享" }
            host.step("fs.share", buildJsonObject { if (l.size == 1) put("path", host.real(l[0])) else put("paths", JsonArray(l.map { JsonPrimitive(host.real(it)) })) }); JsonNull }
        else -> null
    }

    private fun words(f: File): String { check(f.isFile) { "没有这个文件：${f.name}" }; check(f.length() <= 800_000) { "文件过大，最多读 20 万字" }
        return f.readText().removePrefix("\uFEFF").also { check('\u0000' !in it) { "这不是文字文件" }; check(it.length <= REPLY) { "文件过长，最多读 20 万字" } } }

    private fun pick(o: JsonObject): JsonElement {
        val many = o.text("many") == "true"; val t = o["type"]
        val (mime, ends) = if (t is JsonArray) "*/*" to t.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty().trim().removePrefix(".").lowercase() }.also { l -> check(l.size in 1..20 && l.all { it.matches(Regex("[a-z0-9]{1,12}")) }) { "type 写成 [\".json\", \".txt\"] 这样" } }
            else when (o.text("type").ifEmpty { "any" }) { "image" -> "image/*" to emptyList(); "model" -> "*/*" to listOf("onnx"); "zip" -> "*/*" to listOf("zip"); "any" -> "*/*" to emptyList(); else -> throw IllegalStateException("type 写 \"image\"、\"model\"、\"zip\"、\"any\"，或者结尾的清单，比如 [\".json\"]") }
        val base = room ?: own().also { check(it.mkdirs()) { "没有地方放选好的文件" }; room = it }
        val into = File(base, "${++count}"); check(into.mkdir()) { "没有地方放选好的文件" }
        val got = host.pick(mime, many, into)
        got.firstOrNull { f -> ends.isNotEmpty() && f.extension.lowercase() !in ends }?.let { into.deleteRecursively(); throw IllegalStateException("选的是「${it.name}」，要选 ${ends.joinToString("、") { e -> ".$e" }} 结尾的文件") }
        return buildJsonArray { for (f in got) { val n = ++count; picked[n] = f; add(buildJsonObject { put("name", f.name); put("size", f.length()); put("path", "$HEAD$n/${f.name}") }) } }
    }

    /** 每次运行一个自己的文件夹：几个插件同时运行时，谁也清不掉别人选的。顺便清掉上次没来得及清的。 */
    private fun own(): File { val all = File(host.cache(), "picked"); all.listFiles().orEmpty().filter { it.name !in live }.forEach { it.deleteRecursively() }
        val n = java.util.UUID.randomUUID().toString(); live.add(n); return File(all, n) }

    companion object { private val live = java.util.concurrent.ConcurrentHashMap.newKeySet<String>(); const val HEAD = "picked:"; private const val REPLY = 200_000 }
}
