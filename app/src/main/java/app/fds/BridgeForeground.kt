package app.fds

import android.os.Process
import android.os.UserHandle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.core.execution.ScopedResourceContext
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.shizuku.ShizukuShell
import java.util.concurrent.atomic.AtomicLong

/**
 * Bridge observation, not an execution or authorization API.
 * Window identity does not establish profile identity. An advanced provider's
 * diagnostic activity record is only a candidate, never an action permit.
 */
internal object BridgeForeground {
    data class WindowStamp(val pkg: String, val windowId: Int, val generation: Long)
    data class ResumedActivity(val userId: Int, val pkg: String, val component: String, val record: String)
    data class ProfileBinding(val userId: Int, val instanceId: String, val serial: Long, val twin: Boolean)

    // Existing window-state callback invalidates same-package transitions too.
    // No application history, account data, or cross-role observation cache.
    // 每块屏幕各算各的：用户换应用，不影响智能体在自己屏幕上看到的。
    private val changes = java.util.concurrent.ConcurrentHashMap<Int, AtomicLong>()
    private fun of(display: Int) = changes.getOrPut(display) { AtomicLong() }
    fun generation(): Long = of(app.fds.side.SideScreen.display).get()
    /** 上一次作废是哪个包的窗口引起的，只用于说明原因。 */
    @Volatile private var cause = ""
    fun invalidate(from: String = "") = changed(app.fds.side.SideScreen.display, from)
    fun changed(display: Int, from: String) { cause = from; of(display).incrementAndGet() }
    fun invalidateAll() { cause = ""; of(0); changes.values.forEach { it.incrementAndGet() } }
    fun why(self: String, reading: String): String = when (cause) {
        "" -> "服务状态"; self -> "FDS 自己的窗口"; reading -> "当前应用"
        else -> if (app.fds.core.cage.TouchTarget.systemUi(cause)) "系统界面" else "另一个应用"
    }

    fun stamp(root: AccessibilityNodeInfo, generation: Long) =
        WindowStamp(root.packageName?.toString().orEmpty(), root.windowId, generation)

    internal fun sameWindow(before: WindowStamp, after: WindowStamp): Boolean =
        before.pkg.isNotBlank() && before.windowId >= 0 && before == after

    fun current(service: FdsAccessibilityService, before: WindowStamp): Boolean = try {
        if (FdsAccessibilityService.instance !== service || generation() != before.generation) false
        else {
            val root = service.rootInActiveWindow
            root != null && sameWindow(before, stamp(root, generation())) &&
                app.fds.tools.screen.PairingScreenGuard.safeTree(root) && generation() == before.generation
        }
    } catch (_: Exception) { false }

    // Only the exact ActivityRecord lines emitted by the existing fixed diagnostic
    // are accepted; ambiguous/malformed output and truncation fail closed.
    private val resumed = Regex("""^\s*(?:topResumedActivity\s*=|mResumedActivity\s*:)\s*ActivityRecord\{([^\s{}]+)\s+u(\d+)\s+([A-Za-z0-9_.]+)/([^\s{}]+)(?:\s+[^{}]*)?\}\s*$""")
    private val empty = Regex("""^\s*(?:topResumedActivity\s*=|mResumedActivity\s*:)\s*null\s*$""")

    internal fun parseResumed(output: String, expectedPackage: String): ResumedActivity? {
        if (output.isBlank() || output.length >= 6000 || expectedPackage.isBlank()) return null
        val records = mutableListOf<ResumedActivity>()
        for (line in output.lineSequence().filter { it.isNotBlank() }) {
            if (empty.matches(line)) {
                if (line.trimStart().startsWith("topResumedActivity")) return null
                continue
            }
            val match = resumed.matchEntire(line) ?: return null
            val userId = match.groupValues[2].toIntOrNull() ?: return null
            records.add(ResumedActivity(userId, match.groupValues[3], match.groupValues[4], match.groupValues[1]))
        }
        // Do not assume the first resumed activity is the focused one, especially
        // in split screen or on multiple displays.
        return records.distinct().singleOrNull()?.takeIf { it.pkg == expectedPackage }
    }

    internal fun matchProfile(activity: ResumedActivity, profiles: List<ProfileBinding>): ProfileBinding? =
        profiles.filter { it.userId == activity.userId && it.serial >= 0 &&
            it.instanceId == (if (it.twin) "${activity.pkg}#clone:${it.serial}" else "${activity.pkg}#main")
        }.distinct().singleOrNull()

    // AOSP's UID range is a platform layout, not a clone marker. Validate the
    // actual UID against its public UserHandle before correlating a diagnostic ID.
    // This correlation stays a hint; no hidden API / numeric clone-ID guesses.
    private fun userId(uid: Int, handle: UserHandle): Int? =
        if (uid < 0 || UserHandle.getUserHandleForUid(uid) != handle) null else uid / 100_000

    private fun allowed(service: FdsAccessibilityService, pkg: String): Boolean {
        if (ScopedResourceContext.active() || ScreenPrivacy.isReadProtected(pkg)) return false
        val who = CageRuntime.caller()?.subject ?: Doer.now
        return CageAccess.has(service, who, app.fds.core.cage.Feature.READ) && CageAccess.has(service, who, app.fds.core.cage.Feature.ADVANCED)
    }

    /**
     * Replaces the old social-account diagnostic ONLY. No new advanced queries
     * from launch/read tools. The requested package must be the current allowed
     * window on both sides; no Root fallback, no discovery of unknown profiles.
     */
    fun profileHint(pkg: String): ProfileBinding? {
        return try {
            val service = FdsAccessibilityService.instance ?: return null
            if (!allowed(service, pkg)) return null
            val epoch = generation()
            val root = service.rootInActiveWindow ?: return null
            val before = stamp(root, epoch)
            if (before.pkg != pkg || !current(service, before)) return null
            val output = ShizukuShell.readResumedActivities() ?: return null
            val activity = parseResumed(output, pkg) ?: return null
            val bindings = mutableListOf<ProfileBinding>()
            val ownId = userId(Process.myUid(), Process.myUserHandle())
            val mainSerial = AppLaunch.currentProfileSerial(service)
            if (ownId != null && mainSerial != null) {
                bindings.add(ProfileBinding(ownId, AppLaunch.mainId(pkg), mainSerial, false))
            }
            // The legacy social account settings distinguish one main and one twin,
            // not multiple clone spaces. Never guess which of multiple twins is meant.
            val clones = AppLaunch.clones(service, pkg)
            if (clones.size == 1) {
                val clone = clones.single()
                val id = userId(clone.activity.applicationInfo.uid, clone.activity.user)
                if (id != null) bindings.add(ProfileBinding(id, clone.key.id, clone.key.serial, true))
            }
            if (!allowed(service, pkg) || !current(service, before) || !ShizukuShell.authorizedShizuku()) return null
            matchProfile(activity, bindings)
        } catch (_: Exception) { null }
    }
}
