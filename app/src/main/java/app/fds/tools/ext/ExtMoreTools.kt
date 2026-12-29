package app.fds.tools.ext

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun eArg(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
private fun eStr() = buildJsonObject { put("type", "string") }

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
        "去网页版 " + eArg(arguments, "site").ifEmpty { "chatgpt" } + " 提问（使用您登录的账号，在后台网页中进行，不占用屏幕）：" + eArg(arguments, "question").take(120)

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
            "NEED_LOGIN" -> throw ToolException(ErrorCodes.EXECUTION_FAILED, "网页版 $site 未登录，已展开网页供用户登录")
            "LIMIT" -> throw ToolException(ErrorCodes.EXECUTION_FAILED, "网页版 $site 额度已用尽或请求过于频繁：" + r.detail.take(80))
            else -> if (r.text.isNotBlank()) buildJsonObject { put("site", site); put("answer", r.text.take(6000)); put("note", "回答可能不完整：" + r.detail.take(80)) }
                else throw ToolException(ErrorCodes.EXECUTION_FAILED, "提问失败（" + r.status + "）：" + r.detail.take(120))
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
    if (r.text.isNotBlank() && isEcho(q, r.text)) app.fds.webai.WebReply("ECHO", "", "取回的是问题本身，不是回答：该网页版可能已改版，请更换服务商（如 deepseek）") else r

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
