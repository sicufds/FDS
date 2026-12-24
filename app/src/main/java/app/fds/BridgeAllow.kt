package app.fds

/** FDS 接入口：哪些应用被用户允许“总是”把内容交给 FDS。纯逻辑，方便测试。 */
object BridgeAllow {
    const val ACTION = "app.fds.android.action.SUBMIT"
    const val KEY = "bridge_allowed"
    const val MAX_TEXT = 60_000

    fun parse(raw: String?): Set<String> = raw.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun format(set: Set<String>): String = set.sorted().joinToString("\n")

    fun add(raw: String?, pkg: String): String = format(parse(raw) + pkg.trim())

    fun remove(raw: String?, pkg: String): String = format(parse(raw) - pkg.trim())

    fun isAllowed(raw: String?, pkg: String?): Boolean = !pkg.isNullOrBlank() && pkg in parse(raw)

    /** 来自 referrer（android-app://包名）的调用方包名；拿不到就是 null。 */
    fun callerFromReferrer(referrer: String?): String? {
        val r = referrer ?: return null
        val p = r.removePrefix("android-app://").substringBefore('/').trim()
        return if (r.startsWith("android-app://") && p.isNotEmpty()) p else null
    }

    /** 交给 FDS 处理的内容：加上来源，导入的内容只当资料（接管对话那一页会再整理、让用户确认）。 */
    fun pendingText(title: String?, text: String, from: String): String {
        val head = "【来自应用 $from" + (if (!title.isNullOrBlank()) "：" + title.trim().take(40) else "") + "】\n"
        return head + text.trim().take(MAX_TEXT)
    }
}
