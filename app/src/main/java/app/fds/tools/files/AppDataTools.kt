package app.fds.tools.files

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.game.Game
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.shizuku.ShizukuShell
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 读写别的应用在手机存储里的文件夹。安卓不让普通应用进去，所以经高级权限做；命令全部由这里拼好，智能体只能给路径。
 * 每个应用都由用户同意（见 CageTarget 和 ToolEffects），用户的应用禁令照样有效。
 * 两边靠「下载」里的一个临时文件夹交接，用完就删。
 */
internal class AppData(context: Context) {
    private val c = context.applicationContext
    private val root = FsGuard.root().path
    class Entry(val name: String, val dir: Boolean, val bytes: Long)

    /** 单引号里原样；名字里自己的单引号拆开写。 */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private fun fail(m: String, code: String = ErrorCodes.EXECUTION_FAILED): Nothing = throw ToolException(code, m)

    fun check(p: AppDataPath) {
        if (p.pkg == c.packageName || p.pkg.startsWith("app.fds")) fail("不能动 FDS 自己的文件夹", ErrorCodes.TARGET_NOT_ALLOWED)
        if (ScreenPrivacy.isMoneyApp(p.pkg)) fail("这是银行或支付类应用，FDS 不碰它的文件", ErrorCodes.TARGET_NOT_ALLOWED)
        FsGuard.requireOn(c)
        if (!ShizukuShell.ready()) fail("安卓不让普通应用读写 ${p.folder}，要先打开 FDS 的「高级权限」。请用户在「我的 → 高级权限」里启动，不要换别的方式", ErrorCodes.CAPABILITY_UNAVAILABLE)
    }

    private fun sh(command: String): String { Game.stopped(); val (code, out) = ShizukuShell.run(command)
        when (code) { 0 -> return out; 91 -> fail("这个位置经过链接，指到了别的地方，没有继续", ErrorCodes.TARGET_NOT_ALLOWED); 92 -> fail("没有这个文件或文件夹。可能应用还没生成，或者名字写错了", ErrorCodes.TARGET_NOT_FOUND); 93 -> fail("已经有同名的了", ErrorCodes.TARGET_NOT_ALLOWED); 94 -> fail("这是文件夹"); 95 -> fail("放进去的内容核对不上，可能没写完整") 
            126 -> fail("高级权限拒绝了：" + out.take(200), ErrorCodes.TARGET_NOT_ALLOWED); else -> fail("没做成：" + out.take(300).ifEmpty { "错误码 $code" }) } }
    fun path(p: AppDataPath) = "$root/${p.full}"
    /** 真正的位置必须还在这个应用的文件夹里。 */
    private fun inside(p: AppDataPath, at: String) = "r=\$(readlink -f ${quote(at)}) || exit 92; case \"\$r/\" in ${quote("$root/${p.folder}/")}*) ;; *) exit 91;; esac; "
    private fun there(p: AppDataPath) = "[ -e ${quote(path(p))} ] || exit 92; " + inside(p, path(p))
    private fun <T> swap(block: (File) -> T): T { val d = File(FsGuard.root(), "Download/.fds-swap-" + java.util.UUID.randomUUID().toString().take(12)); if (!d.mkdirs()) fail("手机存储写不进去"); return try { block(d) } finally { d.deleteRecursively() } }

    fun list(p: AppDataPath, query: String): List<Entry> = swap { d -> val out = File(d, "list"); val at = path(p)
        val find = if (query.isEmpty()) "find ${quote(at)} -mindepth 1 -maxdepth 1" else "find ${quote(at)} -mindepth 1 -iname ${quote("*" + query.replace(Regex("[\\[\\]?*\\\\]"), "?") + "*")}"
        sh(there(p) + "[ -d ${quote(at)} ] || exit 92; $find -exec stat -c '%F|%s|%n' {} + > ${quote(out.path)} 2>/dev/null; exit 0")
        out.readLines().mapNotNull { l -> val f = l.split('|', limit = 3); if (f.size < 3) null else Entry(f[2].removePrefix("$at/"), f[0] == "directory", f[1].toLongOrNull() ?: 0) }.sortedBy { it.name } }

    /** 是文件还是文件夹、一共多大。 */
    fun size(p: AppDataPath): Pair<Boolean, Long> { val l = sh(there(p) + "if [ -d ${quote(path(p))} ]; then echo d \$(du -sk ${quote(path(p))} | cut -f1); else echo f \$(stat -c %s ${quote(path(p))}); fi").trim().split(' ')
        val n = l.getOrNull(1)?.toLongOrNull() ?: fail("看不出有多大"); return if (l[0] == "d") true to n * 1024 else false to n }

    /** 复制出来交给 use；use 返回后临时的那份就删掉。 */
    fun <T> take(p: AppDataPath, bytes: Long, use: (File) -> T): T { if (bytes + (200L shl 20) > FsGuard.root().usableSpace) fail("手机空间不够，要先复制一份出来")
        return swap { d -> val f = File(d, p.full.substringAfterLast('/')); sh(there(p) + "cp -R ${quote(path(p))} ${quote(f.path)}"); if (!f.exists()) fail("没有复制出来"); use(f) } }

    /** 放一个文件进去，并核对内容。已有的文件保留原来的归属，只换内容。 */
    fun put(p: AppDataPath, from: File) = swap { d -> val f = File(d, "new"); from.copyTo(f); val at = path(p); val up = at.substringBeforeLast('/'); val sum = fileSha256(from)
        sh("[ -d ${quote("$root/${p.folder}")} ] || exit 92; [ -d ${quote(at)} ] && exit 94; mkdir -p ${quote(up)} || exit 1; " + inside(p, up) + "if [ -e ${quote(at)} ]; then " + inside(p, at) + "cat ${quote(f.path)} > ${quote(at)} || exit 1; else cp ${quote(f.path)} ${quote(at)} || exit 1; fi; " +
            "set -- \$(sha256sum ${quote(at)}); [ \"\$1\" = $sum ] || exit 95") }
    fun mkdir(p: AppDataPath) { sh("[ -d ${quote("$root/${p.folder}")} ] || exit 92; [ -e ${quote(path(p))} ] && exit 93; mkdir -p ${quote(path(p))} || exit 1; " + inside(p, path(p)) + "exit 0") }
    fun move(p: AppDataPath, to: AppDataPath) { val up = path(to).substringBeforeLast('/'); sh(there(p) + "[ -e ${quote(path(to))} ] && exit 93; mkdir -p ${quote(up)} || exit 1; " + inside(to, up) + "mv ${quote(path(p))} ${quote(path(to))}") }
    fun remove(p: AppDataPath) { sh(there(p) + "rm -r ${quote(path(p))}") }
    fun exists(p: AppDataPath) = sh("[ -e ${quote(path(p))} ] && echo y || echo n").trim() == "y"

    /** 改之前留一份在工作区，返回它的位置。放不下时返回空。 */
    fun backup(p: AppDataPath): String? { val (_, n) = size(p); if (n > MAX_BACKUP) return null; try { Game.room(c, n) } catch (_: ToolException) { return null }
        val at = "files/appdata_backup/" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + "/" + p.full; val f = CodeWorkspace.resolve(c, at); f.parentFile?.mkdirs()
        take(p, n) { if (!it.copyRecursively(f, false)) fail("备份没做成，没有改动") }; return at }
    companion object { const val MAX_BACKUP = 500L shl 20 }
}

private fun schema(b: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit, req: List<String>) = buildJsonObject { put("type", "object"); put("properties", buildJsonObject(b)); put("required", buildJsonArray { req.forEach { add(JsonPrimitive(it)) } }); put("additionalProperties", false) }
private fun kotlinx.serialization.json.JsonObjectBuilder.str(k: String, max: Int = 1000) = put(k, buildJsonObject { put("type", "string"); put("maxLength", max) })
private fun kotlinx.serialization.json.JsonObjectBuilder.where() { str("package", 255); str("area", 8); str("path") }
private fun at(a: JsonObject, k: String = "path") = AppDataPath.make(Game.s(a, "area").ifEmpty { "data" }, Game.s(a, "package"), Game.s(a, k))
private fun shown(a: JsonObject) = try { at(a).full } catch (e: ToolException) { "Android/" + Game.s(a, "path") }
private const val WHERE = "package 写包名，area 写 data（默认）、obb 或 media，path 写这个应用文件夹里面的位置，如 files/save。"

/** 看、取。 */
class AppDataReadTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor("appdata.read", 1, "读应用自己的文件夹", "读别的应用在 Android/data、Android/obb、Android/media 里的文件，例如游戏下载的资源和存档。$WHERE" +
        "action：list 列出（query 按名字往下级找，offset 翻页）；read 看一个文件的内容，什么格式都行，资源包和压缩包加 entry 看其中一个；get 取到工作区（out 可选，文件夹也行）。要用户同意，并要打开高级权限。",
        schema({ str("action", 10); where(); str("query", 100); str("entry", 300); put("offset", buildJsonObject { put("type", "integer") }); str("bytes", 40); str("out", 300) }, listOf("action", "package")),
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.ALWAYS, timeoutMs = 300_000, readOnly = false)
    override fun describeAction(arguments: JsonObject) = when (Game.s(arguments, "action")) { "list" -> "列出"; "get" -> "复制到工作区："; else -> "读取：" } + "应用自己的文件夹 " + shown(arguments) + "。只读，不会改动"
    override fun problem(arguments: JsonObject): String? = try { at(arguments); if (Game.s(arguments, "action") !in setOf("list", "read", "get")) "action 只能是 list、read、get" else null } catch (e: ToolException) { e.message }

    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; val d = AppData(context); val p = at(a); d.check(p); val from = Game.n(a, "offset", 0).coerceAtLeast(0)
        fun listed(): JsonObject { val q = Game.s(a, "query").trim(); val all = d.list(p, q); val page = all.drop(from).take(200)
            return buildJsonObject { put("folder", p.full); if (page.size < all.size) put("total", all.size); if (q.isNotEmpty()) put("count", all.size)
                put(if (q.isEmpty()) "items" else "results", buildJsonArray { for (e in page) add(buildJsonObject { if (q.isEmpty()) put("name", e.name) else put("path", p.full + "/" + e.name); put("dir", e.dir); if (!e.dir) put("bytes", e.bytes) }) }) } }
        when (Game.s(a, "action")) {
            "list" -> listed()
            "get" -> { val (folder, n) = d.size(p); Game.room(context, n); val to = Game.s(a, "out").trimEnd('/').ifEmpty { "files/appdata/" + p.full.removePrefix("Android/") }; val f = Game.fresh(Game.workspace(context, to, "out"), to)
                d.take(p, n) { if (!it.copyRecursively(f, false)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "没有取到工作区") }
                buildJsonObject { put("path", to); put("dir", folder); put("bytes", FsGuard.size(f)); put("note", "改好后用 appdata.write 的 put 放回去") } }
            else -> { val (folder, n) = d.size(p); if (folder) listed() else d.take(p, n) { f -> FileInspectTool(context).look(f, JsonObject(a.filterKeys { it in setOf("query", "entry", "offset", "bytes") })) } }
        }
    }
}

/** 写。覆盖以前先留一份。 */
class AppDataWriteTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor("appdata.write", 1, "写应用自己的文件夹", "改别的应用在 Android/data、Android/obb、Android/media 里的文件。$WHERE" +
        "action：put 放一个文件进去（from 写工作区里的文件，或用 content 直接写文字），已有的会换掉，旧的先备份到工作区；mkdir 新建文件夹；move 在同一个应用里移动或改名（to 写新位置）。应用正在运行时可能会把文件改回去，先请用户关掉它。",
        schema({ str("action", 10); where(); str("from", 300); str("content", 200_000); str("to") }, listOf("action", "package", "path")),
        risk = RiskLevel.HIGH, requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.ALWAYS, timeoutMs = 300_000, readOnly = false)
    override fun describeAction(arguments: JsonObject): String { val a = arguments; val p = shown(a); return when (Game.s(a, "action")) { "mkdir" -> "在应用自己的文件夹里新建 $p"; "move" -> "把应用文件 $p 移到 ${Game.s(a, "to")}"
        else -> "写入应用自己的文件夹 $p，" + (if (Game.s(a, "from").isNotEmpty()) "内容来自工作区的 ${Game.s(a, "from")}" else "内容 " + excerpt(Game.s(a, "content"))) } + "。应用可能因此出错；覆盖前会先备份" }
    override fun problem(arguments: JsonObject): String? = try { if (at(arguments).inside.isEmpty()) "path 要写应用文件夹里面的位置" else when (Game.s(arguments, "action")) { "put" -> if (Game.s(arguments, "from").isEmpty() == (arguments["content"] == null)) "from 和 content 写一个" else null
        "mkdir" -> null; "move" -> if (at(arguments, "to").inside.isEmpty()) "to 写新位置" else null; else -> "action 只能是 put、mkdir、move" } } catch (e: ToolException) { e.message }

    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; problem(a)?.let(Game::bad); val d = AppData(context); val p = at(a); d.check(p)
        when (Game.s(a, "action")) {
            "mkdir" -> { d.mkdir(p); buildJsonObject { put("created", p.full) } }
            "move" -> { val t = at(a, "to"); d.move(p, t); buildJsonObject { put("moved", p.full); put("to", t.full) } }
            else -> { val from = Game.s(a, "from"); val tmp = if (from.isEmpty()) File.createTempFile("appdata", ".txt", context.cacheDir).also { it.writeText(Game.s(a, "content")) } else Game.workspace(context, from, "from").also { if (!it.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $from") }
                try { val had = d.exists(p); val old = if (had) d.backup(p) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "原来的文件太大，工作区放不下备份，没有改动。请先清理工作区") else null; d.put(p, tmp)
                    buildJsonObject { put("written", p.full); put("bytes", tmp.length()); if (old != null) { put("backup", old); put("note", "旧的在工作区，要恢复就用 put 放回去") } } } finally { if (from.isEmpty()) tmp.delete() } }
        }
    }
}

/** 删。每次都问。 */
class AppDataDeleteTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor("appdata.delete", 1, "删应用自己的文件", "删别的应用在 Android/data、Android/obb、Android/media 里的一个文件或文件夹。$WHERE" + "删之前先备份到工作区；超过 500 MB 备份不了，要写 no_backup=true，删掉就找不回来。每次都会先问用户。",
        schema({ where(); put("no_backup", buildJsonObject { put("type", "boolean") }) }, listOf("package", "path")),
        risk = RiskLevel.HIGH, requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.ALWAYS, timeoutMs = 300_000, readOnly = false)
    override fun describeAction(arguments: JsonObject) = "删除应用自己的文件 " + shown(arguments) + if (Game.yes(arguments, "no_backup")) "。不留备份，删掉就找不回来" else "。会先备份到工作区"
    override fun problem(arguments: JsonObject): String? = try { if (at(arguments).inside.isEmpty()) "不能删整个应用文件夹，写明里面的哪一个" else null } catch (e: ToolException) { e.message }
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        problem(arguments)?.let(Game::bad); val d = AppData(context); val p = at(arguments); d.check(p)
        val old = if (Game.yes(arguments, "no_backup")) null else d.backup(p) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "太大了，工作区放不下备份，没有删。用户同意不留备份时加 no_backup=true")
        d.remove(p); buildJsonObject { put("deleted", p.full); if (old != null) put("backup", old) }
    }
}
