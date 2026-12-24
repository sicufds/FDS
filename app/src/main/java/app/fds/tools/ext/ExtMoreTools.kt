package app.fds.tools.ext

import android.content.Context
import android.util.Base64
import app.fds.core.ai.KeyVault
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 1.9.6 外接能力：生图、识别物体。和看图一样，钥匙在 KeyVault，AI 拿不到。 */
object ExtMore {
    const val SLOT_GEN = "ext_gen"
    const val GEN_URL = "ext_gen_url"
    const val GEN_MODEL = "ext_gen_model"
    const val SLOT_DET = "ext_det"
    const val DET_URL = "ext_det_url"

    val GEN_PRESETS = listOf(
        ExtModels.Preset("doubao", "豆包·Seedream", "https://ark.cn-beijing.volces.com/api/v3", "doubao-seedream-3-0-t2i-250415", "火山方舟申请钥匙；中文描述效果好"),
        ExtModels.Preset("silicon", "硅基流动", "https://api.siliconflow.cn/v1", "Kwai-Kolors/Kolors", "国内直连，有免费额度"),
        ExtModels.Preset("openai", "OpenAI", "https://api.openai.com/v1", "gpt-image-1", "海外"),
        ExtModels.Preset("custom", "其他（自己填）", "", "", "OpenAI 兼容的 /images/generations 接口")
    )

    fun genReady(ctx: Context, v: KeyVault): Boolean {
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        return v.hasKey(SLOT_GEN) && !p.getString(GEN_URL, "").isNullOrBlank() && !p.getString(GEN_MODEL, "").isNullOrBlank()
    }

    fun detReady(ctx: Context): Boolean =
        !ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString(DET_URL, "").isNullOrBlank()

    /** 纯逻辑：生图请求体（gpt-image 系列不接受 response_format）。 */
    fun genBody(model: String, prompt: String, size: String): String = buildJsonObject {
        put("model", model); put("prompt", prompt); put("n", 1); put("size", size)
        if (!model.startsWith("gpt-image")) put("response_format", "b64_json")
    }.toString()

    /** 纯逻辑：从回复里取 (b64, url) 或报错。 */
    fun genParse(raw: String): Triple<String?, String?, String?> {
        val j = try { Json.parseToJsonElement(raw) as? JsonObject } catch (e: Exception) { null }
            ?: return Triple(null, null, "生图服务返回读不懂：" + raw.take(160))
        val first = ((j["data"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?: ((j["images"] as? JsonArray)?.firstOrNull() as? JsonObject)
        val b64 = (first?.get("b64_json") as? JsonPrimitive)?.contentOrNull
        val url = (first?.get("url") as? JsonPrimitive)?.contentOrNull
        if (b64 != null || url != null) return Triple(b64, url, null)
        val err = ((j["error"] as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull ?: (j["message"] as? JsonPrimitive)?.contentOrNull
        return Triple(null, null, "生图失败：" + (err ?: raw.take(160)))
    }

    /** 只允许这几种尺寸，别的换成最接近的方图。 */
    fun size(s: String): String = if (Regex("\\d{3,4}x\\d{3,4}").matches(s.trim())) s.trim() else "1024x1024"

    fun post(url: String, key: String?, body: String, timeout: Int = 120_000): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 20_000; c.readTimeout = timeout; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        if (!key.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer $key")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val raw = (if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)).bufferedReader().use { it.readText() }
        return code to raw
    }
}

private fun eArg(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
private fun eStr() = buildJsonObject { put("type", "string") }

class ImageGenTool(private val context: Context, private val vault: KeyVault) : Tool {
    override val descriptor = ToolDescriptor(
        id = "image.gen", version = 1, name = "生图",
        description = "按描述画一张新图，存到工作区 files/gen/。接了生图模型就用它；没接就自动用网页版 AI（默认 ChatGPT 网页版）画并把图取回来——用户说“用网页版画”就是调它。" +
            "prompt 写清楚主体、风格、配色、视角；" +
            "size 如 1024x1024；name 是保存的文件名。会花用户的钱，每次先问用户。画完有 vision.look 就用它看一眼。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("prompt", eStr()); put("size", eStr()); put("name", eStr()) })
            put("required", buildJsonArray { add("prompt") })
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 180_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "用生图模型画一张图（会用到你的生图额度）：" + eArg(arguments, "prompt").take(100)

    override fun execute(arguments: JsonObject): JsonObject {
        val prompt = eArg(arguments, "prompt").ifEmpty { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "prompt 不能为空") }
        if (!ExtMore.genReady(context, vault)) return viaWeb(prompt, eArg(arguments, "name"))
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val base = p.getString(ExtMore.GEN_URL, "").orEmpty().trim().trimEnd('/')
        val url = if (base.endsWith("/images/generations")) base else "$base/images/generations"
        val (code, raw) = try { ExtMore.post(url, vault.load(ExtMore.SLOT_GEN), ExtMore.genBody(p.getString(ExtMore.GEN_MODEL, "").orEmpty(), prompt, ExtMore.size(eArg(arguments, "size")))) }
            catch (e: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "连不上生图服务：" + (e.message ?: "").take(120)) }
        val (b64, link, err) = ExtMore.genParse(raw)
        if (err != null) throw ToolException(ErrorCodes.EXECUTION_FAILED, (if (code == 401 || code == 403) "钥匙不对或没开通。" else "") + err)
        val bytes = if (b64 != null) Base64.decode(b64, Base64.DEFAULT) else try {
            (URL(link).openConnection() as HttpURLConnection).run { connectTimeout = 20_000; readTimeout = 60_000; inputStream.use { it.readBytes() } }
        } catch (e: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "图画好了但下载失败：" + (e.message ?: "").take(100)) }
        val name = app.fds.tools.files.DataFiles.safeName(eArg(arguments, "name").ifEmpty { "gen_" + System.currentTimeMillis() % 100000 + ".png" })
        val dir = File(CodeWorkspace.root(context), "files/gen").also { it.mkdirs() }
        val out = File(dir, if (name.contains('.')) name else "$name.png")
        out.writeBytes(bytes)
        return buildJsonObject { put("saved", "files/gen/" + out.name); put("bytes", out.length()) }
    }

    /**
     * 1.9.38：没接生图模型时，用网页版 AI 画（默认 ChatGPT，可在设置里换），把画好的图取回工作区。
     * 取图是通用做法（找页面里新出现的大图），豆包、Gemini、元宝等会画图的网站也能用。
     */
    private fun viaWeb(prompt: String, name: String): JsonObject {
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val site = p.getString("web_gen_site", null) ?: "chatgpt"
        val ses = app.fds.webai.WebAiManager.session(context, site)
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "没接生图模型，也找不到网页版「$site」的配置")
        val dir = File(CodeWorkspace.root(context), "files/gen").also { it.mkdirs() }
        val ask = "请直接画一张图（只要图，不用解释）：" + prompt
        val (r, files) = ses.askForImages(ask, dir)
        if (files.isEmpty()) {
            val why = when (r.status) {
                "NEED_LOGIN" -> "网页版还没登录，已展开网页，请用户登录后重试"
                "NEED_HUMAN" -> "网站要人工验证，已展开网页"
                "LIMIT" -> "网站的画图额度用完了：" + r.detail.take(80)
                else -> "网页里没等到画好的图（" + r.status + "：" + (r.detail.ifEmpty { r.text }).take(80) + "）"
            }
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "用网页版 $site 画图没成：$why")
        }
        val base = app.fds.tools.files.DataFiles.safeName(name.ifEmpty { "gen_" + System.currentTimeMillis() % 100000 }).substringBeforeLast('.')
        val saved = files.mapIndexed { i, f ->
            val t = File(dir, base + (if (i == 0) "" else "_$i") + ".png")
            if (t.exists()) t.delete(); f.renameTo(t); "files/gen/" + t.name
        }
        return buildJsonObject {
            put("saved", saved.first())
            put("all", kotlinx.serialization.json.JsonArray(saved.map { kotlinx.serialization.json.JsonPrimitive(it) }))
            put("via", "网页版 $site")
        }
    }
}

/**
 * 1.9.47 请教网页版 AI：在后台的网页窗里（不碰用户屏幕、不打开别的应用）问 ChatGPT/DeepSeek 等一个问题，把回答取回来。
 * 用来“找第二意见”：方案、设计、查错。用的是用户自己登录的网页账号，每次都问用户。
 */
class WebAskTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "web.ask_ai", version = 1, name = "请教网页版 AI",
        description = "把一个问题发给用户已登录的网页版 AI（site 默认 chatgpt，也可以 deepseek、kimi 等），在后台网页里问，不碰屏幕，取回它的文字回答。" +
            "适合找第二意见：方案评审、查错、问你不确定的知识。question 写清楚背景，不要带用户隐私；new_chat=false 可以接着上一次的对话问。" +
            "每次回答都带 chat（这个对话的网址）；下次把它原样传回 chat 参数，就一定在同一个对话里接着问（只接受同一网站的网址）。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("question", eStr()); put("site", eStr())
                put("new_chat", buildJsonObject { put("type", "boolean") })
                put("wait", buildJsonObject { put("type", "boolean") })
                put("chat", eStr())
            })
            put("required", buildJsonArray { add("question") })
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS, timeoutMs = 200_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String =
        "去网页版 " + eArg(arguments, "site").ifEmpty { "chatgpt" } + " 问一句（用你登录的账号，在后台网页里，不碰屏幕）：" + eArg(arguments, "question").take(120)

    override fun execute(arguments: JsonObject): JsonObject {
        val q = eArg(arguments, "question").ifEmpty { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "question 不能为空") }
        val site = eArg(arguments, "site").ifEmpty { "chatgpt" }.lowercase()
        val ses = app.fds.webai.WebAiManager.session(context, site)
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有「$site」网页版的配置；可用的：" + app.fds.webai.WebAiManager.sites(context).joinToString("、") { it.config.id })
        val chat = eArg(arguments, "chat").ifEmpty { null }
        if (chat != null && !ses.allowedChat(chat)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "chat 只能是「$site」自己网站的对话网址")
        val newChat = chat == null && ((arguments["new_chat"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true)
        // 1.9.49：网页版回答常常要一两分钟，远程调用会等超时。wait=false 时先放到后台问，立刻返回任务号，之后用 web.ask_result 取
        val wait = (arguments["wait"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true
        if (!wait) {
            val id = "ask" + (System.currentTimeMillis() % 1_000_000)
            WebAskJobs.jobs[id] = buildJsonObject { put("status", "asking"); put("site", site) }
            // 换了线程也要记得是谁在问
            val who = app.fds.CageRuntime.caller()
            Thread { app.fds.CageRuntime.calledBy(who?.subject.orEmpty(), who?.holder) {
                WebAskJobs.jobs[id] = try {
                    val j = toJson(site, echoGuard(q, ses.ask(q.take(8000), newChat, 1_200_000, chat = chat)  /* 1.9.185：后台提问等到 20 分钟，深度思考的模型常要想好几分钟 */))
                    JsonObject(j + ("chat" to JsonPrimitive(ses.lastChat ?: "")))
                }
                    catch (e: Throwable) { buildJsonObject { put("status", "error"); put("detail", (e.message ?: "").take(3000)) } }
            } }.start()
            return buildJsonObject { put("job", id); put("status", "asking"); put("next", "过一两分钟用 web.ask_result {job:\"$id\"} 取回答") }
        }
        val r = echoGuard(q, ses.ask(q.take(8000), newChat, 150_000, chat = chat))
        return when (r.status) {
            "OK" -> buildJsonObject { put("site", site); put("answer", r.text.take(6000)); put("chat", ses.lastChat ?: "") }
            "NEED_LOGIN" -> throw ToolException(ErrorCodes.EXECUTION_FAILED, "网页版 $site 没登录，已展开网页让用户登录")
            "LIMIT" -> throw ToolException(ErrorCodes.EXECUTION_FAILED, "网页版 $site 额度用完或太频繁：" + r.detail.take(80))
            else -> if (r.text.isNotBlank()) buildJsonObject { put("site", site); put("answer", r.text.take(6000)); put("note", "回答可能没写完：" + r.detail.take(80)) }
                else throw ToolException(ErrorCodes.EXECUTION_FAILED, "没问到（" + r.status + "）：" + r.detail.take(120))
        }
    }
}

/**
 * 1.9.100：网页改版后，可能把「我们发出去的问题」当成回答取回来。这种不算回答，如实报错，不能让 AI 拿自己的问题当第二意见。
 */
internal fun isEcho(question: String, answer: String): Boolean {
    fun norm(s: String) = s.filter { !it.isWhitespace() }
    val a = norm(answer); val q = norm(question)
    if (a.isEmpty() || q.length < 20) return false
    return a == q || (a.length >= 40 && (q.startsWith(a.take(minOf(a.length, 200))) || a.startsWith(q.take(200))))
}

private fun echoGuard(q: String, r: app.fds.webai.WebReply): app.fds.webai.WebReply =
    if (r.text.isNotBlank() && isEcho(q, r.text)) app.fds.webai.WebReply("ECHO", "", "取回来的是问题本身，不是回答：这个网页版可能改版了，换一家问（如 deepseek）") else r

private fun toJson(site: String, r: app.fds.webai.WebReply): JsonObject = buildJsonObject {
    put("status", if (r.status == "OK") "done" else r.status.lowercase()); put("site", site)
    if (r.text.isNotBlank()) put("answer", r.text.take(6000))
    if (r.detail.isNotBlank()) put("detail", r.detail.take(3000))
}

object WebAskJobs { val jobs = java.util.concurrent.ConcurrentHashMap<String, JsonObject>() }

/** 取后台提问的结果（只读，不弹窗）。 */
class WebAskResultTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "web.ask_result", version = 1, name = "取网页 AI 的回答",
        description = "取 web.ask_ai(wait=false) 放到后台的提问结果。status=asking 表示还在等，过一会儿再取；done 时 answer 就是回答。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("job", eStr()) })
            put("required", buildJsonArray { add("job") })
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )
    override fun describeAction(arguments: JsonObject): String = "取网页 AI 的回答"
    override fun execute(arguments: JsonObject): JsonObject =
        WebAskJobs.jobs[eArg(arguments, "job")] ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个任务号（FDS 重启后会清空）")
}

class DetectTool(private val context: Context, private val vault: KeyVault) : Tool {
    override val descriptor = ToolDescriptor(
        id = "vision.detect", version = 1, name = "识别物体",
        description = "找出图里有哪些东西、各在什么位置（返回物体名和框）。用户接了自己的识别服务（如 YOLO）就用它，没接就用看图模型估一个。" +
            "path：工作区 files/… 或手机路径；target：想找什么（可空）。图会发给外部服务，先问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("path", eStr()); put("target", eStr()) })
            put("required", buildJsonArray { add("path") })
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 120_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "把图片 " + eArg(arguments, "path").substringAfterLast('/') + " 发去识别物体" +
        eArg(arguments, "target").let { if (it.isEmpty()) "" else "（找：$it）" }

    override fun execute(arguments: JsonObject): JsonObject {
        val path = eArg(arguments, "path")
        val target = eArg(arguments, "target")
        val f = if (path.startsWith("files/")) CodeWorkspace.resolve(context, path) else app.fds.tools.files.FsGuard.resolve(context, path)
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "图片不存在：$path")
        if (ExtMore.detReady(context)) {
            val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            val body = buildJsonObject { put("image", ExtModels.jpegBase64(f, 1280)); put("target", target) }.toString()
            val (code, raw) = try { ExtMore.post(p.getString(ExtMore.DET_URL, "").orEmpty(), vault.load(ExtMore.SLOT_DET), body, 60_000) }
                catch (e: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "连不上识别服务：" + (e.message ?: "").take(120)) }
            if (code !in 200..299) throw ToolException(ErrorCodes.EXECUTION_FAILED, "识别服务报错（$code）：" + raw.take(200))
            return buildJsonObject { put("by", "你的识别服务"); put("result", raw.take(4000)) }
        }
        if (!ExtModels.usable(context, vault)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "还没接识别服务或看图模型（「我的」→ 当前模型 → 看图、画图、识别物体）")
        val q = "找出图里" + (if (target.isEmpty()) "所有明显的物体" else "的「$target」") +
            "。只用 JSON 回答：{\"objects\":[{\"name\":\"名字\",\"box\":[左,上,右,下]}]}，box 用 0~1 的比例坐标（左上角是 0,0）。不确定的不要写。"
        val ans = try { ExtModels.ask(context, vault, q, f) } catch (e: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "连不上看图模型：" + (e.message ?: "").take(120)) }
        return buildJsonObject { put("by", "看图模型（估计值，没有 YOLO 准）"); put("result", ans.take(4000)) }
    }
}
