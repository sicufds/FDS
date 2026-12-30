package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.*
import app.fds.tools.files.Packs
import app.fds.tools.files.Src
import app.fds.tools.files.ZipSlice
import app.fds.tools.game.Broken
import app.fds.tools.game.Game
import app.fds.tools.game.Npk
import app.fds.tools.game.Pack
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.zip.ZipFile

/**
 * 已安装应用的安装包里，公开资源（assets、res/raw）的内容：看，或者取到工作区。
 * 只读安装包本身，哪些应用不能看和 [ApkResourcesTool] 是同一条规则；应用的账号和数据目录不在安装包里，这里碰不到。
 */
internal class ApkAssetTool(context: Context) : Tool {
    private val c = context.applicationContext; private val apks = ApkResourcesTool(c)
    override val descriptor = with(Game) { tool("device.apk_asset", "读安装包中的资源", "读已安装应用安装包中的一个公开资源（assets/…、res/raw/…），多大都行。先用 device.apk_resources 查有哪些。" +
        "是 .npk 资源包时：默认列出里面的资源，format 按格式、query 按文件名筛，offset/limit 翻页，entry 写文件名，或 id:编号，看那一个的内容。其他文件直接给内容。hex 按字节分页，limit 默认 1024、最大 2048，把 next_offset 传给 offset 续读。" +
        "save=true 取到工作区：资源包用 ids、format 或 query 说明取哪些，一次最多 500 个，png=true 时贴图另放一张 PNG；其他文件整个取出。action=search 在资源包全部文件中查找 query（scope=text 查内容，name 查文件名），action=snapshot 记录文件清单供 archive.diff 比较。out 是工作区文件夹。加密的内容不解密。",
        RiskLevel.MEDIUM, false, listOf("package", "path")) { str("package", 255); str("path", 512); str("entry"); str("format", 20); str("query", 100); int("offset"); int("limit"); ids("ids"); bool("save"); bool("png"); str("out"); str("action", 10); str("scope", 10); int("cursor") } }
        .copy(requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.ALWAYS)

    override fun describeAction(arguments: JsonObject): String { val a = arguments
        return "从 ${Game.s(a, "package")} 的安装包里" + (if (Game.yes(a, "save")) "取出" else "读取") + "公开资源「${Game.s(a, "path")}」" + (if (Game.yes(a, "save")) "到工作区" else "") + "。不会启动应用，也不访问账号数据。" }

    override fun problem(arguments: JsonObject): String? = when {
        !isValidPackageName(Game.s(arguments, "package")) -> "package 要写包名，如 com.example.game"
        !open(Game.s(arguments, "path")) -> "path 写安装包中的位置，以 assets/ 或 res/raw/ 开头"
        Game.s(arguments, "action") !in setOf("", "search", "snapshot") -> "action 只能是 search 或 snapshot"
        else -> null }

    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; problem(a)?.let(Game::bad); val pkg = Game.s(a, "package"); val path = Game.s(a, "path"); val first = apks.snapshot(pkg)
        val apk = first.paths.map(::File).firstOrNull { it.isFile && it.canRead() && ZipFile(it).use { z -> z.getEntry(path)?.isDirectory == false } } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "安装包里没有 $path。先用 device.apk_resources 查准确的位置")
        val at = ZipSlice.find(apk, path) ?: throw Broken("安装包里没有 $path"); val save = Game.yes(a, "save"); val name = path.substringAfterLast('/')
        fun <T> stream(f: (java.io.InputStream) -> T): T = ZipFile(apk).use { z -> z.getInputStream(z.getEntry(path)).use(f) }
        fun part(n: Int) = stream { i -> val b = ByteArray(minOf(n.toLong(), at.size).toInt()); var k = 0; while (k < b.size) { val r = i.read(b, k, b.size - k); if (r < 0) break; k += r }; b.copyOf(k) }
        val out = if (Npk.refuse(part(24)) == null) Pack.open(c, apk, path).use { p -> if (Game.s(a, "action") == "search") app.fds.tools.game.PackScan.search(app.fds.tools.game.PackScan.rows(p), p.count, a) else if (Game.s(a, "action") == "snapshot") app.fds.tools.game.PackScan.snapshot(c, "安装包:$pkg/$path", p) else if (save) Pack.extract(c, p, a, name.substringBeforeLast('.')) else Pack.inspect(p, a) }
            else if (Game.s(a, "action").isNotEmpty()) throw app.fds.tools.game.Unsupported("该文件不是可识别的资源包，不能查找或记录清单")
            else if (save) { val to = Game.s(a, "out").trimEnd('/').ifEmpty { "files/unpacked/" + Game.folder(pkg) } + "/" + Game.folder(name); val f = Game.fresh(Game.workspace(c, to, "out"), to); Game.room(c, at.size)
                val t = File(f.parentFile, "." + f.name + ".part"); try { stream { i -> t.outputStream().use { o -> val b = ByteArray(1 shl 16); while (true) { Game.stopped(); val k = i.read(b); if (k < 0) break; o.write(b, 0, k) } } }; if (!t.renameTo(f)) throw Broken("写不进去") } finally { t.delete() }
                buildJsonObject { put("path", to); put("bytes", f.length()) } }
            else stream { input -> buildJsonObject { put("name", name); with(Pack) { streamContent(input, at.size, a) } } }
        if (apks.snapshot(pkg) != first) throw Broken("安装包刚更新，请重新执行")
        buildJsonObject { put("package", pkg); for ((k, v) in out) put(k, v) }
    }

    companion object { fun open(p: String) = (p.startsWith("assets/") || p.startsWith("res/raw/")) && !p.endsWith("/") && p.split('/').none { it.isEmpty() || it == "." || it == ".." } && p.none { it.isISOControl() || it == '\\' } }
}
