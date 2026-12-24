package app.fds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max

/**
 * 形象工坊：用户给几张角色参考图（三视图/多视角），云端图像模型逐个画出各状态的图，存进 LumiImages，悬浮助手就会用上。
 * 参考图和结果只存在手机里；生成时参考图会发给用户自己选的云端服务（用用户自己的 Key）。
 */
object PetStudio {
    class Pose(val key: String, val label: String, val desc: String)

    /** 第一个（idle）先画，之后每张都把它当作"定妆照"一起发给模型，保证长得一致。 */
    val POSES = listOf(
        Pose("idle", "待机", "standing calmly, relaxed, a slight friendly smile, looking at the viewer"),
        Pose("thinking", "思考", "thinking, one hand on chin, eyes looking up and aside"),
        Pose("working", "工作", "busy and focused, both hands working on a small glowing screen"),
        Pose("done", "完成", "task finished, happy, giving a thumbs-up with a proud smile"),
        Pose("error", "出错", "flustered, wide eyes, a sweat drop, hands raised in panic"),
        Pose("sleep", "休眠", "sleeping, eyes closed, head tilted, small Zzz marks"),
        Pose("listening", "倾听", "listening carefully, leaning forward, one hand cupped behind the ear"),
        Pose("welcome", "欢迎", "waving hello with a warm smile"),
        Pose("happy", "开心", "very happy, big joyful smile, eyes bright"),
        Pose("sad", "难过", "sad, teary eyes, head lowered"),
        Pose("angry", "生气", "angry, puffed cheeks, frowning, arms crossed"),
        Pose("surprised", "惊讶", "surprised, eyes wide, mouth open"),
        Pose("curious", "好奇", "curious, head tilted, one finger raised, interested look"),
        Pose("shy", "害羞", "shy, blushing, looking away, fingertips pressed together"),
        Pose("worried", "担心", "worried, anxious eyebrows, hands clasped in front"),
        Pose("confused", "疑惑", "confused, head tilted, a question mark floating beside the head")
    )

    const val REQUIREMENTS =
        "参考图要求：\n" +
            "• 1～4 张，同一个角色：正面必须有；侧面、背面更好（三视图最理想）。\n" +
            "• 角色完整、清楚，背景尽量干净；不要文字和水印。\n" +
            "• 每张图的角色长相、服装、配色要一致。\n" +
            "• 画风决定结果：动漫、插画风最稳；真人照片可能被服务商拒绝。\n" +
            "• 只用你自己有权使用的角色图。"

    var running by mutableStateOf(false)
    var progress by mutableStateOf("")
    private var cancelled = false

    private fun refDir(c: Context) = File(c.filesDir, "pet_refs")
    private fun refFiles(c: Context): List<File> =
        (refDir(c).listFiles() ?: emptyArray()).filter { it.name.endsWith(".png") }.sortedBy { it.name }

    fun refCount(c: Context): Int = refFiles(c).size

    fun clearRefs(c: Context) { refDir(c).listFiles()?.forEach { it.delete() } }

    /** 保存用户选的参考图（最多 4 张，长边缩到 1024）。返回成功保存的张数。 */
    fun setRefs(c: Context, uris: List<Uri>): Int {
        clearRefs(c)
        refDir(c).mkdirs()
        var n = 0
        for (uri in uris) {
            if (n >= 4) break
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) continue
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / sample > 1400) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: continue
                val small = shrink(bmp, 1024)
                File(refDir(c), "ref_$n.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
                n++
            } catch (e: Throwable) {
            }
        }
        return n
    }

    fun cancel() { cancelled = true }

    class PetError(msg: String) : Exception(msg)

    /** 后台逐张生成。每张存好就立刻可用；中途出错会停下并保留已画好的。 */
    fun start(context: Context, service: String, key: String, onDone: () -> Unit) {
        if (running) return
        val app = context.applicationContext
        running = true
        cancelled = false
        progress = "准备中…"
        Thread {
            var made = 0
            var note = ""
            try {
                val refs = refFiles(app).map { it.readBytes() }
                if (refs.isEmpty()) throw PetError("还没有参考图，先点“选参考图”")
                var anchor: ByteArray? = null
                for ((i, pose) in POSES.withIndex()) {
                    if (cancelled) { note = "已取消"; break }
                    progress = "正在画 ${i + 1}/${POSES.size}：${pose.label}（每张约 20～60 秒，别关 FDS）"
                    val input = refs + listOfNotNull(anchor)
                    var bmp: Bitmap? = null
                    var last: PetError? = null
                    for (attempt in 1..2) {
                        try { bmp = draw(service, key, prompt(pose, anchor != null), input); break }
                        catch (e: PetError) { last = e }
                    }
                    if (bmp == null) throw last ?: PetError("没有画出来")
                    val finalBmp = shrink(bmp, 720)
                    LumiImages.save(app, pose.key, finalBmp)
                    made++
                    if (pose.key == "idle") {
                        val out = ByteArrayOutputStream()
                        finalBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                        anchor = out.toByteArray()
                    }
                }
                if (note.isEmpty()) note = "全部画完了"
            } catch (e: PetError) {
                note = "停在第 ${made + 1} 张：${e.message}"
            } catch (e: Throwable) {
                note = "停在第 ${made + 1} 张：${e.message ?: e.javaClass.simpleName}"
            }
            progress = "$note（已生成 $made 张）" + if (made > 0) "，悬浮助手已刷新" else ""
            running = false
            if (made > 0) try { onDone() } catch (e: Throwable) { }
        }.start()
    }

    private fun prompt(p: Pose, hasAnchor: Boolean): String =
        "The attached reference images show ONE character (character sheet / multiple views)." +
            (if (hasAnchor) " The last image is the approved look of this character; match it exactly." else "") +
            " Draw this same character: " + p.desc + ". " +
            "Keep the face, hair, outfit, colors and art style identical to the references. " +
            "A single character, centered, full body or three-quarter body, clean cut-out look on a plain solid white background. " +
            "No text, no watermark, no border, no extra characters or objects."

    private fun draw(service: String, key: String, prompt: String, images: List<ByteArray>): Bitmap {
        val ref = images.takeLast(5)
        return if (service == "gemini") drawGemini(key, prompt, ref) else drawOpenAi(key, prompt, ref)
    }

    private fun drawOpenAi(key: String, prompt: String, images: List<ByteArray>): Bitmap {
        val boundary = "----fds" + System.currentTimeMillis()
        val body = ByteArrayOutputStream()
        fun field(n: String, v: String) {
            body.write(("--$boundary\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n").toByteArray())
        }
        field("model", "gpt-image-1")
        field("prompt", prompt)
        field("size", "1024x1024")
        field("quality", "medium")
        field("background", "transparent")
        field("output_format", "png")
        images.forEachIndexed { i, b ->
            body.write(("--$boundary\r\nContent-Disposition: form-data; name=\"image[]\"; filename=\"ref$i.png\"\r\nContent-Type: image/png\r\n\r\n").toByteArray())
            body.write(b)
            body.write("\r\n".toByteArray())
        }
        body.write("--$boundary--\r\n".toByteArray())
        val json = post("https://api.openai.com/v1/images/edits", "multipart/form-data; boundary=$boundary",
            mapOf("Authorization" to "Bearer $key"), body.toByteArray())
        val b64 = JSONObject(json).optJSONArray("data")?.optJSONObject(0)?.optString("b64_json", "") ?: ""
        if (b64.isEmpty()) throw PetError("服务商没有返回图片")
        return decode(b64, false)
    }

    private fun drawGemini(key: String, prompt: String, images: List<ByteArray>): Bitmap {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        for (b in images) {
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/png")
                .put("data", Base64.encodeToString(b, Base64.NO_WRAP))))
        }
        val req = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
        val json = post("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent",
            "application/json", mapOf("x-goog-api-key" to key), req.toString().toByteArray())
        val cands = JSONObject(json).optJSONArray("candidates")
        val ps = cands?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        if (ps != null) {
            for (i in 0 until ps.length()) {
                val o = ps.optJSONObject(i) ?: continue
                val d = o.optJSONObject("inlineData") ?: o.optJSONObject("inline_data") ?: continue
                val data = d.optString("data", "")
                if (data.isNotEmpty()) return decode(data, true)
            }
        }
        throw PetError("模型没有画图（可能被安全策略拦下，换张参考图试试）")
    }

    private fun decode(b64: String, whiteBg: Boolean): Bitmap {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw PetError("返回的图片打不开")
        return if (whiteBg) whiteToAlpha(bmp) else bmp
    }

    private fun post(url: String, type: String, headers: Map<String, String>, body: ByteArray): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 30_000
            c.readTimeout = 240_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
            for ((k, v) in headers) c.setRequestProperty(k, v)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes()) } ?: ""
            if (code !in 200..299) throw PetError(explain(code, text))
            return text
        } catch (e: PetError) {
            throw e
        } catch (e: Exception) {
            throw PetError("网络不通或超时：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            c.disconnect()
        }
    }

    private fun explain(code: Int, text: String): String {
        val msg = try { JSONObject(text).optJSONObject("error")?.optString("message", "") ?: "" } catch (e: Exception) { "" }
        val hint = when (code) {
            401, 403 -> "Key 无效或没有这个模型的权限（OpenAI 画图需要账号通过组织验证）"
            402 -> "余额不足"
            429 -> "请求太频繁或额度用完，稍后再试"
            400 -> "请求被拒绝（参考图可能触发安全策略，或模型不支持）"
            else -> "服务商返回错误"
        }
        return "$hint [$code]" + if (msg.isNotEmpty()) "：" + msg.take(120) else ""
    }

    private fun shrink(b: Bitmap, side: Int): Bitmap {
        val m = max(b.width, b.height)
        if (m <= side) return b
        val s = side.toFloat() / m
        return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }

    /** 没有透明通道的模型：从四周把"接近白色"的背景连通区域抠成透明（不会误伤角色身上被包围的白色）。 */
    private fun whiteToAlpha(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        fun isBg(p: Int): Boolean {
            val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
            return r > 235 && g > 235 && b > 235
        }
        val seen = BooleanArray(w * h)
        val q = IntArray(w * h)
        var head = 0
        var tail = 0
        fun push(i: Int) { if (!seen[i] && isBg(px[i])) { seen[i] = true; q[tail++] = i } }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (head < tail) {
            val i = q[head++]
            val x = i % w
            val y = i / w
            if (x > 0) push(i - 1)
            if (x < w - 1) push(i + 1)
            if (y > 0) push(i - w)
            if (y < h - 1) push(i + w)
        }
        for (i in 0 until w * h) if (seen[i]) px[i] = 0
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }
}
