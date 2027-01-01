package app.fds.tools.ext

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import app.fds.core.ai.KeyVault
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 1.9.0「外接能力」：用户自己接的外部模型。第一个是“看图”（任何 OpenAI 兼容格式的看图模型）。
 * 钥匙存在 KeyVault 里，AI 拿不到；每次把图发出去都要用户点允许（可选本次任务不再问）。
 */
object ExtModels {
    const val SLOT_VISION = "ext_vision"
    const val K_URL = "ext_vision_url"
    const val K_MODEL = "ext_vision_model"

    class Preset(val id: String, val name: String, val url: String, val model: String, val note: String)

    val PRESETS = listOf(
        Preset("qwen", "通义千问·看图", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-vl-max", "国内直连，便宜。密钥在阿里云百炼控制台申请"),
        Preset("doubao", "豆包·看图", "https://ark.cn-beijing.volces.com/api/v3", "doubao-1.5-vision-pro-32k", "火山方舟控制台申请；模型名按控制台中的填"),
        Preset("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "海外"),
        Preset("custom", "其他（自行填写）", "", "", "任何 OpenAI 兼容格式、支持图片的模型")
    )

    fun chatUrl(base: String): String {
        val b = base.trim().trimEnd('/')
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    /** 纯逻辑：拼请求体。 */
    fun body(model: String, question: String, jpegBase64: String): String = buildJsonObject {
        put("model", model)
        put("max_tokens", 1200)
        putJsonArray("messages") {
            addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    addJsonObject { put("type", "text"); put("text", question) }
                    addJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$jpegBase64") }
                    }
                }
            }
        }
    }.toString()

    /** 纯逻辑：从回复里取文字；拿不到就把报错说清楚。 */
    fun answer(raw: String): String {
        val j = try { Json.parseToJsonElement(raw) as? JsonObject } catch (e: Exception) { null }
            ?: return "看图模型返回的内容读不懂：" + raw.take(200)
        val c = ((j["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
        val content = c?.get("content")
        val text = when (content) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
            else -> null
        }
        if (!text.isNullOrBlank()) return text
        // 1.9.37：deepseek-flash 有时只给思考过程、正文为空（字数用在思考上了），这时用思考里最后的结论，别当成报错
        val rc = (c?.get("reasoning_content") as? JsonPrimitive)?.contentOrNull
        if (!rc.isNullOrBlank()) return "（看图模型只给了思考过程，以下是它的结论部分）" + rc.takeLast(600)
        val err = (j["error"] as? JsonObject)?.get("message") as? JsonPrimitive
        return "看图模型报错：" + (err?.contentOrNull ?: raw.take(200))
    }

    fun configured(ctx: Context, vault: KeyVault): Boolean {
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        return vault.hasKey(SLOT_VISION) && !p.getString(K_URL, "").isNullOrBlank() && !p.getString(K_MODEL, "").isNullOrBlank()
    }

    /**
     * 1.9.22：DeepSeek 的 deepseek-flash 官方已经支持看图（同一个接口、同一把钥匙）。
     * 没单独接看图模型、但填了 DeepSeek 钥匙时，就用它来看。
     */
    const val DS_URL = "https://api.deepseek.com"
    const val DS_VISION_MODEL = "deepseek-flash"

    fun deepseekKey(vault: KeyVault): String? = try { vault.load(app.fds.core.ai.Providers.slot("deepseek"))?.takeIf { it.isNotBlank() } } catch (e: Throwable) { null }

    fun usable(ctx: Context, vault: KeyVault): Boolean = configured(ctx, vault) || deepseekKey(vault) != null

    /** 图缩到最长边 maxSide 以内，转 JPEG 再 base64。 */
    fun jpegBase64(f: File, maxSide: Int = 1280): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这不是能打开的图片")
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
        val bmp0 = app.fds.Upright.decode(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "图片无法读取")
        val k = maxSide.toFloat() / maxOf(bmp0.width, bmp0.height)
        val bmp = if (k < 1f) Bitmap.createScaledBitmap(bmp0, (bmp0.width * k).toInt().coerceAtLeast(1), (bmp0.height * k).toInt().coerceAtLeast(1), true) else bmp0
        // 透明底变白底（JPEG 没有透明，否则会变黑）
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(out)
        cv.drawColor(android.graphics.Color.WHITE)
        cv.drawBitmap(bmp, 0f, 0f, null)
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 85, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    fun ask(ctx: Context, vault: KeyVault, question: String, f: File, urlOverride: String? = null, modelOverride: String? = null, keyOverride: String? = null): String {
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val useDs = urlOverride == null && !configured(ctx, vault)
        val url = urlOverride ?: if (useDs) DS_URL else p.getString(K_URL, "").orEmpty()
        val model = modelOverride ?: if (useDs) DS_VISION_MODEL else p.getString(K_MODEL, "").orEmpty()
        val key = keyOverride ?: (if (useDs) deepseekKey(vault) else vault.load(SLOT_VISION)) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "未接入看图模型")
        val c = URL(chatUrl(url)).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20_000
        c.readTimeout = 90_000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer $key")
        c.outputStream.use { it.write(body(model, question, jpegBase64(f)).toByteArray()) }
        val code = c.responseCode
        val raw = (if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)).bufferedReader().use { it.readText() }
        if (code == 401 || code == 403) return "看图模型拒绝请求（密钥错误或未开通）：" + answer(raw)
        return answer(raw)
    }
}

class VisionLookTool(private val context: Context, private val vault: KeyVault) : Tool {
    override val descriptor = ToolDescriptor(
        id = "vision.look", version = 1, name = "看图",
        description = "把一张图片交给用户接的看图模型，让它回答你的问题（你自己看不到图时用它）。" +
            "path：工作区中的 files/…，或手机存储路径。question 写具体：比如“这是游戏建筑贴图，哪些元素重叠、布局乱、大小不协调？逐条列出位置”。" +
            "做完图先用它检查、按意见改，最多 3 轮再交给用户。图会发给外部服务，每次先问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("question", buildJsonObject { put("type", "string"); put("maxLength", 800) })
            })
            put("required", buildJsonArray { add("path"); add("question") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 120_000, readOnly = true
    )

    private fun arg(a: JsonObject, k: String) = ((a[k] as? JsonPrimitive)?.contentOrNull ?: "").trim()

    override fun describeAction(arguments: JsonObject): String {
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val host = if (!ExtModels.configured(context, vault)) "DeepSeek" else try { URL(p.getString(ExtModels.K_URL, "")).host } catch (e: Exception) { "外部服务" }
        return "把图片 " + arg(arguments, "path").substringAfterLast('/') + " 发给看图模型（" + host + "），问：" + arg(arguments, "question").take(80)
    }

    override fun execute(arguments: JsonObject): JsonObject {
        if (!ExtModels.usable(context, vault)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "用户未接入看图模型（「本机 → AI 模型与接入 → 看图、画图、识别物体」），也没填 DeepSeek 密钥")
        val path = arg(arguments, "path")
        val q = arg(arguments, "question").ifEmpty { "详细描述这张图" }
        val f = if (path.startsWith("files/")) app.fds.tools.device.CodeWorkspace.resolve(context, path)
            else app.fds.tools.files.FsGuard.resolve(context, path)
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "图片不存在：$path")
        val text = try { ExtModels.ask(context, vault, q, f) } catch (e: ToolException) { throw e } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法连接看图模型：" + (e.message ?: e.javaClass.simpleName).take(150))
        }
        if (text.startsWith("看图模型报错") || text.startsWith("看图模型拒绝") || text.startsWith("看图模型返回的内容读不懂"))
            throw ToolException(ErrorCodes.EXECUTION_FAILED, text)
        return buildJsonObject { put("answer", text.take(4000)) }
    }
}
