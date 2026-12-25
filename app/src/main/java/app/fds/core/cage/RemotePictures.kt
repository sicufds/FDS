package app.fds.core.cage

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.serialization.json.*

/**
 * 从另一台手机收到的图片，按内容摘要登记来源。改名、复制、移动之后仍然认得。
 * 内容被改过就认不出了：FDS 自己的改图工具会替新文件登记，打包和代码环境里产生的文件不在内。
 */
internal class PictureLedger(private val file: File) {
    data class Origin(val digest: String, val bytes: Long, val device: String, val name: String, val seq: Long, val holds: Set<Holds>, val at: Long) {
        val private get() = holds.any { it in RemoteMarks.PRIVATE }
    }
    private var rows = emptyList<Origin>()
    /** 有登记丢了：收图的文件夹里的图片一律按可能有通知处理。 */
    @Volatile var lost = false
        private set

    init {
        if (file.exists()) try {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            rows = o.getValue("rows").jsonArray.map { e -> val r = e.jsonObject; fun s(k: String) = r.getValue(k).jsonPrimitive.content
                Origin(s("digest"), s("bytes").toLong(), s("device"), s("name"), s("seq").toLong(), RemoteMarks.read(r), s("at").toLong()) }
            lost = o["lost"]?.jsonPrimitive?.booleanOrNull == true
        } catch (_: Exception) { rows = emptyList(); lost = true }
    }

    /** 写完并同步之后才算登记好；失败会抛出，这时图片不能留下。 */
    @Synchronized fun add(o: Origin) {
        // 同一张图收到过两次，标记取两次的合并
        val same = rows.firstOrNull { it.digest == o.digest }
        var next = rows.filter { it.digest != o.digest } + (if (same == null) o else o.copy(holds = o.holds + same.holds)); var gone = lost
        while (next.size > LIMIT) { val drop = next.firstOrNull { !it.private } ?: next.first().also { gone = true }; next = next - drop }
        file.parentFile?.mkdirs(); val part = File(file.path + ".part")
        FileOutputStream(part).use { s -> s.write(buildJsonObject { put("lost", gone); put("rows", buildJsonArray { for (r in next) add(buildJsonObject {
            put("digest", r.digest); put("bytes", r.bytes); put("device", r.device); put("name", r.name); put("seq", r.seq); put("at", r.at); put("holds", buildJsonArray { r.holds.forEach { add(it.name) } }) }) }) }.toString().toByteArray()); s.fd.sync() }
        check(part.renameTo(file)) { "没有写进去" }
        rows = next; lost = gone
    }
    /** 大小对不上的不用算摘要，绝大多数文件在这里就结束了。 */
    @Synchronized fun find(f: File): Origin? {
        val near = rows.filter { it.bytes == f.length() }.ifEmpty { return null }
        val d = digest(f.readBytes()); return near.firstOrNull { it.digest == d }
    }

    companion object {
        private const val LIMIT = 3000
        fun digest(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}

internal object RemotePictures {
    const val FOLDER = "files/devices/"
    @Volatile private var made: PictureLedger? = null
    @Synchronized fun ledger(c: Context): PictureLedger = made ?: PictureLedger(File(c.applicationContext.noBackupFilesDir, "links/pictures.json")).also { made = it }

    /** 参数里写的每个文件，去掉认不出来的。 */
    private fun files(c: Context, e: JsonElement, out: MutableSet<File>) { when (e) {
        is JsonObject -> e.values.forEach { files(c, it, out) }
        is JsonArray -> e.take(200).forEach { files(c, it, out) }
        is JsonPrimitive -> if (e.isString) {
            val s = e.content.trim()
            if (s.isEmpty() || s.length > 400 || s.any { it < ' ' }) return
            val all = listOf<() -> File>({ app.fds.tools.device.CodeWorkspace.resolve(c, s) }, { app.fds.tools.files.FsGuard.resolveRead(c, s) },
                { File(app.fds.tools.files.FsGuard.root(), s.removePrefix("/sdcard").trimStart('/')) }, { File(s) })
            for (f in all) try { f().canonicalFile.takeIf { it.isFile }?.let(out::add) } catch (_: Exception) { }
        }
    } }

    /** 参数里指到的图片，是从哪台手机来的。只返回可能带有通知或个人信息的。 */
    fun named(c: Context, args: JsonObject): PictureLedger.Origin? {
        val l = ledger(c); val found = LinkedHashSet<File>(); files(c, args, found)
        return found.firstNotNullOfOrNull { f -> (try { l.find(f) } catch (_: Exception) { lostOne } ?: lostOne.takeIf { l.lost && "/$FOLDER" in f.path })?.takeIf { it.private } }
    }
    private val lostOne = PictureLedger.Origin("", 0, "", "另一台手机", 0, RemoteMarks.ALL, 0)

    /** 改图工具做出来的新图，来源跟着原图走。 */
    fun follow(c: Context, from: File, to: File) { val l = ledger(c); val o = l.find(from) ?: lostOne.takeIf { l.lost && "/$FOLDER" in from.canonicalPath } ?: return
        val b = to.readBytes(); l.add(o.copy(digest = PictureLedger.digest(b), bytes = b.size.toLong())) }

    /** 这一步会不会把文件送出这台手机。 */
    fun sends(e: ToolEffect?): Boolean = e == null || Cls.E2 in e.classes || Cls.E3 in e.classes || Cls.E4 in e.classes || CageNetworkPolicy.Effect.UPLOAD in e.network

    /** 要送出去的图片来自另一台手机、又可能带有隐私：无论什么级别都当面问，不能记住。 */
    fun careful(c: Context, e: ToolEffect?, args: JsonObject, d: CageGate.Decision): CageGate.Decision {
        if (d.verdict == CageGate.Verdict.DENY || !sends(e)) return d
        val o = named(c, args) ?: return d
        return ask(d, e, o)
    }
    internal fun ask(d: CageGate.Decision, e: ToolEffect?, o: PictureLedger.Origin) = d.copy(verdict = CageGate.Verdict.ASK, asks = d.asks + setOfNotNull(e?.main), grants = emptySet(), rememberable = false,
        note = listOf(d.note, "要送出去的图片来自「${o.name}」，里面可能有通知或个人信息。").filter { it.isNotEmpty() }.joinToString("\n"))
}
