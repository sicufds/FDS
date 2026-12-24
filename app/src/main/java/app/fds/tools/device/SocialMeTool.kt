package app.fds.tools.device

import android.content.Context
import app.fds.AiAccounts
import app.fds.OwnAccounts
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * social.me：AI 管自己的社交档案里“它自己记的”那一半：心情、在追的话题、认识的人。
 * 不碰屏幕、不发任何东西，只写本机的档案，所以不弹窗；用户在「社交账号」里都看得到、改得了。
 */
class SocialMeTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "social.me", version = 1, name = "我的社交档案",
        description = "你自己的社交账号档案：action=read 看所有账号的档案； mood 写下你现在的心情（text）； chasing 写下你最近在追的话题（text）；" +
            "person 记住一个跟你互动过的人（name 对方昵称，note 聊了什么，vibe 对方态度如友善/冷淡/不友好）。app 填应用名或包名（只有一个账号时可不填）。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add("read"); add("mood"); add("chasing"); add("person") }) })
                put("app", buildJsonObject { put("type", "string"); put("maxLength", 255) })
                put("text", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("name", buildJsonObject { put("type", "string"); put("maxLength", 60) })
                put("note", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("vibe", buildJsonObject { put("type", "string"); put("maxLength", 30) })
            })
            put("required", JsonArray(listOf(JsonPrimitive("action"))))
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = false
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    override fun describeAction(arguments: JsonObject): String = when (arguments.str("action")) {
        "mood" -> "记下自己的心情：" + arguments.str("text").take(30)
        "chasing" -> "记下在追的话题：" + arguments.str("text").take(30)
        "person" -> "记住一个人：" + arguments.str("name")
        else -> "看自己的社交档案"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val list = AiAccounts.all(p)
        if (list.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "你还没有自己的社交账号（用户在 「我的」→ 社交账号 里添加）")
        val action = arguments.str("action")
        if (action == "read") {
            val items = OwnAccounts.log(p)
            val now = System.currentTimeMillis()
            return buildJsonObject {
                put("accounts", buildJsonArray { for (a in list) add(AiAccounts.profile(a, OwnAccounts.left(p), OwnAccounts.postsToday(items, a.pkg, now))) })
                put("left_today", OwnAccounts.left(p))
            }
        }
        val key = arguments.str("app")
        val acc = (if (key.isEmpty()) (if (list.size == 1) list.first() else null)
            else list.firstOrNull { it.pkg == key } ?: list.firstOrNull { it.label.contains(key, true) || key.contains(it.label, true) })
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "说清是哪个账号：app 填应用名。你的账号：" + list.joinToString("、") { it.label })
        when (action) {
            "mood" -> acc.mood = arguments.str("text").take(120)
            "chasing" -> acc.chasing = arguments.str("text").take(200)
            "person" -> {
                if (arguments.str("name").isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "person 要给 name")
                AiAccounts.notePerson(acc, arguments.str("name"), arguments.str("note"), arguments.str("vibe"), System.currentTimeMillis())
            }
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 只能是 read / mood / chasing / person")
        }
        AiAccounts.update(p, acc)
        return buildJsonObject { put("ok", true); put("account", acc.title) }
    }
}
