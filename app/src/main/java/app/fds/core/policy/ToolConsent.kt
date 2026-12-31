package app.fds.core.policy

/** Applied to resolved tool IDs. Neither model summaries nor remembered UI choices grant access. 登记在 core/tool/ToolBook.kt。 */
object ToolConsent {
    fun each(id: String) = app.fds.core.tool.ToolBook[id]?.confirm == true
}
