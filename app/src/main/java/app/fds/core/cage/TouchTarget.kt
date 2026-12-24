package app.fds.core.cage

/**
 * 一个能接住触摸的窗口（系统的窗口清单只列能触摸的）。order 越大越靠上；share 是占屏幕的比例；holds 判断某一点在不在它里面。
 */
internal data class Pane(val type: Int, val pkg: String?, val order: Int, val share: Float = 1f, val active: Boolean = false,
                         /** 拿到的是真正接住触摸的区域，而不是外框。 */
                         val exact: Boolean = true, val holds: (Int, Int) -> Boolean = { _, _ -> true })

/**
 * 点击会落到谁身上。纯逻辑。
 * 2026-12-22 真机：点计算器的一瞬间，系统截图工具盖了上来，点击落在它上面。它不是普通应用窗口，原来的检查看不见它。
 */
internal object TouchTarget {
    const val APP = 1
    const val SYSTEM = 3
    /** 无障碍服务画的浮层。FDS 的触摸屏蔽罩和工作边框是这一种，点击时会让开。 */
    const val OVERLAY = 4
    private const val LARGE = 0.25f

    fun systemUi(pkg: String?): Boolean = pkg?.split('.')?.any { it.equals("systemui", true) } == true

    /**
     * 正在前面的应用。别的应用盖上来的大窗口、或正在接收操作的窗口也算；角落里的小浮窗不算，点到它时由 [blocker] 拦。
     * 有应用窗口读不出属于谁时返回空。
     */
    fun front(panes: List<Pane>, own: String?, ownVisible: Boolean): Set<String>? {
        val apps = panes.filter { it.type == APP }.map { it.pkg }.filter { it != own || ownVisible }
        if (apps.any { it.isNullOrBlank() }) return null
        return apps.map { it!! }.toSet() + panes.filter {
            it.type == SYSTEM && !it.pkg.isNullOrBlank() && it.pkg != own && !systemUi(it.pkg) && (it.active || it.share >= LARGE)
        }.map { it.pkg!! }
    }

    /** 落点处最上面的窗口。 */
    fun at(panes: List<Pane>, x: Int, y: Int, own: String?): Pane? =
        panes.filter { !(it.type == OVERLAY && it.pkg == own) && it.holds(x, y) }.maxByOrNull { it.order }

    /**
     * 挡在落点上、又不在允许范围里的窗口属于谁。返回空 = 可以点；空串 = 读不出是谁。
     * 键盘、分屏条不算。有窗口清单、落点却不在任何窗口里，说明有东西没列出来，不点。
     * 只有外框（Android 12 及以下）时，读不出来源的窗口可能并没有真的接住这一点：设了应用禁令（strict）才拦。
     * 完全拿不到清单时返回空，由前台应用的核对兜底。
     */
    fun blocker(panes: List<Pane>, x: Int, y: Int, own: String?, strict: Boolean, allowed: (String) -> Boolean): String? {
        if (panes.isEmpty()) return null
        val top = at(panes, x, y, own) ?: return ""
        if (top.type != APP && top.type != SYSTEM && top.type != OVERLAY) return null
        val pkg = top.pkg
        return if (pkg.isNullOrBlank()) "".takeIf { strict || top.exact } else pkg.takeUnless(allowed)
    }
}
