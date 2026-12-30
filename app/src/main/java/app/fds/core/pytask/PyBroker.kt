package app.fds.core.pytask

import app.fds.core.isolation.PyBox.TaskHost.No
import app.fds.tools.files.Packs
import app.fds.tools.files.Src
import app.fds.tools.game.Broken
import app.fds.tools.game.Npk
import app.fds.tools.game.Unsupported
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * 一次运行期间，隔离环境里的代码和手机之间唯一的通道。只认任务登记过的输入和输出，没有任何别的能力。
 * 所有方法都在运行线程上依次调用。
 */
internal class PyBroker(private val store: PyTaskStore, private val task: PyTask, private val stopAsked: () -> Boolean,
                        /** 返回不能再读的原因；空 = 可以。 */
                        private val revoked: (PyInput) -> String? = { null },
                        private val clock: () -> Long = System::currentTimeMillis) : app.fds.core.isolation.PyBox.TaskHost, Closeable {
    private val home = store.home(task.id); private val log = store.log(task.id)
    private val inputs = task.inputs.associateBy { it.alias }

    private class Handle(val input: PyInput, val entry: Int?, val size: Long)
    private val handles = ArrayList<Handle>()
    private val files = HashMap<String, Src>()

    /** 一个包里的目录。id 就是位置。 */
    private class Item(val name: String, val size: Long, val problem: String?)
    private inner class Pack(val input: PyInput) : Closeable {
        val npk: Npk?; val kind: String?; val zip: java.util.zip.ZipFile?; val items: List<Item>
        init { val f = File(input.path); val head = Src(f).use { it.part(0, 512) }
            if (Npk.refuse(head) == null) { npk = Npk.open(f); kind = null; zip = null; items = npk.entries.map { Item(it.key, it.size, it.problem) } }
            else { npk = null; kind = Packs.kind(head) ?: throw No("unsupported_format", "「${input.alias}」不是可识别的压缩包或资源包")
                if (kind == "zip") { zip = java.util.zip.ZipFile(f); items = zip.entries().asSequence().filter { !it.isDirectory }.map { Item(it.name, it.size, null) }.toList() } else { zip = null; items = Packs.list(f, kind).map { Item(it.name, it.size, null) } } } }
        private val byName by lazy { HashMap<String, Int>().also { m -> items.forEachIndexed { i, x -> m.putIfAbsent(x.name, i) } } }
        fun find(id: Int?, name: String?): Int = (if (id != null) id.takeIf { it in items.indices } else byName[name.orEmpty().replace('\\', '/').trimStart('/')])
            ?: throw No("not_found", "「${input.alias}」中没有" + (if (id != null) "编号 $id" else "名称「${name.orEmpty().take(80)}」") + "，共 ${items.size} 个文件")
        fun data(i: Int): ByteArray { val x = items[i]; x.problem?.let { throw No(if ("加密" in it) "protected_entry" else "unsupported_format", it) }
            if (x.size > ENTRY) throw No("quota_exceeded", "单个文件超过 ${ENTRY shr 20} MB")
            val b = if (npk != null) npk.data(npk.entries[i]) else if (zip != null) zip.getInputStream(zip.getEntry(x.name)).use { s -> val o = java.io.ByteArrayOutputStream(); val b = ByteArray(65_536); while (o.size() <= ENTRY) { val k = s.read(b); if (k < 0) break; o.write(b, 0, k) }; o.toByteArray() }
                else Packs.read(File(input.path), kind!!, x.name, ENTRY + 1)?.second ?: throw No("not_found", "包中没有该文件")
            if (b.size > ENTRY) throw No("quota_exceeded", "单个文件超过 ${ENTRY shr 20} MB"); return b }
        override fun close() { try { npk?.close(); zip?.close() } catch (_: Exception) { } }
    }
    private val packs = HashMap<String, Pack>()
    /** 最近打开的几个包内文件。放不下就丢掉最早的，再读时重新取。 */
    private val recent = LinkedHashMap<Pair<String, Int>, ByteArray>(16, 0.75f, true)
    private fun data(p: Pack, i: Int): ByteArray = recent.getOrPut(p.input.alias to i) { p.data(i) }.also {
        while (recent.size > 1 && recent.values.sumOf { b -> b.size.toLong() } > ENTRY) recent.remove(recent.keys.first()) }

    private inner class Out(val name: String, val file: File, val sum: MessageDigest, var size: Long) { val stream = FileOutputStream(file, true) }
    private val outs = LinkedHashMap<String, Out>()
    private val kept: Map<String, JSONObject>
    /** 恢复运行时上次的检查点内容。 */
    val checkpoint: String?
    private var read = task.read; private var written = 0L; private var hasResult = false

    init {
        File(home, "result.json").delete(); val saved = File(home, "checkpoint.json"); val dir = File(home, "out")
        if (task.checkpointAt > 0) {
            val o = try { JSONObject(saved.readText()) } catch (_: Exception) { throw No("checkpoint_invalid", "检查点无法读取，请重新运行") }
            if (o.optString("hash") != task.specHash) throw No("checkpoint_invalid", "代码或输入与检查点不一致，请重新运行")
            checkpoint = o.getString("value"); kept = o.getJSONArray("outputs").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.associateBy { it.getString("name") } }
            for ((n, k) in kept) { val f = part(n); val size = k.getLong("bytes"); val d = MessageDigest.getInstance("SHA-256")
                if (!f.isFile || f.length() < size || !digest(f, size, d).contentEquals(k.getString("sha256"))) throw No("checkpoint_invalid", "已写出的「$n」与检查点不一致，请重新运行") }
        } else { checkpoint = null; kept = emptyMap(); dir.deleteRecursively() }
        // 上次已写出的都算在内，这次还没打开的也一样：它们最后同样会放进工作区
        written = kept.values.sumOf { it.getLong("bytes") }
        dir.mkdirs()
    }
    private fun part(name: String) = File(File(home, "out"), task.outputs.indexOf(name).toString() + ".part")
    private fun digest(f: File, size: Long, d: MessageDigest): String { f.inputStream().use { i -> val b = ByteArray(1 shl 16); var left = size; while (left > 0) { val k = i.read(b, 0, minOf(b.size.toLong(), left).toInt()); if (k < 0) break; d.update(b, 0, k); left -= k } }; return hex((d.clone() as MessageDigest).digest()) }

    /** 每次读之前都核对：还允不允许、文件还是不是登记时的那一份。 */
    private fun check(i: PyInput) {
        revoked(i)?.let { throw No("permission_denied", it) }
        val f = File(i.path); if (!f.isFile || f.length() != i.size || f.lastModified() != i.time) throw No("source_changed", "「${i.alias}」在任务运行期间已被修改或移除，请重新提交")
    }
    private fun input(o: JSONObject) = inputs[o.optString("alias")]?.also(::check) ?: throw No("permission_denied", "任务没有登记输入「${o.optString("alias").take(40)}」")
    private fun pack(i: PyInput) = try { packs.getOrPut(i.alias) { Pack(i) } } catch (e: Unsupported) { throw No(if ("加密" in e.message.orEmpty() || "密码" in e.message.orEmpty()) "protected_entry" else "unsupported_format", e.message.orEmpty()) }

    override fun ask(json: String): String {
        val o = JSONObject(json); val r = JSONObject()
        guard { when (o.getString("kind")) {
            "ping" -> { }
            "log" -> log.add(o.getString("text").take(20_000))
            "progress" -> { val d = o.optDouble("done", 0.0); val t = if (o.isNull("total")) null else o.optDouble("total"); store.touch(task.id, task.attempt) { it.copy(done = d.takeIf(Double::isFinite) ?: 0.0, total = t?.takeIf { x -> x.isFinite() && x > 0 }, stage = o.optString("stage").take(80)) } }
            "stat" -> { val i = input(o); r.put("alias", i.alias).put("source", i.source).put("size", i.size).put("modified", i.time).put("seekable", true).put("type", Packs.name(Src(File(i.path)).use { it.part(0, 512) }).ifEmpty { "unknown" }) }
            "open" -> { val i = input(o); r.put("handle", add(Handle(i, null, i.size))).put("size", i.size) }
            "entries" -> { val p = pack(input(o)); val from = o.optInt("offset").coerceAtLeast(0); val to = minOf(from + PAGE, p.items.size); val l = JSONArray()
                for (n in from until to) { val x = p.items[n]; l.put(JSONObject().put("id", n).put("name", x.name).put("size", x.size).put("readability", if (x.problem == null) "readable" else if ("加密" in x.problem) "protected" else "unsupported").apply { x.problem?.let { put("reason", it) } }) }
                r.put("entries", l).put("count", p.items.size); if (to < p.items.size) r.put("next", to) }
            "entry" -> { val i = input(o); val p = pack(i); val n = p.find(if (o.isNull("by_id")) null else o.getInt("by_id"), if (o.isNull("by_name")) null else o.getString("by_name")); r.put("size", data(p, n).size).put("handle", add(Handle(i, n, data(p, n).size.toLong()))) }
            "output" -> r.put("at", output(o.getString("name")).size)
            "checkpoint" -> { val v = small(o); val list = JSONArray(); for (x in outs.values) { x.stream.fd.sync(); list.put(JSONObject().put("name", x.name).put("bytes", x.size).put("sha256", hex((x.sum.clone() as MessageDigest).digest()))) }
                // 恢复后还没重新打开的输出，检查点里原样留着
                for ((n, k) in kept) if (n !in outs) list.put(k)
                store.put(File(home, "checkpoint.json"), JSONObject().put("hash", task.specHash).put("value", v).put("outputs", list).toString()); store.update(task.id, task.attempt) { it.copy(checkpointAt = clock()) } }
            "result" -> { if (hasResult) throw No("conflict", "结果已提交，只能提交一次"); store.put(File(home, "result.json"), small(o)); hasResult = true }
            else -> throw No("invalid", "不支持的操作")
        } }
        seen(); return r.put("cancel", stopAsked()).toString()
    }
    private fun small(o: JSONObject): String { val v = o.getString("value"); if (v.toByteArray().size > 64 * 1024 + 16) throw No("quota_exceeded", "内容超过 64 KB"); return v }
    private fun add(h: Handle): Int { if (handles.size >= 200_000) throw No("quota_exceeded", "打开的文件过多"); handles.add(h); return handles.size - 1 }
    private fun <T> guard(f: () -> T): T = try { f() } catch (e: Unsupported) { throw No("unsupported_format", e.message.orEmpty()) } catch (e: Broken) { throw No("damaged", "文件不完整或已损坏：" + e.message) }
        catch (e: java.util.zip.ZipException) { throw No("damaged", "压缩包已损坏") } catch (e: java.io.EOFException) { throw No("damaged", "文件不完整") } catch (e: java.io.IOException) { throw No("io_error", "读写失败：" + (e.message ?: "").replace(home.path, "").take(120)) }

    override fun read(handle: Int, at: Long, n: Int): ByteArray = guard {
        val h = handles.getOrNull(handle) ?: throw No("invalid", "文件未打开"); check(h.input); if (at < 0 || at > h.size - n) throw No("invalid", "读取位置超出范围")
        val b = if (h.entry != null) data(pack(h.input), h.entry).copyOfRange(at.toInt(), at.toInt() + n) else files.getOrPut(h.input.alias) { Src(File(h.input.path)) }.part(at, n)
        read += b.size; seen(); b }

    private fun output(name: String): Out {
        if (name !in task.outputs) throw No("permission_denied", "任务没有登记输出「${name.take(60)}」，请写入 outputs")
        if (name in outs) throw No("conflict", "输出「$name」已打开过")
        val f = part(name); val k = kept[name]; val d = MessageDigest.getInstance("SHA-256"); val size = k?.getLong("bytes") ?: 0
        if (k == null) f.delete() else { java.io.RandomAccessFile(f, "rw").use { it.setLength(size) }; digest(f, size, d) }
        return Out(name, f, d, size).also { outs[name] = it }
    }
    override fun write(name: String, at: Long, data: ByteArray) = guard {
        val o = outs[name] ?: throw No("invalid", "输出未打开"); if (at != o.size) throw No("invalid", "输出只能顺序写入")
        if (written + data.size > task.quota) throw No("quota_exceeded", "输出合计超过 ${task.quota shr 20} MB")
        if (home.usableSpace < data.size + SPARE) throw No("no_space", "手机存储空间不足")
        o.stream.write(data); o.sum.update(data); o.size += data.size; written += data.size; seen() }

    private fun seen() = store.touch(task.id, task.attempt) { it.copy(seenAt = clock(), read = read, written = written) }

    /** 运行成功后把输出放进工作区。全部放好才算；中途失败就把已放的撤掉。 */
    fun commit(): List<PyOutput> {
        for (o in outs.values) o.stream.close()
        // 恢复后代码没有再打开的输出，内容仍是检查点里的那些
        val all = outs.values.map { Triple(it.name, it.file, it.size) } + kept.filter { it.key !in outs }.map { (n, k) -> Triple(n, part(n).also { f -> java.io.RandomAccessFile(f, "rw").use { it.setLength(k.getLong("bytes")) } }, k.getLong("bytes")) }
        if (all.isEmpty()) return emptyList()
        val rel = "files/python/" + task.id; val dir = File(task.root, rel); if (!dir.isDirectory && !dir.mkdirs()) throw No("io_error", "无法在工作区中新建文件夹")
        if (dir.canonicalFile != File(File(task.root).canonicalFile, rel)) throw No("io_error", "工作区路径无效")
        val made = ArrayList<File>()
        try { return all.map { (name, f, size) -> val to = File(dir, name); val tmp = File(dir, ".$name.part"); made.add(tmp); f.copyTo(tmp, true); if (tmp.length() != size) throw No("io_error", "「$name」未完整写入"); if (!tmp.renameTo(to)) throw No("io_error", "无法写入「$name」"); made.add(to)
            PyOutput(name, "$rel/$name", size, f.inputStream().use { i -> val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 16); while (true) { val k = i.read(b); if (k < 0) break; d.update(b, 0, k) }; hex(d.digest()) }) } }
        catch (e: Exception) { made.forEach { it.delete() }; dir.delete(); throw if (e is No) e else No("io_error", "结果文件未能写入工作区：" + (e.message ?: "").take(120)) }
    }

    override fun close() { for (o in outs.values) try { o.stream.close() } catch (_: Exception) { }; files.values.forEach { try { it.close() } catch (_: Exception) { } }; packs.values.forEach { it.close() } }

    companion object {
        const val ENTRY = 64 * 1024 * 1024; const val PAGE = 500; const val SPARE = 100L * 1024 * 1024
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun sha(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
    }
}
