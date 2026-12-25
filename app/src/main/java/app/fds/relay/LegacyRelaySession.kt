package app.fds.relay

import java.util.concurrent.Executors

/** One lease per paired connection. A new connection can never revive this object. */
internal class LegacyRelaySession {
    @Volatile private var open = true
    @Volatile var notificationSensitive = false
        private set
    fun noteNotification() { notificationSensitive = true }
    /** 只能由用户在手机上选择。再次读到通知内容会重新标记。 */
    fun releaseNotification() { notificationSensitive = false }
    /** 这次连接里交出去的结果可能带有什么。另一台手机要靠它决定还能不能往外送。 */
    val marks: MutableSet<app.fds.core.cage.Holds> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val queue = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fds-relay").apply { isDaemon = true }
    }

    fun live() = open

    @Synchronized fun enqueue(action: () -> Unit) {
        if (open) queue.execute { if (live()) action() }
    }

    /** For nonblocking publication only. Never hold this lock across approval or tool execution. */
    @Synchronized fun publish(action: () -> Unit): Boolean {
        if (!open) return false
        action()
        return true
    }

    @Synchronized fun revoke() {
        if (!open) return
        open = false
        queue.shutdownNow()
    }
}

/** Immutable snapshot of resources shown on the confirmation page. No implicit defaults. */
internal data class RelayAllowlist(val repos: Set<String>, val apps: Set<String>, val folders: Set<String>) {
    fun problem(): String? {
        if (repos.isEmpty() && apps.isEmpty() && folders.isEmpty())
            return "白名单为空。请填写仓库，或选择允许的应用或文件夹。"
        for (r in repos) {
            if (!r.matches(Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,99}")) ||
                r.endsWith(".git", true) || ".." in r || r.endsWith('.')) return "仓库格式应为 所有者/仓库名，多个仓库用逗号分隔"
            if (r.equals("sicufds/fds-releases", true)) return "正式分发仓库不能加入信任范围"
        }
        if (repos.map { it.substringAfter('/').lowercase() }.distinct().size != repos.size)
            return "同名仓库共用工作目录，请只选其中一个"
        return null
    }
    fun checkoutFor(path: String): String? {
        val parts = path.split('/')
        if (parts.size < 3 || parts[0] != "repos" || parts.any {
                it.isBlank() || it != it.trim() || it.startsWith('.') || '\\' in it || ':' in it || it.any(Char::isISOControl)
            } || !textFile(path)) return null
        return repos.singleOrNull { it.substringAfter('/') == parts[1] }
    }
    fun summary() = "仓库 ${repos.size} · 应用 ${apps.size} · 文件夹 ${folders.size}"
    fun details() = listOf("仓库" to repos, "应用包名" to apps, "手机文件夹" to folders)
        .joinToString("\n") { (k,v) -> "$k：" + v.sorted().joinToString("、").ifEmpty { "无" } }

    companion object {
        val keys = setOf("app_list_mode","app_white","app_black","files_dirs","files_dirs_exact","trust_repo")
        fun textFile(path: String): Boolean {
            val name = path.substringAfterLast('/').lowercase()
            return name.substringAfterLast('.', "") in setOf("kt","java","py","js","ts","md","txt","xml","rs","go","cpp","c","h","csv","json") &&
                listOf("keystore","private_key","signingkey","signing_key","credential","secret","password","id_rsa").none { it in name }
        }
    }
}
