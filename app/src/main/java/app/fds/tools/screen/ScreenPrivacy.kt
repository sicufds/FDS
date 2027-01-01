package app.fds.tools.screen

import android.content.SharedPreferences
import app.fds.update.confirmationGate

/**
 * Which apps the AI may touch. Three layers, all enforced in the tools themselves:
 * 1. money-related apps are never read (name-based safety net, not a guarantee);
 * 2. the user's blacklist: listed apps can never be opened, read or operated;
 * 3. whitelist mode (default since 1.9.134, least privilege): only listed apps can be used (FDS itself, the launcher,
 *    system UI and keyboards stay usable so the AI can still get around).
 */
object ScreenPrivacy {
    private val keywords = listOf("bank", "alipay", "wallet", "paypal", "unionpay", "payment")

    const val MODE_BLACK = "black"
    const val MODE_WHITE = "white"

    @Volatile private var mode: String = MODE_WHITE
    @Volatile private var black: Set<String> = emptySet()
    @Volatile private var white: Set<String> = emptySet()

    /** Pure setter, so tests do not need Android. */
    fun configure(mode: String, black: Set<String>, white: Set<String>) {
        this.mode = if (mode == MODE_BLACK) MODE_BLACK else MODE_WHITE  // 1.9.134：默认白名单（最小授权），读不懂的设置也按白名单
        this.black = black
        this.white = white
    }

    fun load(prefs: SharedPreferences) {
        configure(
            prefs.getString("app_list_mode", MODE_WHITE) ?: MODE_WHITE,
            // 已并入全局禁令，在那里解除
            if (prefs.getBoolean(app.fds.CageAccess.SWITCHED, false) && !prefs.getBoolean(app.fds.CageAccess.OLD_BLACK, false)) emptySet() else prefs.getStringSet("app_black", emptySet()) ?: emptySet(),
            prefs.getStringSet("app_white", emptySet()) ?: emptySet()
        )
    }

    fun currentMode(): String = mode

    // ===== 1.9.135：按任务申请应用 =====
    // 用户不用事先猜要开哪些应用：AI 做任务时要用一个不在白名单里的应用，FDS 替它向用户申请。
    // 「仅这次任务」的授权在任务结束时收回；钱相关的应用和黑名单永远不问、不给。
    const val GRANT_TASK = "task"
    const val GRANT_ALWAYS = "always"

    @Volatile private var taskAllowed: Set<String> = emptySet()

    /** 向用户申请：返回 GRANT_TASK / GRANT_ALWAYS / null（不允许或没人回答）。没设置就不申请。 */
    @Volatile var requester: ((String) -> String?)? = null

    /** 「以后都允许」时持久保存到白名单。 */
    @Volatile var persistWhite: ((String) -> Unit)? = null

    /** 「仅这次任务」最长有效期：任务没正常结束（比如远程伙伴直接调工具）也会自己收回。 */
    const val TASK_GRANT_MS = 10 * 60_000L
    @Volatile private var grantedAt = 0L
    @Volatile var now: () -> Long = { System.currentTimeMillis() }

    fun grantForTask(pkg: String) { taskAllowed = taskAllowed + pkg; grantedAt = now() }

    /** 任务结束：收回所有「仅这次任务」的应用授权。 */
    fun endTask() { taskAllowed = emptySet() }

    fun taskGrants(): Set<String> = taskAllowed

    /** 只是因为不在白名单里才被拦（不是钱、不是黑名单）。 */
    fun blockedOnlyByWhitelist(packageName: String): Boolean =
        !confirmationGate.blocked() && !isMoneyApp(packageName) && packageName !in black && isProtected(packageName)

    /** 要用这个应用前调用：已允许就返回 true；只是不在白名单就向用户申请。 */
    fun requestIfNeeded(packageName: String): Boolean {
        if (!isProtected(packageName)) return true
        if (!blockedOnlyByWhitelist(packageName)) return false
        val r = requester ?: return false
        return when (try { r(packageName) } catch (e: Throwable) { null }) {
            GRANT_TASK -> { grantForTask(packageName); true }
            GRANT_ALWAYS -> { white = white + packageName; try { persistWhite?.invoke(packageName) } catch (e: Throwable) { }; true }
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

    /** Always usable in whitelist mode: the AI needs them to navigate. */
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
     * 正在处理的智能体已经在权限管理里选过级别：能碰哪些应用由级别、名单、禁令和弹窗决定，不再叠加旧的应用白名单。
     * 金融应用、用户的黑名单、能改权限的系统页面不受影响。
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
        if (cage.get() == true) return systemControl(packageName) && packageName !in white && packageName !in taskAllowed
        if (taskAllowed.isNotEmpty() && now() - grantedAt > TASK_GRANT_MS) taskAllowed = emptySet()
        if (mode == MODE_WHITE && packageName !in white && packageName !in taskAllowed && !isInfrastructure(packageName.lowercase())) return true
        return false
    }
}
