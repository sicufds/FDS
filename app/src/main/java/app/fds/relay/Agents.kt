package app.fds.relay


/** 还分不出 Claude 和 GPT 之前，所有外部连接算同一个身份。 */
const val AGENT_EXTERNAL = "外部 AI"

/**
 * 哪些工具可以勾「以后都允许」。逐个工具写明，不按名字里的关键词猜：
 * 关键词曾把 web.call 当成打电话、screen.swipe 当成 wipe、memory.recall 当成 call，又漏掉了真正删文件的 code.rm。
 * 没列出的工具一律每次问；新增工具时在这里归类（RememberTest 会检查）。
 * 付款、密码、银行由执行层拦截，不靠这里。
 */
internal object Remember {
    /** 每次都问：删除、系统级改动、联系他人。 */
    val ONCE = setOf(
        "device.apk_resources", "device.apk_asset", // 公开安装资源可能含配置原文，逐次按实际应用确认
        "appdata.delete",
        "code.rm", "fs.delete", "inbox.clear", "spec.delete", "schedule.remove",
        "root.shell", "system.run", "display.own", "root.settings_put", "root.debloat", "root.restore_app",
        "shizuku.force_stop", "shizuku.set_radio", "sms.compose", "phone.dial",
        // 标记「这是 AI 的账号」会改变社交防护的判断，属于调整权限
        "social.mark",
        // 留下一段以后会一直能用的代码
        "plugin.make",
        // 用登录过的账号把手机里的文件交给网站，或者把网站的文件存进手机
        "browser.upload", "browser.download",
        "debug.echo", "debug.needs_approval"
    )
    /** 按网站记：只对这一个网站长期允许；上传文件单独算。 */
    val SITE = setOf("web.call", "mcp.call", "browser.open", "browser.read", "browser.shot", "browser.click", "browser.type", "browser.go")
    val TOOL = setOf(
        "agent.spawn", "ai_app.ask", "alarm.set", "app.find", "archive.diff", "archive.extract", "archive.inspect", "archive.rebuild", "archive.search", "archive.snapshot", "browser.close", "calc.eval", "calendar.add_event", "calendar.query",
        "clipboard.read", "clipboard.write", "code.check", "code.edit", "code.exec", "code.grep", "code.js", "code.ls",
        "code.lua", "code.phone", "code.read", "code.run", "code.symbol", "code.write", "compute.python", "contacts.find",
        "dev.ship", "device.get_info", "device.list_apps", "device.open_app", "device.open_app_info", "device.open_link",
        "device.open_settings", "device.open_url", "diagram.draw", "display.color_mode", "display.font_scale",
        "display.rotate", "display.screen_timeout", "doc.read", "fds.open", "fds.status", "fds.task", "fds.task_result", "file.inspect",
        "files.read", "files.undo_last", "files.write", "flashlight.set", "fs.copy", "fs.dataset_open", "fs.edit", "fs.hash", "fs.keep", "fs.list", "fs.mkdir",
        "fs.move", "fs.open", "fs.pack", "fs.picture_read", "fs.picture_write", "fs.read", "fs.restore", "fs.search", "fs.share", "fs.text_read", "fs.unpack", "fs.write", "fs.zip", "gh.artifact",
        "gh.create_repo", "gh.diff", "gh.dispatch", "gh.pull", "gh.push", "gh.run_log", "gh.runs", "gh.whoami",
        "image.edit", "image.gen", "image.view", "inbox.list", "inbox.read", "maps.search", "media", "media.control", "memory.forget",
        "memory.recall", "memory.save", "methods", "model.open", "notes.read", "notes.write", "notifications.read", "perm.request",
        "plan.run", "playbook", "plugin.call", "plugin.guide", "plugin.list", "plugin.result", "plugin.run", "plugin.stop", "project", "python.info", "python.result", "python.task_delete", "python.task_list", "python.task_logs", "python.task_resume", "python.task_start", "python.task_status", "python.task_stop", "remote.list", "remote.run", "root.settings_get", "schedule.add", "schedule.list", "screen.back", "screen.capture",
        "screen.elements", "screen.hold", "screen.label_icon", "screen.long_press", "screen.nav", "screen.read", "screen.read_image",
        "screen.scroll", "screen.swipe", "screen.tap", "screen.tap_keys", "screen.tap_point", "screen.touch", "screen.type_text", "screen.watch",
        "screen.wait", "screen.wait_for", "screen.wait_text", "settings.set_brightness", "settings.set_dnd",
        "settings.set_volume", "share.text", "shizuku.list_packages", "social.inbox", "social.me",
        "social.open", "social.post", "social.reply", "spec.list", "spec.read", "spec.save", "system.look",
        "store.search", "task.later", "task.steps", "texture.convert", "texture.info", "timer.set", "trust.request", "ui.preview", "undo", "user.ask", "user.help", "video.understand",
        "vision.detect", "vision.look", "web.ask_ai", "web.ask_result", "web.download", "web.fetch", "web.search",
        "webtool.create", "workflow", "workspace.request", "ws.export", "ws.import", "ws.zip"
    )

    /** 按应用问，只能勾「本次任务」，不能对所有应用「以后都允许」。 */
    val APP = setOf("appdata.read", "appdata.write")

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
