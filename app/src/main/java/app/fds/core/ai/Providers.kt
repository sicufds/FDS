package app.fds.core.ai

/** A cloud AI service that speaks the common "OpenAI-compatible" chat format. */
class Provider(
    val id: String,
    val name: String,
    val url: String,
    val defaultModel: String,
    /** false = Claude's own message format */
    val openAiStyle: Boolean = true
)

object Providers {
    const val CUSTOM = "custom"

    val ALL = listOf(
        Provider("deepseek", "DeepSeek", "https://api.deepseek.com/chat/completions", "deepseek-flash"),
        Provider("openai", "OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini"),
        Provider("qwen", "通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", "qwen-plus"),
        Provider("kimi", "Kimi（月之暗面）", "https://api.moonshot.cn/v1/chat/completions", "moonshot-v1-8k"),
        Provider("zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4/chat/completions", "glm-4.7-flash"),
        Provider("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1/chat/completions", "Qwen/Qwen2.5-7B-Instruct"),
        Provider("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.0-flash"),
        Provider("anthropic", "Claude（Anthropic）", "https://api.anthropic.com/v1/messages", "claude-haiku-5-5", openAiStyle = false),
        Provider(CUSTOM, "自定义（任何兼容接口）", "", "")
    )

    /** 官网入口：注册、创建 Key、充值。网址以官网为准，可能改版；打不开就在官网里自己找“API Key”。 */
    class Links(val site: String, val keys: String, val topUp: String?, val tip: String)

    fun links(id: String): Links? = when (id) {
        "deepseek" -> Links("https://platform.deepseek.com", "https://platform.deepseek.com/api_keys", "https://platform.deepseek.com/top_up",
            "国内能直接用，价格便宜，适合先试。先充一点小额就够用很久。")
        "openai" -> Links("https://platform.openai.com", "https://platform.openai.com/api-keys", "https://platform.openai.com/settings/organization/billing/overview",
            "需要能访问国际网络，并绑定海外支付方式。")
        "qwen" -> Links("https://bailian.console.aliyun.com", "https://bailian.console.aliyun.com", null,
            "阿里云账号登录，进入控制台后在“API-KEY”里创建。新用户常有免费额度。")
        "kimi" -> Links("https://platform.moonshot.cn", "https://platform.moonshot.cn/console/api-keys", "https://platform.moonshot.cn/console/pay",
            "国内可直接用。")
        "zhipu" -> Links("https://open.bigmodel.cn", "https://open.bigmodel.cn/usercenter/proj-mgmt/apikeys", null,
            "推荐先用这个：GLM-4.7-Flash 可以免费调用，手机号注册，不用绑卡、不用充值。免费模型比付费的弱一些，复杂任务可以以后再换。")
        "siliconflow" -> Links("https://cloud.siliconflow.cn", "https://cloud.siliconflow.cn/account/ak", null,
            "国内可直接用，可选的开源模型很多。")
        "gemini" -> Links("https://aistudio.google.com", "https://aistudio.google.com/apikey", null,
            "需要能访问国际网络，用 Google 账号登录。")
        "anthropic" -> Links("https://console.anthropic.com", "https://console.anthropic.com/settings/keys", "https://console.anthropic.com/settings/billing",
            "需要能访问国际网络，并绑定海外支付方式。")
        else -> null
    }

    /** A hint from how a key starts (only the clear cases): helps catch a key pasted under the wrong service. */
    fun guessFromKey(key: String): String? = when {
        key.startsWith("sk-ant-") -> "anthropic"
        key.startsWith("AIza") -> "gemini"
        else -> null
    }

    /** 常用模型（模型名 to 说明），点一下就能选，不用手填。服务商改名时可用「读取全部模型」或手填。 */
    fun suggested(id: String): List<Pair<String, String>> = when (id) {
        "deepseek" -> listOf("deepseek-flash" to "快、便宜", "deepseek-chat" to "通用", "deepseek-reasoner" to "会深度思考，更慢")
        "zhipu" -> listOf("glm-4.7-flash" to "免费")
        "siliconflow" -> listOf("Qwen/Qwen2.5-7B-Instruct" to "免费")
        else -> byId(id).defaultModel.takeIf { it.isNotBlank() }?.let { listOf(it to "默认") } ?: emptyList()
    }

    /** 从服务商读取全部模型名（OpenAI 格式的 GET /models）。在后台线程调用；失败抛异常。 */
    fun fetchModels(p: Provider, key: String): List<String> {
        // 只向内置的官方 https 地址发钥匙（自定义接口不走这里），不跟重定向，限制回复大小
        require(p.openAiStyle && p.id != CUSTOM && ALL.any { it.id == p.id && it.url == p.url } && p.url.startsWith("https://")) {
            "这家不支持自动读取，请从常用里选或手填" }
        val base = p.url.removeSuffix("/chat/completions")
        val url = java.net.URL("$base/models")
        val c = url.openConnection() as java.net.HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("Authorization", "Bearer $key")
            check(c.responseCode == 200) { "服务商返回 " + c.responseCode + "，请从常用里选或手填" }
            val limit = 2 * 1024 * 1024
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    check(out.size() <= limit) { "服务商回复过大，请从常用里选或手填" }
                }
                out.toByteArray()
            }
            val body = String(bytes, Charsets.UTF_8)
            val data = kotlinx.serialization.json.Json.parseToJsonElement(body)
                .let { (it as? kotlinx.serialization.json.JsonObject)?.get("data") as? kotlinx.serialization.json.JsonArray }
                ?: error("无法解析服务商的回复，请从常用里选或手填")
            return data.mapNotNull { e ->
                ((e as? kotlinx.serialization.json.JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content
            }.filter { it.length in 1..120 && it.none { ch -> ch.isISOControl() } }.distinct().sorted().take(500)
        } finally { c.disconnect() }
    }

    fun byId(id: String?): Provider = ALL.firstOrNull { it.id == id } ?: ALL[0]

    /** The key slot. DeepSeek keeps the original slot so keys saved by earlier versions still work. */
    fun slot(id: String): String = if (id == "deepseek") "" else id

    /** Accepts a full address or just the base ("https://host/v1") and gives the chat address. */
    fun chatUrl(raw: String): String {
        val u = raw.trim().trimEnd('/')
        return if (u.endsWith("/chat/completions")) u else "$u/chat/completions"
    }
}
