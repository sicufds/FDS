package app.fds.core.kernel

/**
 * FDS 自己的权限页面或授权弹窗正在显示。此时 AI 的点击、滑动、输入一律拒绝：
 * 否则拿到「点击屏幕」许可的 AI 可以打开权限页替自己提权，或在别的调用等确认时替用户点「允许」。
 * 不看前台应用：分屏和悬浮窗时，坐标点击仍可能落在 FDS 上。
 */
internal object SelfGuard {
    private val holders = HashSet<Any>()
    @Synchronized fun enter(token: Any) { holders.add(token) }
    @Synchronized fun leave(token: Any) { holders.remove(token) }
    @Synchronized fun active(): Boolean = holders.isNotEmpty()

    fun <T> during(block: () -> T): T {
        val token = Any()
        enter(token)
        return try { block() } finally { leave(token) }
    }
}
