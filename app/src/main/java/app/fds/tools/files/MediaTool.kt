package app.fds.tools.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.fds.Projects
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.ScreenPrivacy
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add

/**
 * media：多应用协作的“素材通道”。别的 AI 应用生成了图片/视频、用户或 AI 点了“保存”之后，
 *  mark  先记个时间点（在让对方生成之前调用）
 *  new   列出时间点之后新出现的图片/视频
 *  wait  等到新文件出现并且写完（视频可能要几分钟）
 *  import 把文件拷进项目素材文件夹，并在项目备注里记下来源
 *  send  把一个文件交给指定应用（带着文件打开它的“接收分享”页），之后用屏幕工具补说明、点发送
 */
class MediaTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "media", version = 1, name = "图片视频素材",
        description = "多应用协作时搬运图片和视频。流程：①让别的 AI 应用生成之前先 action=mark；②生成完后在那个应用里点“保存/下载”把成品存到手机；" +
            "③action=wait（等新文件出现，kind=image/video/any，timeout 秒，默认 60，最多 170）或 action=new（只看一眼）；" +
            "④action=import 把新文件放进项目素材文件夹（project=项目标题片段，path=文件路径，或 all_new=true 全部导入；label=来源应用名，会记在项目备注里）；" +
            "⑤action=send 把文件交给下一个应用（package=包名；path=手机里的路径，或 project+name 指项目素材里的文件；text=可选的附带文字），" +
            "它会带着文件打开对方的接收页，之后用屏幕工具补充要求并点发送。需要「文件管理」里允许 Pictures、DCIM、Movies 或 Download。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                for (k in listOf("action", "kind", "project", "path", "name", "label", "package", "text")) {
                    put(k, buildJsonObject { put("type", "string"); put("maxLength", 500) })
                }
                put("timeout", buildJsonObject { put("type", "integer") })
                put("since", buildJsonObject { put("type", "integer") })
                put("all_new", buildJsonObject { put("type", "boolean") })
            })
            put("required", buildJsonArray { add("action") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 190_000,
        readOnly = false
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    override fun describeAction(arguments: JsonObject) = "素材：" + arguments.str("action")

    override fun execute(arguments: JsonObject): JsonObject {
        return when (arguments.str("action")) {
            "mark" -> {
                lastMark = System.currentTimeMillis()
                lastFound = emptyList()
                buildJsonObject { put("marked_at", lastMark); put("note", "已记下时间点，之后新保存的图片/视频才会被找到。") }
            }
            "new" -> listNew(arguments, wait = false)
            "wait" -> listNew(arguments, wait = true)
            "import" -> doImport(arguments)
            "send" -> doSend(arguments)
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 只能是 mark / new / wait / import / send")
        }
    }

    // ---- 找新文件 ----

    private fun scanDirs(): List<File> {
        FsGuard.requireOn(context)
        val wanted = listOf("DCIM", "Pictures", "Movies", "Download")
        val allowed = if (FsGuard.mode(context) == "folders") wanted.filter { it in FsGuard.folders(context) } else wanted
        if (allowed.isEmpty()) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "「文件管理」没有允许 Pictures、DCIM、Movies、Download 里的任何一个，请让用户去工具页勾选，否则找不到别的应用保存的图片和视频。")
        }
        return allowed.map { File(FsGuard.root(), it) }.filter { it.isDirectory }
    }

    private fun scan(since: Long, want: String): List<File> {
        val found = ArrayList<File>()
        val deadline = System.currentTimeMillis() + 8_000
        var visited = 0
        outer@ for (dir in scanDirs()) {
            val it = dir.walkTopDown().maxDepth(6).onEnter { d -> !d.name.startsWith(".") }.iterator()
            while (it.hasNext()) {
                if (System.currentTimeMillis() > deadline || visited++ > 6000) break@outer
                val f = it.next()
                if (!f.isFile) continue
                if (!MediaKinds.matches(f.name, want)) continue
                if (f.length() <= 0 || f.lastModified() < since - 1500) continue
                found.add(f)
            }
        }
        return found.sortedByDescending { it.lastModified() }
    }

    private fun listNew(a: JsonObject, wait: Boolean): JsonObject {
        val since = (a["since"] as? JsonPrimitive)?.longOrNull ?: lastMark
        if (since <= 0L) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "先用 action=mark 记个时间点（在让别的应用生成之前）")
        val want = a.str("kind").ifEmpty { "any" }
        val timeout = (((a["timeout"] as? JsonPrimitive)?.longOrNull ?: 60L).coerceIn(5L, 170L)) * 1000
        val deadline = System.currentTimeMillis() + timeout
        var prev: Map<String, Long> = emptyMap()
        var files = scan(since, want)
        var settled = false
        while (wait) {
            val sizes = files.associate { it.path to it.length() }
            if (files.isNotEmpty() && sizes == prev) { settled = true; break }
            if (System.currentTimeMillis() >= deadline) break
            prev = sizes
            try { Thread.sleep(2500) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt(); throw ToolException(ErrorCodes.EXECUTION_FAILED, "stopped")
            }
            files = scan(since, want)
        }
        lastFound = files
        val root = FsGuard.root().path
        return buildJsonObject {
            put("count", files.size)
            put("finished", if (wait) settled else files.isNotEmpty())
            put("files", buildJsonArray {
                for (f in files.take(20)) add(buildJsonObject {
                    put("path", f.path.removePrefix(root).trimStart('/'))
                    put("kind", MediaKinds.kindOf(f.name) ?: "")
                    put("bytes", f.length())
                    put("seconds_ago", (System.currentTimeMillis() - f.lastModified()) / 1000)
                })
            })
            if (files.isEmpty()) put("note", "还没有新的图片/视频。确认在那个应用里点了“保存/下载”；有的应用保存在自己的目录里（不在相册），可以用 fs.search 按名字找，或者让用户看一下它存到哪了。")
            else if (wait && !settled) put("note", "文件还在变大或超时，可能没写完，稍后再 wait 一次。")
        }
    }

    // ---- 导入项目 ----

    private fun doImport(a: JsonObject): JsonObject {
        val key = a.str("project")
        val project = Projects.find(context, key)
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "找不到项目，先用 project 工具创建或 list 看看")
        val sources = ArrayList<File>()
        val path = a.str("path")
        if (path.isNotEmpty()) sources.add(FsGuard.resolve(context, path))
        if ((a["all_new"] as? JsonPrimitive)?.booleanOrNull == true) {
            if (lastFound.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "先 media new 或 wait 找到新文件")
            sources.addAll(lastFound.take(20))
        }
        if (sources.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "给 path，或 all_new=true")
        val dest = Projects.filesDir(context, project)
        val done = ArrayList<String>()
        val label = a.str("label")
        for (src in sources.distinct()) {
            if (!src.isFile) continue
            FsGuard.checkSize(src)
            var name = if (sources.size == 1 && a.str("name").isNotEmpty()) {
                a.str("name").replace(Regex("[^\\w.\\-\\u4e00-\\u9fa5]"), "_")
            } else src.name
            if (name.substringAfterLast('.', "").isEmpty()) name += "." + src.extension
            name = MediaKinds.uniqueName(name) { File(dest, it).exists() }
            src.copyTo(File(dest, name), overwrite = false)
            done.add(name)
        }
        if (done.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有可导入的文件")
        project.notes = (project.notes + "\n素材：" + done.joinToString("、") + (if (label.isNotEmpty()) "（来自 $label）" else "")).trim()
        Projects.save(context, project)
        return buildJsonObject {
            put("imported", buildJsonArray { for (n in done) add(n) })
            put("project", project.title)
            put("note", "已放进项目素材文件夹。要交给下一个应用时：media action=send，project 和 name 写这里的名字。")
        }
    }

    // ---- 交给另一个应用 ----

    private fun doSend(a: JsonObject): JsonObject {
        val pkg = a.str("package")
        if (pkg.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 package（用 device.list_apps 查包名）")
        if (ScreenPrivacy.isProtected(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "用户不允许 AI 使用这个应用（黑名单/白名单），不要绕过，告诉用户。")
        }
        val file: File = if (a.str("project").isNotEmpty() && a.str("name").isNotEmpty()) {
            val p = Projects.find(context, a.str("project"))
                ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "找不到这个项目")
            File(Projects.filesDir(context, p), a.str("name"))
        } else {
            FsGuard.resolve(context, a.str("path"))
        }
        if (!file.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        val app = context.applicationContext
        val uri = try {
            FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法生成分享链接")
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = MediaKinds.mimeOf(file.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            if (a.str("text").isNotEmpty()) putExtra(Intent.EXTRA_TEXT, a.str("text"))
            setPackage(pkg)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            app.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            app.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "这个应用不接收分享的" + (MediaKinds.kindOf(file.name) ?: "文件") + "。改用它自己的上传按钮：device.open_app 打开它，用屏幕工具点“+”或“上传”，在选择器里选这个文件。")
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "打开失败：" + (e.message ?: ""))
        }
        return buildJsonObject {
            put("opened", true)
            put("note", "已带着文件打开对方的接收页。接下来用 screen.read 看界面，补充要求文字并点发送；等它做完用 screen.wait_for。")
        }
    }

    companion object {
        @Volatile private var lastMark: Long = 0L
        @Volatile private var lastFound: List<File> = emptyList()
    }
}
