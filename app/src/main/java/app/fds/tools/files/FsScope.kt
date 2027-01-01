package app.fds.tools.files

import android.content.Context
import app.fds.CageAccess

/**
 * 现在是谁在用手机文件。由 Core 在处理一次调用时设置，工具参数改不了；换线程时要自己带上（见 [now]）。
 * 没有设置过的一律不给用：漏了哪里会用不了，不会变成不受限。
 */
internal object FsScope {
    private const val USER = "user"
    private val who = ThreadLocal<String?>()
    val now: String? get() = who.get()

    fun <T> on(subject: String?, block: () -> T): T {
        val old = who.get(); if (subject == null) who.remove() else who.set(subject)
        return try { block() } finally { if (old == null) who.remove() else who.set(old) }
    }
    /** 用户本人在页面上操作，不受任何智能体的范围限制。只能由界面调用。 */
    fun <T> asUser(block: () -> T): T = on(USER, block)

    /** null = 所有文件夹，空 = 都不能用。 */
    fun inside(c: Context): Set<String>? = when (val s = who.get()) { null -> emptySet(); USER -> null; else -> CageAccess.inside(c, s) }
}
