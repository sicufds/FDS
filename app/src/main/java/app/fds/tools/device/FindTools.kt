package app.fds.tools.device

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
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
import java.net.HttpURLConnection
import java.net.URL

private fun strArg(a: JsonObject, k: String): String = ((a[k] as? JsonPrimitive)?.contentOrNull ?: "").trim()

private fun oneStr(max: Int, desc: String) = buildJsonObject {
    put("type", "string"); put("maxLength", max); put("description", desc)
}

private fun fmtSize(n: Long): String = when {
    n < 0 -> "大小未知"
    n >= 1L shl 30 -> String.format("%.2f GB", n / 1073741824.0)
    n >= 1L shl 20 -> String.format("%.1f MB", n / 1048576.0)
    else -> "${n / 1024 + 1} KB"
}

/** app.find: find installed apps by PURPOSE (e.g. "AI助手", "云游戏", "视频剪辑"), not only by name. */
class AppFindTool(context: Context) : Tool {
    private val ctx = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "app.find", version = 1, name = "按用途找应用",
        description = "按用途找手机上已装的应用。purpose 填想做的事，如：AI助手、云游戏、模拟器、视频剪辑、配音、音乐、浏览器、翻译、绘画。" +
            "返回匹配的应用名和包名；想做难的事（写稿、出主意、做图）先用它看看有没有现成的 AI 应用可以借力。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("purpose", oneStr(60, "想做的事或应用类型")) })
            put("required", buildJsonArray { add(JsonPrimitive("purpose")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER, timeoutMs = 8_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject) = "按用途找应用：${strArg(arguments, "purpose")}"

    @Suppress("DEPRECATION")
    override fun execute(arguments: JsonObject): JsonObject {
        val purpose = strArg(arguments, "purpose").lowercase()
        val keys = LinkedHashSet<String>()
        keys.addAll(purpose.split(Regex("[\\s,，、]+")).filter { it.length >= 2 })
        for ((trigger, words) in GROUPS) {
            if (trigger.any { purpose.contains(it) }) keys.addAll(words)
        }
        val pm = ctx.packageManager
        val scoped = app.fds.core.execution.ScopedResourceContext.active()
        fun allowed(pkg: String) = pkg != ctx.packageName && (!scoped ||
            (!app.fds.tools.screen.ScreenPrivacy.isProtected(pkg) &&
                app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg)))
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { allowed(it.activityInfo.packageName) }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { allowed(it.first) }.distinctBy { it.first }
        val hit = apps.filter { (p, l) -> keys.any { l.lowercase().contains(it) || p.lowercase().contains(it) } }
            .sortedBy { it.second }.take(40)
        return buildJsonObject {
            put("purpose", purpose)
            put("found", hit.size)
            put("apps", buildJsonArray {
                for ((p, l) in hit) add(buildJsonObject { put("label", l); put("package", p) })
            })
            if (hit.isEmpty()) put("hint", "手机上没有合适的应用。可以用 store.search 问用户要不要去应用商店找，或用 web.search 先查有什么选择。")
        }
    }

    private companion object {
        val GROUPS = listOf(
            listOf("ai", "助手", "智能", "聊天", "写作", "想办法") to listOf("豆包", "doubao", "chatgpt", "openai", "claude", "anthropic", "通义", "qwen", "kimi", "元宝", "yuanbao", "文心", "ernie", "deepseek", "gemini", "智谱", "清言", "讯飞", "星火", "copilot", "perplexity", "grok", "dola"),
            listOf("云游戏", "游戏", "玩电脑", "电脑游戏") to listOf("steam", "moonlight", "sunshine", "parsec", "gamestream", "xbox", "geforce", "nvidia", "云游戏", "cloud", "网易云游戏", "腾讯start", "start", "remote", "远程", "rainbow", "chiaki"),
            listOf("模拟器", "emulator") to listOf("模拟器", "emulator", "retroarch", "ppsspp", "dolphin", "winlator", "exagear", "box64"),
            listOf("视频", "剪辑", "宣传片", "短视频") to listOf("剪映", "capcut", "vn", "快影", "kinemaster", "inshot", "vita", "必剪", "剪辑", "video", "视频"),
            listOf("配音", "语音", "朗读", "tts") to listOf("配音", "语音", "tts", "朗读", "讯飞", "剪映", "capcut"),
            listOf("音乐", "bgm", "配乐") to listOf("音乐", "music", "网易云", "qq音乐", "酷狗", "spotify", "suno"),
            listOf("绘画", "画图", "生图", "海报", "设计") to listOf("美图", "canva", "可画", "即梦", "midjourney", "醒图", "稿定", "画", "design"),
            listOf("浏览器", "上网", "网页") to listOf("浏览器", "browser", "chrome", "firefox", "edge", "via", "quark", "夸克", "uc", "brave"),
            listOf("翻译") to listOf("翻译", "translate", "deepl", "有道", "youdao"),
            listOf("文档", "笔记", "办公") to listOf("wps", "word", "office", "notion", "笔记", "文档", "obsidian"),
            listOf("下载", "文件") to listOf("下载", "download", "文件", "files", "adm", "idm")
        )
    }
}

/** store.search: opens an app store's search page for a keyword. Always asks the user first. */
class StoreSearchTool(context: Context) : Tool {
    private val ctx = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "store.search", version = 1, name = "去应用商店搜索",
        description = "打开手机应用商店搜索某个关键词（找不到合适的应用时用）。每次都会先征得用户同意。只负责搜索，" +
            "最后的「安装」必须由用户自己点，你不要点。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("keyword", oneStr(60, "搜索词，如 云游戏、PC 模拟器")) })
            put("required", buildJsonArray { add(JsonPrimitive("keyword")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 8_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "打开应用商店，搜索「${strArg(arguments, "keyword")}」（安装要你自己点）"

    override fun execute(arguments: JsonObject): JsonObject {
        val kw = strArg(arguments, "keyword")
        if (kw.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "keyword 不能为空")
        val enc = Uri.encode(kw)
        val tries = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=$enc&c=apps"))
        )
        for (i in tries) {
            try {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return buildJsonObject { put("opened", true); put("keyword", kw); put("note", "已打开商店搜索页；安装由用户自己点。") }
            } catch (_: Exception) {
            }
        }
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "没有可用的应用商店，可改用 web.search 找官网并问用户是否下载")
    }
}

/** web.download: downloads an https file to Download/FDS. Always asks, and tells the size. No size limit. */
class WebDownloadTool(context: Context) : Tool {
    private val ctx = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "web.download", version = 1, name = "下载文件",
        description = "把 https 链接的文件下载到手机「下载/FDS」文件夹。每次都会先告诉用户文件大小并征得同意，不限大小，由用户决定。" +
            "下载 APK 后你不能代替用户安装，让用户自己点开安装。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("url", oneStr(1000, "https 下载链接"))
                put("filename", oneStr(120, "保存的文件名（可选）"))
            })
            put("required", buildJsonArray { add(JsonPrimitive("url")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH, requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS, timeoutMs = 3_600_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val u = strArg(arguments, "url")
        val host = try { Uri.parse(u).host ?: u } catch (_: Exception) { u }
        return "从 $host 下载文件，保存到「下载/FDS」"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val u = strArg(arguments, "url")
        if (!u.startsWith("https://")) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "只支持 https 链接")
        var name = strArg(arguments, "filename").ifEmpty { Uri.parse(u).lastPathSegment ?: "download.bin" }
        name = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "download.bin" }
        val c = try {
            WebHop.open(URL(u)) { it.connectTimeout = 15000; it.readTimeout = 30000 }
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "连接失败：${e.message}")
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FDS")
        }
        val resolver = ctx.contentResolver
        val dest = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法创建下载文件")
        var total = 0L
        try {
            if (c.responseCode !in 200..299) throw ToolException(ErrorCodes.EXECUTION_FAILED, "服务器返回 ${c.responseCode}")
            c.inputStream.use { inp ->
                resolver.openOutputStream(dest)!!.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已取消")
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); total += n
                    }
                }
            }
        } catch (e: Exception) {
            try { resolver.delete(dest, null, null) } catch (_: Exception) {}
            if (e is ToolException) throw e
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "下载失败：${e.message}")
        } finally {
            c.disconnect()
        }
        return buildJsonObject {
            put("saved", true); put("filename", name); put("size", fmtSize(total))
            put("folder", "下载/FDS")
            if (name.endsWith(".apk", true)) put("note", "这是安装包，请让用户自己打开并点「安装」，你不要替他点。")
        }
    }
}
