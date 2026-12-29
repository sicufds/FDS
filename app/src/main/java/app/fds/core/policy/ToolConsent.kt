package app.fds.core.policy

/** Applied to resolved tool IDs. Neither model summaries nor remembered UI choices grant access. */
object ToolConsent {
    private val families = setOf("appdata", "web", "vision", "image", "video", "ai_app", "gh",
        "root", "shizuku", "contacts", "calendar", "notifications", "clipboard", "social")
    private val actions = setOf(
        "device.apk_resources", "device.apk_asset",
        "privacy.upload", "store.search", "device.open_url", "dev.ship", "doc.read",
        "code.run", "code.phone", "code.rm", "fs.delete", "fs.share",
        "files.undo_last", "phone.files", "ws.export", "inbox.clear", "spec.delete",
        "screen.tap", "screen.tap_point", "screen.long_press", "screen.tap_keys",
        "screen.type_text", "screen.swipe", "screen.hold", "screen.read_image", "screen.capture")
    // 1.9.264 创始人决定：code.exec 在隔离沙箱里跑（不联网、只动工作区、改动可撤回），不再逐次确认。外部 AI 仍走 RelayLogic 的逐项审批。
    fun each(id: String) = id in actions || id.substringBefore('.') in families
}
