package app.fds.tools.device

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.fds.AppLaunch
import app.fds.core.execution.ScopedResourceContext
import app.fds.core.tool.*
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException

/** Only Android's public installation files for the exact current-profile launcher package. */
internal class ApkResourcesTool(context: Context) : Tool {
    private val ctx = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "device.apk_resources", version = 4, name = "查看安装包公开资源",
        description = "传 package 查询 assets 和 res/raw。可传 archive 指向公开 .npk，只查 NXPK 明文目录，包内路径统一以 / 分隔，读取时照抄返回的 path。configs_only=true 可只列配置候选。partial 会保留可验证的名称并报告跳过原因，mapping_verified=false 时只列名称。query 按名称筛选（NPK 可用 | 分隔最多 12 个词，任一命中），改传 entry 读小型文字配置（有 archive 时填包内完整路径）。翻页、分包、archive 和 entry 都带回 revision。用 next_offset 翻页。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                for ((key, size) in mapOf("package" to 255, "query" to 256, "entry" to 512, "archive" to 512, "revision" to 64))
                    put(key, buildJsonObject { put("type", "string"); put("maxLength", size) })
                put("configs_only", buildJsonObject { put("type", "boolean") })
                for (key in listOf("part", "offset", "limit"))
                    put(key, buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add("package") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 10_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String {
        val pkg = (arguments["package"] as? JsonPrimitive)?.content.orEmpty()
        val entry = (arguments["entry"] as? JsonPrimitive)?.content.orEmpty()
        val archive = (arguments["archive"] as? JsonPrimitive)?.content.orEmpty()
        val src = if (archive.isEmpty()) "原版安装包" else "原版安装包内的资源包「$archive」"
        val what = if (entry.isEmpty()) "一页公开目录信息" else "一页配置原文「$entry」"
        return "从 $pkg 的$src 读取$what 并返回给调用方。不会启动应用或访问账号数据目录。"
    }

    override fun problem(arguments: JsonObject): String? = try {
        ApkPage.parse(arguments)
        null
    } catch (e: IllegalArgumentException) { "请检查包名、分包、分页与 revision，archive 仅接受公开 .npk 路径。query 和 entry 不能同时填写。" }

    private fun allowed(pkg: String): Boolean =
        pkg != ctx.packageName && !ScreenPrivacy.isProtected(pkg) &&
            (!ScopedResourceContext.active() || ScopedResourceContext.allowsScreen(pkg))

    private fun deny(): Nothing = throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "当前范围不允许读取这个应用的安装资源。")
    private fun missing(): Nothing = throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "找不到当前用户可见的原版应用或公开安装资源。")
    private fun changed(): Nothing = throw ToolException(ErrorCodes.EXECUTION_FAILED, "安装包版本或分包已变化，请从主包第一页重新查询。")

    internal data class Snapshot(val revision: String, val paths: List<String>)

    @Suppress("DEPRECATION")
    internal fun snapshot(pkg: String): Snapshot {
        if (!allowed(pkg)) deny()
        if (AppLaunch.inventory(ctx, includeClones = false, pkg = pkg, allowed = ::allowed)
                .none { it.pkg == pkg && !it.twin }) missing()
        val info = ctx.packageManager.getPackageInfo(pkg, 0)
        val app = info.applicationInfo ?: missing()
        if (info.packageName != pkg || app.packageName != pkg || !app.enabled) missing()
        val base = app.publicSourceDir ?: missing()
        val splits = app.splitPublicSourceDirs?.toList().orEmpty()
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (!allowed(pkg)) deny()
        return Snapshot("$version-${info.lastUpdateTime}", listOf(base) + splits)
    }

    override fun execute(arguments: JsonObject): JsonObject {
        try {
            val p = ApkPage.parse(arguments)
            val first = snapshot(p.pkg)
            if (p.revision.isNotEmpty() && p.revision != first.revision) changed()
            val path = first.paths.getOrNull(p.part) ?: missing()
            val apk = File(path)
            if (!apk.isAbsolute || apk.extension != "apk" || !apk.isFile || !apk.canRead()) missing()
            if (!allowed(p.pkg)) deny()
            val result = if (p.archive.isEmpty()) {
                ApkResourceReader.read(apk, p.query, p.entry, p.offset, p.limit)
            } else {
                NpkDirectory.read(apk, p.archive, p.query, p.entry, p.offset, p.limit, p.configsOnly)
            }
            val data = Json.parseToJsonElement(result).jsonObject
            if (snapshot(p.pkg) != first) changed()
            return buildJsonObject {
                put("package", p.pkg)
                put("part", p.part)
                put("parts", first.paths.size)
                put("revision", first.revision)
                for ((key, value) in data) put(key, value)
            }
        } catch (e: ToolException) {
            throw e
        } catch (e: PackageManager.NameNotFoundException) {
            missing()
        } catch (e: SecurityException) {
            deny()
        } catch (e: IllegalArgumentException) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "参数无效或配置不存在。只接受公开资源目录中的小型明文配置。")
        } catch (e: IOException) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "未能读取公开资源。请检查文件格式、512 KiB 上限与安装状态。")
        } catch (e: RuntimeException) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "安装包信息不可用。")
        }
    }
}

internal data class ApkPage(
    val pkg: String, val part: Int, val query: String, val entry: String,
    val offset: Int, val limit: Int, val revision: String, val archive: String, val configsOnly: Boolean
) {
    companion object {
        private val keys = setOf("package", "part", "query", "entry", "offset", "limit", "revision", "archive", "configs_only")
        fun parse(a: JsonObject): ApkPage {
            require(a.keys.all { it in keys })
            fun str(k: String, max: Int): String {
                val v = a[k] ?: return ""
                require(v is JsonPrimitive && v.isString && v.content.length <= max)
                require(v.content.none { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' })
                return v.content
            }
            fun number(k: String, fallback: Int, range: IntRange): Int {
                val v = a[k] ?: return fallback
                require(v is JsonPrimitive && !v.isString)
                return requireNotNull(v.content.toIntOrNull()).also { require(it in range) }
            }
            val pkg = str("package", 255)
            require(isValidPackageName(pkg))
            val part = number("part", 0, 0..Int.MAX_VALUE)
            val offset = number("offset", 0, 0..524288)
            val query = str("query", 256)
            val entry = str("entry", 512)
            val rev = str("revision", 64)
            require(query.isEmpty() || entry.isEmpty())
            val archive = str("archive", 512)
            require((part == 0 && offset == 0 && entry.isEmpty() && archive.isEmpty()) || rev.isNotBlank())
            if (archive.isNotEmpty()) {
                require(ApkResourceReader.isArchive(archive))
                if (query.isNotEmpty()) {
                    val terms = query.split('|')
                    require(terms.size <= 12 && terms.none { it.isEmpty() })
                }
            }
            if (entry.isNotEmpty()) {
                require(if (archive.isEmpty()) ApkResourceReader.isConfig(entry) else ApkResourceReader.isInnerConfig(entry))
            }
            val configsOnly = a["configs_only"]?.let {
                require(archive.isNotEmpty() && entry.isEmpty() && it is JsonPrimitive && !it.isString)
                requireNotNull(it.booleanOrNull)
            } ?: false
            return ApkPage(pkg, part, query, entry, offset, number("limit", 30, 1..60), rev, archive, configsOnly)
        }
    }
}
