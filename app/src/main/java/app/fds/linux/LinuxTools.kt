package app.fds.linux

import android.content.Context
import app.fds.Workspaces
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.DataFiles
import app.fds.tools.game.Game
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private const val ABOUT = "独立的 Linux 环境（Ubuntu，root 身份），在系统隔离的进程里运行，与手机系统、FDS 和其他应用隔开。里面不设限制：可以联网、apt-get / pip 安装软件、编译、运行任何程序。它不是手机的 shell，不能操作手机，也看不到手机文件；文件进出用 linux.copy。"

private fun num(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.intOrNull
private fun text(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()

private fun <T> box(c: Context, f: () -> T): T {
    if (!LinuxBox.ready(c)) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "尚未安装 Linux 环境。请用户打开「工具 → Linux 环境」，点击「下载并安装」。下载会占用流量和空间，由用户决定，不要代为点击。")
    return try { f() } catch (e: IOException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message ?: "Linux 环境出错") }
}

/** 一次给 AI 的输出：太长时留开头和结尾。 */
internal fun clip(s: String, most: Int = 12_000): String = if (s.length <= most) s else s.take(most / 4) + "\n…（省略 ${s.length - most} 字，可将输出写入文件后分段查看）…\n" + s.takeLast(most - most / 4)

private fun report(j: LinuxBox.Job, from: Long, wait: Int): JsonObject {
    // 任务被停止时，这条命令也停：没有人再等它的结果了
    try { j.done.await(wait.coerceIn(0, 240).toLong(), TimeUnit.SECONDS) } catch (e: InterruptedException) { LinuxBox.kill(j); Thread.currentThread().interrupt(); throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }
    val (out, at) = j.since(from)
    return buildJsonObject { put("id", j.id); put("running", j.running); j.exit?.let { put("exit", it) }; j.trouble?.let { put("stopped", it) }; put("output", clip(out)); put("read_to", at); put("seconds", ((if (j.running) System.currentTimeMillis() else j.ended) - j.started) / 1000)
        if (j.running) put("note", "仍在运行。用 linux.job 传 id 和 from=read_to 继续查看，stop=true 停止") else if (j.exit == 66 && out.contains("cd:")) put("note", "cwd 指定的文件夹不存在") }
}

class LinuxRunTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("linux.run", "在 Linux 环境中运行命令", ABOUT +
        "command 是一段 bash，可以多行。默认在 /root 运行，cwd 可改；变量和当前文件夹不带到下一条。最多等 wait 秒（默认 60，最多 240），没跑完会返回 id，继续在后台运行，用 linux.job 查看。装软件用 apt-get install -y。签名安装包请在环境中用 keytool 新建测试密钥。", RiskLevel.MEDIUM, false, listOf("command")) { str("command", 30_000); str("cwd", 1000); int("wait") } }
    override fun describeAction(arguments: JsonObject) = "在隔离的 Linux 环境中运行：" + text(arguments, "command").take(300) + "\n它与手机系统隔开，无法访问手机中的文件和应用。"
    override fun execute(arguments: JsonObject): JsonObject = box(context) {
        val cmd = text(arguments, "command"); if (cmd.isBlank()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "command 不能为空")
        report(LinuxBox.run(context, cmd, text(arguments, "cwd").ifBlank { "/root" }, Workspaces.currentId()), 0, num(arguments, "wait") ?: 60) }
}

class LinuxJobTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("linux.job", "查看 Linux 环境中的命令", "查看 linux.run 启动的命令：id 是编号，from 写上次的 read_to 只看新的输出，wait 最多等几秒。input 给正在等输入的程序送一行文字；stop=true 停止它。不写 id 列出自己的命令。", RiskLevel.LOW, false, emptyList()) { int("id"); int("from"); int("wait"); str("input", 4000); bool("stop") } }
    override fun describeAction(arguments: JsonObject) = if (text(arguments, "stop") == "true") "停止 Linux 环境中的一条命令" else "查看 Linux 环境中的命令"
    override fun execute(arguments: JsonObject): JsonObject = box(context) {
        val me = Workspaces.currentId(); val id = num(arguments, "id")
        if (id == null) buildJsonObject { put("jobs", kotlinx.serialization.json.JsonArray(LinuxBox.all().filter { it.owner == me }.takeLast(15).map { j -> buildJsonObject { put("id", j.id); put("command", j.command.take(120)); put("running", j.running); j.exit?.let { put("exit", it) } } })) }
        else { val j = LinuxBox.job(id)?.takeIf { it.owner == me } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有编号为 $id 的命令，可能已过期")
            if (text(arguments, "stop") == "true") { LinuxBox.kill(j); report(j, (num(arguments, "from") ?: 0).toLong(), 3) }
            else { val s = text(arguments, "input"); if (s.isNotEmpty() && !j.say(s)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "命令已结束，无法输入"); report(j, (num(arguments, "from") ?: 0).toLong(), num(arguments, "wait") ?: if (s.isEmpty()) 0 else 2) } } }
}

class LinuxCopyTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("linux.copy", "在工作区和 Linux 环境之间复制文件", "to=linux：把工作区的 path（files/… 或 repos/…，文件或文件夹）复制进环境的 dir 文件夹（默认 /work）。to=workspace：把环境里的 path（绝对路径）复制到工作区 files/linux/，重名时自动编号。" +
        "手机上的文件先用 file.op 导入工作区。符号链接不复制。复制进环境的内容可能被其中的程序发到网上，不要放入密码、密钥等。", RiskLevel.MEDIUM, false, listOf("to", "path")) { str("to", 12); str("path", 1000); str("dir", 1000) } }
    override fun describeAction(arguments: JsonObject) = if (text(arguments, "to") == "linux") "把工作区的 ${text(arguments, "path")} 复制进 Linux 环境。环境可以联网，其中的程序可能将内容发送出去。" else "把 Linux 环境中的 ${text(arguments, "path")} 复制到工作区"
    override fun problem(arguments: JsonObject): String? = when { text(arguments, "to") !in setOf("linux", "workspace") -> "to 只能是 linux 或 workspace"
        text(arguments, "to") == "workspace" && !text(arguments, "path").startsWith("/") -> "环境里的路径要从 / 开始写"; text(arguments, "dir").let { it.isNotEmpty() && !it.startsWith("/") } -> "dir 要从 / 开始写"; else -> null }
    override fun execute(arguments: JsonObject): JsonObject = box(context) { val path = text(arguments, "path")
        if (text(arguments, "to") == "linux") { val f = CodeWorkspace.resolve(context, path); if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区中没有 $path"); val dir = text(arguments, "dir").ifEmpty { "/work" }
            val (n, bytes) = LinuxBox.send(context, f, f.name, dir); buildJsonObject { put("files", n); put("bytes", bytes); put("at", dir.trimEnd('/') + "/" + f.name) } }
        else { val root = CodeWorkspace.root(context); val (f, got) = collect(context, path, File(root, "files/linux"), minOf(DataFiles.MAX_TOTAL - DataFiles.total(context), root.usableSpace - (200L shl 20)))
            buildJsonObject { put("files", got.files); put("bytes", got.bytes); put("at", "files/linux/" + f.name); if (got.skipped > 0) put("skipped", "${got.skipped} 个符号链接或特殊文件未复制") } } }
}

/** 从环境取一个文件或文件夹，放进 folder；重名时编号，绝不覆盖。先放进临时文件夹，完整了再就位。 */
internal fun collect(c: Context, path: String, folder: File, room: Long): Pair<File, LinuxFiles.Taken> {
    if (room <= 0) throw IOException("存储空间不足")
    folder.mkdirs(); val part = File(folder, ".part-" + System.nanoTime()); if (!part.mkdirs()) throw IOException("无法写入目标文件夹")
    try { val got = LinuxBox.fetch(c, path, part, room); val one = part.listFiles().orEmpty().singleOrNull() ?: throw IOException("没有可复制的文件（符号链接和特殊文件不复制）")
        var to = File(folder, one.name); var n = 2; while (to.exists()) to = File(folder, one.nameWithoutExtension + " ($n)" + (if (one.isFile && one.extension.isNotEmpty()) "." + one.extension else "")).also { n++ }
        if (!one.renameTo(to)) throw IOException("无法写入目标文件夹"); return to to got
    } finally { part.deleteRecursively() }
}
