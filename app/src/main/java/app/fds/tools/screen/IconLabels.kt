package app.fds.tools.screen

import android.content.Context
import android.graphics.Bitmap
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Fingerprint of one icon on the last screen, with its size on screen. */
class IconKey(val hash: Long, val w: Int, val h: Int)

/** The icon library (one file on the phone) and the fingerprints from the last screen.elements call. */
object IconLabels {
    class Last(val pkg: String, val keys: Map<Int, IconKey>)

    @Volatile
    var last: Last = Last("", emptyMap())

    @Volatile
    private var store: IconLabelStore? = null

    fun get(c: Context): IconLabelStore =
        store ?: synchronized(this) { store ?: IconLabelStore(File(c.applicationContext.filesDir, "icon_labels.json")).also { store = it } }

    /** Crops the box out of the screenshot and fingerprints it. Null when too small, too big, or flat. */
    fun fingerprint(shot: Bitmap, box: Box): IconKey? {
        val w = box.r - box.l
        val h = box.b - box.t
        if (w < 24 || h < 24 || w > shot.width / 2 || h > shot.height / 4) return null
        val l = box.l.coerceIn(0, shot.width - 1)
        val t = box.t.coerceIn(0, shot.height - 1)
        val cw = minOf(w, shot.width - l)
        val ch = minOf(h, shot.height - t)
        if (cw < 8 || ch < 8) return null
        return try {
            val crop = Bitmap.createBitmap(shot, l, t, cw, ch)
            val small = Bitmap.createScaledBitmap(crop, PHash.SIZE, PHash.SIZE, true)
            val px = IntArray(PHash.SIZE * PHash.SIZE)
            small.getPixels(px, 0, PHash.SIZE, 0, 0, PHash.SIZE, PHash.SIZE)
            if (small !== crop) small.recycle()
            crop.recycle()
            val hash = PHash.compute(DoubleArray(px.size) { PHash.luma(px[it]) }) ?: return null
            IconKey(hash, w, h)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * screen.label_icon: gives a name to an icon that has no text, so it is recognised next time in the same app.
 * Only a local note (a fingerprint and a name) is saved; no picture is kept or sent anywhere.
 */
class LabelIconTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.label_icon",
        version = 1,
        name = "给图标起名",
        description = "给 screen.elements 列表里没有名字的图标起一个短名字（例如“设置”“返回”“分享”）。" +
            "只在你确认它是什么之后才用（比如点过之后进入了设置页）。名字会记在本机，下次同一个应用里同样的图标直接认出来。n 取自最近一次 screen.elements 的编号。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("n", buildJsonObject { put("type", "integer") })
                put("label", buildJsonObject { put("type", "string") })
            })
            put("required", buildJsonArray {
                add(JsonPrimitive("n")); add(JsonPrimitive("label"))
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_SERVICE),
        approval = ApprovalMode.NEVER,
        timeoutMs = 3_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "给图标起名「" + ((arguments["label"] as? JsonPrimitive)?.contentOrNull ?: "") + "」"

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val n = (arguments["n"] as? JsonPrimitive)?.intOrNull
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "n is required")
        val label = ((arguments["label"] as? JsonPrimitive)?.contentOrNull ?: "").trim().replace(Regex("\\d{6,}"), "").take(20)
        if (label.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "label is empty")
        val last = IconLabels.last
        val key = last.keys[n]
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no unnamed icon with that number; run screen.elements again")
        if (last.pkg.isEmpty() || ScreenPrivacy.isProtected(last.pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected")
        }
        IconLabels.get(service).put(last.pkg, key.hash, label, key.w, key.h)
        return buildJsonObject {
            put("saved", true)
            put("label", label)
        }
    }
}
