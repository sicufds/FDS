package app.fds.plugin

import app.fds.modules.ContentArchive
import app.fds.modules.ModuleKeyPolicy
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 插件写明自己要用什么。写明只是「可以申请」：真正执行时每一步仍按这个插件的信任级别判断，该弹窗的照样弹窗。
 * 没写明的一律用不了。
 */
enum class PluginPermission(val key: String, val label: String, val note: String) {
    FILES("files", "手机文件", "读取、新建、修改和删除手机存储中的文件"),
    APPS("apps", "打开应用", "查看已安装的应用，并打开应用"),
    SCREEN("screen", "屏幕", "看屏幕上的内容（包括连续看），代你点击和输入"),
    MODEL("model", "本地模型", "用你手机中的模型文件识别画面，全在手机上算。需要另外下载「模型运行模块」"),
    TOOLS("tools", "更多能力", "FDS 的其他工具：系统命令、通知、剪贴板、日程、上网搜索、问 AI 等。可能把内容发到任何网站");

    companion object { fun of(key: String) = values().firstOrNull { it.key == key } }
}

/** 插件的说明。sites：允许联网的网站，空 = 不联网。 */
data class PluginManifest(val id: String, val title: String, val summary: String, val version: Int, val permissions: Set<PluginPermission>, val sites: Set<String>) {
    /** 既能看到你的内容，又能联网：有能力把内容传出去，安装时单独提醒。 */
    val canLeak: Boolean get() = PluginPermission.TOOLS in permissions || sites.isNotEmpty() && (PluginPermission.SCREEN in permissions || PluginPermission.FILES in permissions)

    /**
     * 没写明这项能力时返回理由，写给写插件的人看。写明了的能不能真的做，由 FDS-cage 按这个插件的级别判断。
     * 始终不给的只有两类：换成别的智能体的身份去做事，和自己给自己要权限。
     */
    fun refuse(tool: String, args: JsonObject): String? {
        fun need(p: PluginPermission) = if (p in permissions) null else "这个插件没有申请「${p.label}」权限。写插件的人要在「设置」里勾上，再运行。"
        return when {
            tool in OTHERS -> "这项能力会用其他智能体的身份做事，插件不能用。"
            tool in ASKING -> "插件不能自行申请权限。级别由用户在插件页的「信任级别」中调整。"
            tool == "display.own" -> "插件用的是用户的屏幕，不能另开一块。"
            tool == "user.ask" -> null
            tool.startsWith("screen.") || tool == "user.help" -> need(PluginPermission.SCREEN)
            tool == "model.open" -> need(PluginPermission.MODEL)
            tool == "device.apk_resources" || tool == "device.apk_asset" || tool in app.fds.tools.files.AppDataPath.IDS -> need(PluginPermission.APPS) ?: need(PluginPermission.FILES)
            tool == "device.open_app" || tool == "device.list_apps" -> need(PluginPermission.APPS)
            tool.startsWith("fs.") && tool != "fs.share" || tool in FILE_TOOLS || tool in app.fds.tools.game.Game.IDS -> need(PluginPermission.FILES)
            tool == "web.fetch" && PluginPermission.TOOLS !in permissions -> {
                val host = host((args["url"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                when {
                    host == null -> "网址格式不对。"
                    sites.any { host == it || host.endsWith(".$it") } -> null
                    else -> "这个插件没有申请访问 $host。写插件的人要在「设置」的「联网的网站」里加上它，再运行。"
                }
            }
            tool !in app.fds.core.cage.ToolEffects.ids -> "FDS 没有名为 $tool 的工具。可用 await fds.tools(\"词\") 查询。"
            else -> need(PluginPermission.TOOLS)
        }
    }

    companion object {
        const val MAX_CODE = 200_000
        const val MAX_SITES = 20
        /** 派活、约定以后的任务、指挥另一台手机、运行别的插件：后续步骤用的是手机里智能体的身份，不是插件自己的。 */
        private val OTHERS = setOf("agent.spawn", "fds.task", "fds.task_result", "schedule.add", "schedule.remove", "task.later", "workflow", "project", "playbook", "remote.run", "remote.list", "mcp.call") + PluginTool.IDS
        private val ASKING = setOf("perm.request", "trust.request", "workspace.request")
        /** 要和插件的画面、手指配合着用，有自己的写法。 */
        val PAIRED = mapOf("screen.watch" to "watch()", "screen.hold" to "hold()", "screen.touch" to "touch.observe()", "fs.picture_read" to "picture()", "fs.picture_write" to "save()", "fs.dataset_open" to "vision.dataset()", "fs.pack" to "file.zip()", "fs.unpack" to "file.unzip()", "fs.keep" to "file.pick()", "fs.text_read" to "file.text()", "model.open" to "model()")
        private val FILE_TOOLS = setOf("doc.read", "file.inspect", "undo")
        private val SITE = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+")

        private fun host(url: String): String? = try {
            java.net.URL(url).takeIf { it.protocol == "https" || it.protocol == "http" }?.takeIf { it.userInfo == null }?.host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null }

        /** 用户可能写成完整网址，也可能一行写好几个。认不出的返回空。 */
        fun sites(text: String): Set<String>? {
            val l = text.split(Regex("[\\s,，、;；]+")).filter { it.isNotBlank() }.map { w -> (if ("://" in w) host(w) else w.substringBefore('/').lowercase().trimEnd('.')) ?: return null }
            // 纯数字是局域网或本机地址，不给
            return l.toSet().takeIf { it.size <= MAX_SITES && it.all { s -> s.length <= 100 && SITE.matches(s) && !s.substringAfterLast('.').all(Char::isDigit) } }
        }
    }
}

/**
 * 能跑代码的 .fdsmod（schemaVersion 3）。里面固定四个文件：module.json、module.sig、module.pub、main.js。
 * 作者用自己手机里的钥匙签名，编号里带着钥匙的指纹：别人冒充不了作者，也不能用同一个编号发更新。
 * 签名只说明「是谁做的、没被改过」，不说明安全。
 */
internal object PluginPackage {
    const val MAX = 1024 * 1024
    private val FILES = listOf("module.json", "module.sig", "module.pub", "main.js")

    class Opened(val manifest: PluginManifest, val code: String, val author: ModuleKeyPolicy.Key)

    fun json(m: PluginManifest, code: String): ByteArray = JsonObject(linkedMapOf(
        "schemaVersion" to JsonPrimitive(3), "kind" to JsonPrimitive("plugin"), "runtime" to JsonPrimitive("js-1"),
        "id" to JsonPrimitive(m.id), "versionCode" to JsonPrimitive(m.version), "title" to JsonPrimitive(m.title), "summary" to JsonPrimitive(m.summary),
        "permissions" to JsonArray(m.permissions.map { JsonPrimitive(it.key) }), "sites" to JsonArray(m.sites.sorted().map { JsonPrimitive(it) }),
        "sha256" to JsonPrimitive(ContentArchive.digest(code.toByteArray())))).toString().toByteArray()

    fun pack(m: PluginManifest, code: String, author: ModuleKeyPolicy.Key, sign: (ByteArray) -> ByteArray): ByteArray {
        check(m, code)
        val raw = json(m, code)
        return ContentArchive.pack(linkedMapOf("module.json" to raw, "module.sig" to sign(raw), "module.pub" to author.spkiBase64.toByteArray(), "main.js" to code.toByteArray()))
    }

    private fun check(m: PluginManifest, code: String) {
        ContentArchive.text(m.title, 48); ContentArchive.text(m.summary, 240)
        require(m.version > 0) { "版本号不对" }
        require(code.isNotBlank() && code.length <= PluginManifest.MAX_CODE) { "代码是空的或过长" }
        require(m.sites.isEmpty() || PluginManifest.sites(m.sites.joinToString(" ")) == m.sites) { "网站写法不对" }
    }

    /** 是不是能跑代码的插件包。只看里面有没有 main.js，决定交给谁打开，不代表可信。 */
    fun looksLike(bytes: ByteArray): Boolean = try {
        ZipInputStream(bytes.inputStream()).use { z -> generateSequence { z.nextEntry }.take(8).any { it.name == "main.js" } }
    } catch (_: Exception) { false }

    /** 打开并验签。不符合就抛出异常，message 可以直接给用户看。 */
    fun open(bytes: ByteArray): Opened {
        require(bytes.size in 1..MAX) { "文件是空的或过大" }
        val got = HashMap<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                require(e.name in FILES && e.name !in got) { "里面有不认识的文件" }
                got[e.name] = ContentArchive.bounded(z, if (e.name == "main.js") PluginManifest.MAX_CODE * 4 else 65536)
            }
        }
        require(got.size == FILES.size) { "文件不完整" }
        val raw = got.getValue("module.json"); val code = got.getValue("main.js").decodeToString(throwOnInvalidSequence = true)
        val key = try { ModuleKeyPolicy.Key.parse(got.getValue("module.pub").decodeToString()) } catch (_: Exception) { throw IllegalArgumentException("作者的密钥无效") }
        require(key.verifiesPlugin(raw, got.getValue("module.sig"))) { "签名不对，文件可能被改过" }
        val o = Json.parseToJsonElement(raw.decodeToString(throwOnInvalidSequence = true)).jsonObject
        fun s(k: String) = o.getValue(k).jsonPrimitive.also { require(it.isString) { "说明写得不对" } }.content
        require(o.getValue("schemaVersion").jsonPrimitive.int == 3 && s("kind") == "plugin") { "不是插件" }
        require(s("runtime") == "js-1") { "这个插件需要更新版本的 FDS" }
        require(s("sha256") == ContentArchive.digest(got.getValue("main.js"))) { "代码与说明不一致，文件可能被修改过" }
        val m = PluginManifest(s("id"), s("title"), s("summary"), o.getValue("versionCode").jsonPrimitive.int,
            o.getValue("permissions").jsonArray.map { PluginPermission.of(it.jsonPrimitive.content) ?: throw IllegalArgumentException("申请了不认识的权限，可能需要更新 FDS") }.toSet(),
            o.getValue("sites").jsonArray.map { it.jsonPrimitive.content }.toSet())
        check(m, code)
        require(ModuleKeyPolicy.isPhoneId(m.id, key)) { "插件编号与作者密钥不一致" }
        return Opened(m, code, key)
    }
}
