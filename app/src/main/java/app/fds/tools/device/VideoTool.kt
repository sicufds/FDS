package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** B 站视频的文字线索：纯逻辑，方便测试。 */
object BiliText {
    fun bvid(s: String): String? = Regex("BV[0-9A-Za-z]{10}").find(s)?.value

    fun mmss(sec: Double): String {
        val t = sec.toInt().coerceAtLeast(0)
        return String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60)
    }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    /** 弹幕 XML → (出现在第几秒, 内容)，按时间排好。 */
    fun danmaku(xml: String): List<Pair<Double, String>> =
        Regex("<d p=\"([0-9.]+)[^\"]*\">([^<]*)</d>").findAll(xml)
            .mapNotNull { m -> m.groupValues[1].toDoubleOrNull()?.let { it to unescape(m.groupValues[2]).trim() } }
            .filter { it.second.isNotEmpty() }.sortedBy { it.first }.toList()

    /** 弹幕压缩：刷得最多的几条 + 按时间分段各挑几条有内容的。 */
    fun sample(dm: List<Pair<Double, String>>, segments: Int = 8, perSeg: Int = 4): String {
        if (dm.isEmpty()) return ""
        val counts = dm.groupingBy { it.second }.eachCount()
        val top = counts.entries.filter { it.value >= 3 }.sortedByDescending { it.value }.take(8)
            .joinToString("；") { it.key.take(20) + "×" + it.value }
        val end = dm.last().first.coerceAtLeast(1.0)
        val seen = HashSet<String>()
        val lines = ArrayList<String>()
        for (s in 0 until segments) {
            val from = end * s / segments
            val to = end * (s + 1) / segments
            dm.filter { it.first >= from && (it.first < to || s == segments - 1) && it.second.length >= 4 && seen.add(it.second) }
                .sortedByDescending { it.second.length.coerceAtMost(30) }.take(perSeg).sortedBy { it.first }
                .forEach { lines.add("[" + mmss(it.first) + "] " + it.second.take(40)) }
        }
        return (if (top.isNotEmpty()) "刷得最多：$top\n" else "") + lines.joinToString("\n")
    }

    /** 字幕：每隔约 30 秒标一次时间，总长不超过 max 字。 */
    fun subtitle(lines: List<Pair<Double, String>>, max: Int = 2500): String {
        val sb = StringBuilder()
        var mark = -100.0
        for ((t, s) in lines) {
            if (t - mark >= 30) { sb.append("\n[").append(mmss(t)).append("] "); mark = t } else sb.append("，")
            sb.append(s.trim())
            if (sb.length > max) { sb.append("……（后面省略）"); break }
        }
        return sb.toString().trim()
    }
}

/**
 * video.understand：不登录、不下载视频，只读 B 站公开的文字线索（标题、简介、标签、公开字幕、弹幕、热评），
 * 压成一小段给 AI，省 token。需要用户打开“联网查资料”。
 */
class VideoTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "video.understand", version = 1, name = "看视频",
        description = "弄明白一个 B 站视频讲了什么：url 填视频链接、b23.tv 短链或 BV 号。FDS 读出标题、UP 主、时长、简介、标签、公开字幕、弹幕（按时间）和热门评论，" +
            "压成一小段文字。这些是文字线索不是画面：说视频内容时分清哪些是字幕里确实说了的、哪些是从弹幕评论推测的。需要用户打开“联网查资料”。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("url", buildJsonObject { put("type", "string"); put("maxLength", 500) })
            })
            put("required", buildJsonArray { add("url") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 40_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String =
        "看视频：" + ((arguments["url"] as? JsonPrimitive)?.contentOrNull ?: "")

    private val buvid = "buvid3=" + java.util.UUID.randomUUID().toString().uppercase() + "infoc"

    /** GET 一个 B 站地址，返回 (最后的网址, 文字)。弹幕接口是 deflate 压缩的，自己解。 */
    private fun get(url: String, follow: Boolean = true): Pair<String, String> {
        var u = url
        for (hop in 0..3) {
            val conn = URL(u).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
            conn.setRequestProperty("Referer", "https://www.bilibili.com/")
            conn.setRequestProperty("Cookie", buvid)
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: break
                    u = URL(URL(u), loc).toString()
                    if (!follow) return u to ""
                    continue
                }
                if (code !in 200..299) throw ToolException(ErrorCodes.EXECUTION_FAILED, "B 站返回 $code")
                val raw = conn.inputStream.use { it.readBytes() }
                val enc = (conn.getHeaderField("Content-Encoding") ?: "").lowercase()
                val bytes = if (enc.contains("deflate") || (raw.isNotEmpty() && raw[0] != '<'.code.toByte() && raw[0] != '{'.code.toByte() && raw[0] != '['.code.toByte())) {
                    try { java.util.zip.InflaterInputStream(raw.inputStream(), java.util.zip.Inflater(true)).readBytes() } catch (e: Exception) { raw }
                } else raw
                return u to String(bytes, Charsets.UTF_8)
            } finally {
                conn.disconnect()
            }
        }
        return u to ""
    }

    private fun json(s: String): JsonObject? = try { Json.parseToJsonElement(s) as? JsonObject } catch (e: Exception) { null }
    private fun JsonElement?.o(k: String): JsonElement? = (this as? JsonObject)?.get(k)
    private fun JsonElement?.s(): String = (this as? JsonPrimitive)?.contentOrNull ?: ""
    private fun JsonElement?.n(): Long = (this as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L

    override fun execute(arguments: JsonObject): JsonObject {
        val prefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("allow_web", true)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "用户没有打开「联网查资料」开关")
        val input = (arguments["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        var bv = BiliText.bvid(input)
        if (bv == null) {
            val short = Regex("https?://b23\\.tv/[0-9A-Za-z]+").find(input)?.value
            if (short != null) bv = try { BiliText.bvid(get(short, follow = false).first) } catch (e: Exception) { null }
        }
        if (bv == null) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "没找到 B 站视频号（BV…）。目前只支持 B 站；别的视频用应用自带的 AI 总结/字幕，或播放时隔几秒 screen.read_image 看画面上的字。")

        val view = try { json(get("https://api.bilibili.com/x/web-interface/view?bvid=$bv").second) } catch (e: ToolException) { throw e } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "读取失败：网络不通或 B 站拒绝")
        } ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "B 站没返回内容")
        if (view["code"].n() != 0L) throw ToolException(ErrorCodes.EXECUTION_FAILED, "B 站说：" + view["message"].s().ifEmpty { "读不到这个视频" })
        val d = view["data"]
        val aid = d.o("aid").n()
        val cid = d.o("cid").n()
        val sb = StringBuilder()
        sb.append("标题：").append(d.o("title").s()).append("\n")
        sb.append("UP 主：").append(d.o("owner").o("name").s()).append(" · 分区：").append(d.o("tname").s())
            .append(" · 时长 ").append(BiliText.mmss(d.o("duration").n().toDouble())).append("\n")
        val st = d.o("stat")
        sb.append("播放 ").append(st.o("view").n()).append(" · 点赞 ").append(st.o("like").n())
            .append(" · 弹幕 ").append(st.o("danmaku").n()).append(" · 评论 ").append(st.o("reply").n()).append("\n")
        val desc = d.o("desc").s().trim()
        if (desc.isNotEmpty() && desc != "-") sb.append("简介：").append(desc.take(400)).append("\n")

        try {
            val tags = (json(get("https://api.bilibili.com/x/tag/archive/tags?bvid=$bv").second)?.get("data") as? JsonArray)
                ?.map { it.o("tag_name").s() }?.filter { it.isNotEmpty() }?.take(10).orEmpty()
            if (tags.isNotEmpty()) sb.append("标签：").append(tags.joinToString("、")).append("\n")
        } catch (e: Exception) { }

        var hasSub = false
        try {
            val list = d.o("subtitle").o("list") as? JsonArray
            var su = list?.firstOrNull()?.o("subtitle_url").s().orEmpty()
            if (su.startsWith("//")) su = "https:$su"
            if (su.startsWith("http")) {
                val body = json(get(su).second)?.get("body") as? JsonArray
                val lines = body?.map { (it.o("from").s().toDoubleOrNull() ?: 0.0) to it.o("content").s() }.orEmpty()
                if (lines.isNotEmpty()) { sb.append("\n【字幕（视频里确实说的话）】\n").append(BiliText.subtitle(lines)).append("\n"); hasSub = true }
            }
        } catch (e: Exception) { }

        if (cid > 0) try {
            val dm = BiliText.danmaku(get("https://comment.bilibili.com/$cid.xml").second)
            val text = BiliText.sample(dm)
            if (text.isNotEmpty()) sb.append("\n【弹幕（观众在这个时间点说的）】\n").append(text).append("\n")
        } catch (e: Exception) { }

        if (aid > 0) try {
            val replies = json(get("https://api.bilibili.com/x/v2/reply?type=1&oid=$aid&sort=1&ps=8").second)
                ?.get("data").o("replies") as? JsonArray
            val hot = replies?.map { it.o("content").o("message").s().replace("\n", " ").take(100) to it.o("like").n() }
                ?.filter { it.first.isNotEmpty() }?.take(6).orEmpty()
            if (hot.isNotEmpty()) sb.append("\n【热门评论】\n").append(hot.joinToString("\n") { "· " + it.first + "（赞 " + it.second + "）" }).append("\n")
        } catch (e: Exception) { }

        return buildJsonObject {
            put("bvid", bv)
            put("text", sb.toString().trim())
            put("hint", if (hasSub) "有字幕：视频内容以字幕为准。弹幕评论只是大家的反应。"
                else "没有公开字幕：内容只能从标题、简介、弹幕、评论推测，说的时候要说明是推测；想更准可以在 B 站应用里打开这个视频的 AI 字幕 / AI 总结读出来。")
        }
    }
}
