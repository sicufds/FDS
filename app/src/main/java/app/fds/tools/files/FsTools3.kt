package app.fds.tools.files

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun sc(props: JsonObject, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object"); put("properties", props)
    put("required", buildJsonArray { for (r in required) add(JsonPrimitive(r)) })
    put("additionalProperties", false)
}

private fun st(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun ar(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

private fun desc(id: String, name: String, d: String, schema: JsonObject, risk: RiskLevel) = ToolDescriptor(
    id = id, version = 1, name = name, description = d, inputSchema = schema, risk = risk,
    requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.ALWAYS,
    timeoutMs = 300_000, readOnly = false
)

private fun <T> wrap(block: () -> T): T = try {
    block()
} catch (e: ToolException) {
    throw e
} catch (e: IllegalStateException) {
    throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message ?: "失败")
}

/** fs.mkdir */
class FsMkdirTool(private val context: Context) : Tool {
    override val descriptor = desc("fs.mkdir", "新建文件夹", "在手机存储里新建文件夹。path 相对存储根目录，如 Documents/项目A。每次都会先问用户。",
        sc(buildJsonObject { put("path", st(300)) }, listOf("path")), RiskLevel.MEDIUM)

    override fun describeAction(arguments: JsonObject) = "新建文件夹：" + (ar(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, ar(arguments, "path"))
        if (f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, if (f.isDirectory) "文件夹已经存在" else "已经有同名文件")
        if (!f.mkdirs()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "创建失败")
        return buildJsonObject { put("created", f.name) }
    }
}

/** fs.zip */
class FsZipTool(private val context: Context) : Tool {
    override val descriptor = desc("fs.zip", "压缩成 zip", "把文件或文件夹压缩成同目录下的 zip（方便一起发给别人），返回 zip 的位置，之后可用 fs.share 分享。每次都会先问用户。",
        sc(buildJsonObject { put("path", st(300)) }, listOf("path")), RiskLevel.MEDIUM)

    override fun describeAction(arguments: JsonObject) = "压缩：" + (ar(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, ar(arguments, "path"))
        if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "不存在")
        val z = wrap { FileOps.zip(f) }
        return buildJsonObject {
            put("zip", z.path.removePrefix(FsGuard.root().canonicalPath).trimStart('/'))
            put("size", FileOps.sizeText(z.length()))
        }
    }
}

/** fs.edit：在文本文件里查找并替换，比整个重写更安全。 */
class FsEditTool(private val context: Context) : Tool {
    override val descriptor = desc("fs.edit", "修改文本文件", "在文本文件里把 find 替换成 replace（find 必须在文件里恰好出现一次，否则失败，请带上足够的上下文；每一处都要改就加 all=true）。改之前会备份旧版本，可用 undo 撤回。",
        sc(buildJsonObject { put("path", st(300)); put("find", st(5000)); put("replace", st(20000)); put("all", buildJsonObject { put("type", "boolean") }) }, listOf("path", "find", "replace")), RiskLevel.MEDIUM)

    override fun describeAction(arguments: JsonObject) = "修改文件：" + (ar(arguments, "path") ?: "") + "（把" + (if (ar(arguments, "all") == "true") "每一处" else "") + excerpt(ar(arguments, "find").orEmpty()) + "改成" + excerpt(ar(arguments, "replace").orEmpty()) + "）"

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, ar(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        val find = ar(arguments, "find") ?: ""
        if (find.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "find 不能为空")
        val replacement = ar(arguments, "replace") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少替换文字")
        val all = ar(arguments, "all") == "true"; var count = 1
        val note = try {
            app.fds.core.kernel.fs.PhoneDirect.modelReplace(context, f.path, "fs.edit") { text ->
                if (all) count = text.split(find).size - 1
                app.fds.core.kernel.fs.PhoneDirect.editText(text, find, replacement, all)
            }
        } catch (e: app.fds.core.kernel.fs.PhoneDirect.NoMatch) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, e.message ?: "原文对不上，没有改动")
        } catch (_: IllegalArgumentException) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "没有改动：文件要在 1 MiB 以内、是 UTF-8 文字，而且改完内容要有变化")
        } catch (e: app.fds.core.kernel.fs.PhoneDirect.Untouched) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message ?: "文件没有改动")
        } catch (_: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "修改未确认成功，请核对文件与操作记录，勿自动重试")
        }
        return buildJsonObject { put("edited", f.name); put("count", count); put("note", note) }
    }
}
