package app.fds.relay


/** 还分不出 Claude 和 GPT 之前，所有外部连接算同一个身份。 */
const val AGENT_EXTERNAL = "外部 AI"

/** 每个工具怎么问，按 core/tool/ToolBook.kt 的登记；没登记的一律每次问。 */
internal object Remember {
    val ONCE = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.EVERY_TIME }
    val SITE = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.SITE }
    val TOOL = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.TOOL }
    val APP = app.fds.core.tool.ToolBook.ids { it.ask == app.fds.core.tool.Ask.APP }
}
