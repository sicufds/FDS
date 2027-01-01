package app.fds.tools.screen

import android.content.SharedPreferences
import app.fds.update.confirmationGate

/**
 * 工具自己守的最后一层：能碰哪些应用，平时由信任级别、名单、禁令和弹窗决定（见 [underCage]）。这里只管：
 * 1. 金融应用一律不碰（按名字认，只是兜底）；
 * 2. 旧版黑名单太长、没能并入全局禁令的，照旧拦；
 * 3. 不知道是哪个智能体在用时，只能碰 FDS、桌面、系统界面和输入法。
 */
object ScreenPrivacy {
    private val keywords = listOf("bank", "alipay", "wallet", "paypal", "unionpay", "payment")

    @Volatile private var black: Set<String> = emptySet()

    /** Pure setter, so tests do not need Android. */
    fun configure(black: Set<String>) { this.black = black }

    fun load(prefs: SharedPreferences) {
        // 已并入全局禁令的，在那里解除
        configure(if (prefs.getBoolean(app.fds.CageAccess.SWITCHED, false) && !prefs.getBoolean(app.fds.CageAccess.OLD_BLACK, false)) emptySet() else prefs.getStringSet("app_black", emptySet()) ?: emptySet())
    }

    // ===== 1.9.135：按任务申请应用 =====
    // 要用一个这里拦下的应用（比如系统设置）时，FDS 替 AI 向用户申请。
    // 「仅这次任务」的授权在任务结束时收回；金融应用和旧黑名单永远不问、不给。
    const val GRANT_TASK = "task"

    @Volatile private var taskAllowed: Set<String> = emptySet()

    /** 向用户申请：返回 GRANT_TASK / null（不允许或没人回答）。没设置就不申请。 */
    @Volatile var requester: ((String) -> String?)? = null

    /** 「仅这次任务」最长有效期：任务没正常结束（比如远程伙伴直接调工具）也会自己收回。 */
    const val TASK_GRANT_MS = 10 * 60_000L
    @Volatile private var grantedAt = 0L
    @Volatile var now: () -> Long = { System.currentTimeMillis() }

    fun grantForTask(pkg: String) { taskAllowed = taskAllowed + pkg; grantedAt = now() }

    /** 任务结束：收回所有「仅这次任务」的应用授权。 */
    fun endTask() { taskAllowed = emptySet() }

    fun taskGrants(): Set<String> = taskAllowed

    /** 被拦下，但可以向用户申请（不是金融应用、不在旧黑名单里）。 */
    fun askable(packageName: String): Boolean =
        !confirmationGate.blocked() && !isMoneyApp(packageName) && packageName !in black && isProtected(packageName)

    /** 要用这个应用前调用：已允许就返回 true；可以申请的就向用户申请。 */
    fun requestIfNeeded(packageName: String): Boolean {
        if (!isProtected(packageName)) return true
        if (!askable(packageName)) return false
        val r = requester ?: return false
        return when (try { r(packageName) } catch (e: Throwable) { null }) {
            GRANT_TASK -> { grantForTask(packageName); true }
            else -> false
        }
    }

    /** 读屏用的版本。 */
    fun requestReadIfNeeded(packageName: String): Boolean {
        if (!isReadProtected(packageName)) return true
        return requestIfNeeded(packageName) && !isReadProtected(packageName)
    }

    fun isMoneyApp(packageName: String): Boolean {
        val name = packageName.lowercase()
        return keywords.any { name.contains(it) }
    }

    /** 操作手机时必然经过的。 */
    private fun isInfrastructure(name: String): Boolean =
        name == "app.fds" || name.startsWith("app.fds.") || name == "android" ||
            name == "com.android.systemui" || name.contains("launcher") || name.contains("inputmethod")

    /** 只能读、不能点的应用（你决定的：设置可以看，但不能改）。 */
    private val readOnlyOk = setOf("com.android.settings", "com.hihonor.android.settings", "com.huawei.android.settings")

    /** 读屏用：比 isProtected 宽一点——设置可以读；钱相关的应用永远不读。 */
    internal fun settingsPackage(pkg: String) = pkg in readOnlyOk || pkg.endsWith(".settings")

    fun isReadProtected(packageName: String): Boolean {
        if (packageName in black) return true
        if (confirmationGate.blocked()) return true
        if (isMoneyApp(packageName)) return true
        if (packageName in readOnlyOk) return false
        return isProtected(packageName)
    }

    private val cage = ThreadLocal<Boolean>()
    /**
     * 正在处理的智能体已经在权限管理里选过级别：能碰哪些应用由级别、名单、禁令和弹窗决定，这里不再另外拦。
     * 金融应用、旧黑名单、能改权限的系统页面不受影响。
     */
    fun <T> underCage(on: Boolean, block: () -> T): T {
        val old = cage.get()
        cage.set(on)
        return try { block() } finally { if (old == null) cage.remove() else cage.set(old) }
    }

    /** 系统设置、权限弹窗、安装界面：在这里点一下就可能改变权限，任何级别都不因「直接」而放开。 */
    internal fun systemControl(pkg: String): Boolean = settingsPackage(pkg) ||
        listOf("permissioncontroller", "packageinstaller", "systemmanager", "securitycenter").any { pkg.contains(it, true) }

    fun isProtected(packageName: String): Boolean {
        if (confirmationGate.blocked()) return true
        if (isMoneyApp(packageName)) return true
        if (packageName in black) return true
        if (cage.get() == true) return systemControl(packageName) && packageName !in taskAllowed
        if (taskAllowed.isNotEmpty() && now() - grantedAt > TASK_GRANT_MS) taskAllowed = emptySet()
        return packageName !in taskAllowed && !isInfrastructure(packageName.lowercase())
    }
}
