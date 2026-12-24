package app.fds.tools.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun strSchema(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun strArg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

/**
 * fs.search：按名字找文件。找文件请优先用它，不要去操作“文件管理器”这类应用的界面。
 * 范围遵守「文件管理」的档位（部分文件夹/所有文件），不进 Android 文件夹。
 */
class FsSearchTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "fs.search", version = 1, name = "搜索文件",
        description = "按名字找手机存储里的文件或文件夹。query：名字里包含的文字（不分大小写，可留空只按后缀找）；" +
            "ext：后缀如 pdf、apk（可选）；path：只在这个文件夹里找（可选，默认整个允许范围）；最多返回 50 个，最近修改的在前。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", strSchema(100)); put("ext", strSchema(10)); put("path", strSchema(300))
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 30_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject) =
        "搜索文件：" + (strArg(arguments, "query") ?: "") + (strArg(arguments, "ext")?.let { " ." + it } ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val query = strArg(arguments, "query")?.trim().orEmpty().lowercase()
        val ext = strArg(arguments, "ext")?.trim()?.trimStart('.')?.lowercase().orEmpty()
        if (query.isEmpty() && ext.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "给个名字或后缀")
        FsGuard.requireOn(context)
        val startPath = strArg(arguments, "path").orEmpty()
        val requested = FsGuard.listingRoot(context, startPath.ifEmpty { "/" })
        val starts: List<File> = if (requested != FsGuard.root().canonicalFile) {
            listOf(requested)
        } else if (FsGuard.mode(context) == "folders") {
            FsGuard.folders(context).map { File(FsGuard.root().canonicalFile, it) }
        } else {
            listOf(FsGuard.root().canonicalFile)
        }
        val rootPath = FsGuard.root().canonicalPath
        val found = ArrayList<File>()
        val deadline = System.currentTimeMillis() + 20_000
        outer@ for (start in starts) {
            if (!start.exists()) continue
            val walker = start.walkTopDown().maxDepth(10)
                .onEnter { d -> d.path == rootPath || (!java.nio.file.Files.isSymbolicLink(d.toPath()) &&
                    if (d.parentFile?.path == rootPath) PhonePaths.top(d.name) else PhonePaths.visible(d.name)) }
                .iterator()
            while (walker.hasNext()) {
                if (System.currentTimeMillis() > deadline || found.size >= 400) break@outer
                val f = walker.next()
                if (f == start || !PhonePaths.visible(f.name) || java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                if (f.parentFile?.path == rootPath && !PhonePaths.top(f.name)) continue
                val name = f.name.lowercase()
                if (query.isNotEmpty() && !name.contains(query)) continue
                if (ext.isNotEmpty() && (!f.isFile || f.extension.lowercase() != ext)) continue
                found.add(f)
            }
        }
        val shown = found.sortedByDescending { it.lastModified() }.take(50)
        return buildJsonObject {
            put("count", found.size)
            put("results", buildJsonArray {
                for (f in shown) add(buildJsonObject {
                    put("path", f.path.removePrefix(rootPath).trimStart('/'))
                    put("dir", f.isDirectory)
                    if (f.isFile) put("bytes", f.length())
                })
            })
            if (found.size > shown.size) put("note", "只列出最近修改的 50 个，可以加上后缀或更具体的名字再搜")
        }
    }
}

/** fs.open：用系统里能打开这种文件的应用打开它（看图片、读 PDF 之类）。 */
class FsOpenTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "fs.open", version = 1, name = "打开文件",
        description = "用手机上合适的应用打开一个文件（图片、PDF、文档、视频等）。path 相对存储根目录。打开后由用户自己查看。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("path", strSchema(300)) })
            put("required", buildJsonArray { add("path") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 10_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "打开文件：" + (strArg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolveRead(context, strArg(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        if (f.extension.lowercase() == "apk") throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "安装包请让用户自己点开安装")
        val app = context.applicationContext
        val uri = try {
            FileProvider.getUriForFile(app, app.packageName + ".fileprovider", f)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法打开这个文件")
        }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            app.startActivity(view)
        } catch (e: ActivityNotFoundException) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "手机上没有能打开这种文件的应用")
        }
        return buildJsonObject { put("opened", true) }
    }
}
