package app.fds.relay


/** 还分不出 Claude 和 GPT 之前，所有外部连接算同一个身份。 */
const val AGENT_EXTERNAL = "外部 AI"

/** 哪些工具可以勾「以后都允许」，按 core/tool/ToolBook.kt 的登记；没登记的一律每次问。 */
internal object Remember {
    val ONCE = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.EVERY_TIME }
    /** 按网站记：只对这一个网站长期允许；上传文件单独算。 */
    val SITE = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.SITE }
    val TOOL = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.TOOL }
    /** 按应用问，只能勾「本次任务」，不能对所有应用「以后都允许」。 */
    val APP = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.APP }

    /** 记住时用的名字；null = 每次都问。 */
    fun key(tool: String, url: String = "", upload: Boolean = false): String? = when (tool) {
        in TOOL -> tool
        in SITE -> host(url)?.let { (if (upload) "$tool.upload@" else "$tool@") + it }
        else -> null
    }

    /** 只认普通 https 网站名；带账号、非标准端口的不给长期授权。 */
    fun host(url: String): String? = try {
        val u = java.net.URI(url.trim())
        u.host?.lowercase()?.trimEnd('.')?.takeIf {
            u.scheme.equals("https", true) && u.rawUserInfo == null && (u.port == -1 || u.port == 443) &&
                it.matches(Regex("[a-z0-9.-]{3,253}")) && it.contains('.')
        }
    } catch (_: Exception) { null }

    fun label(agent: String, key: String): String = when {
        key.contains(".upload@") -> "以后${agent}向 ${key.substringAfter('@')} 上传文件都允许，不再问"
        key.contains('@') -> "以后${agent}访问 ${key.substringAfter('@')} 都允许（可提交内容，不含上传文件），不再问"
        else -> "以后${agent}用这个工具都允许，不再问"
    }
}
