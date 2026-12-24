package app.fds.webai.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 一个 AI 网站的“适配配方”。每个网站界面都不一样，所以每个网站一份配置：
 * 网址、输入框/发送键/回复内容用什么选择器找、怎么判断还在生成、怎么判断没登录或需要人工验证。
 * 配置是数据不是代码：网站改版时只换一份 JSON，不用重装 App。
 * 选择器留空就用通用的自动查找；quirkJs 是个别网站需要的额外脚本（在通用脚本之后执行，可覆盖其中的函数）。
 */
data class WebSiteConfig(
    val id: String,
    val name: String,
    val url: String,
    val newChatUrl: String = "",
    val input: String = "",
    val send: String = "",
    val reply: String = "",
    val generating: String = "",
    val login: String = "",
    val human: String = "",
    /** 回复文字连续这么多秒没变化，就算回答完。 */
    val stableSeconds: Int = 4,
    val quirkJs: String = ""
) {
    fun startUrl(): String = newChatUrl.ifBlank { url }

    /** 交给页面脚本用的那部分。 */
    fun toScriptJson(): String = buildJsonObject {
        put("input", input)
        put("send", send)
        put("reply", reply)
        put("generating", generating)
        put("login", login)
        put("human", human)
    }.toString()

    companion object {
        fun fromJson(text: String): WebSiteConfig? {
            return try {
                val o = Json.parseToJsonElement(text) as? JsonObject ?: return null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val id = s("id")
                val url = s("url")
                if (id.isEmpty() || !Regex("^[a-z0-9_]{1,24}$").matches(id)) return null
                if (!url.startsWith("https://")) return null
                WebSiteConfig(
                    id = id,
                    name = s("name").ifEmpty { id },
                    url = url,
                    newChatUrl = s("newChatUrl").let { if (it.isEmpty() || it.startsWith("https://")) it else "" },
                    input = s("input"),
                    send = s("send"),
                    reply = s("reply"),
                    generating = s("generating"),
                    login = s("login"),
                    human = s("human"),
                    stableSeconds = ((o["stableSeconds"] as? JsonPrimitive)?.intOrNull ?: 4).coerceIn(2, 30),
                    quirkJs = s("quirkJs")
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
