package app.fds

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.tools.screen.FdsAccessibilityService

/** Launch by an OS-attested app instance, never by position in a list of profiles. */
object AppLaunch {
    internal data class InstanceKey(val pkg: String, val serial: Long) {
        val id: String get() = "$pkg#clone:$serial"
    }
    internal data class Clone(val key: InstanceKey, val label: String, val activity: LauncherActivityInfo,
        val evidence: AppInstanceEvidence.ProfileSource)

    /**
     * System-backed record, independent of desktop and running state.
     * A record is not an authorization or proof of a foreground instance.
     */
    internal data class InstanceRecord(
        val pkg: String,
        val base: String,
        val profileSerial: Long?,
        val cloneKey: InstanceKey? = null,
        val evidence: String = "current_profile"
    ) {
        val twin: Boolean get() = cloneKey != null
        val id: String get() = cloneKey?.id ?: mainId(pkg)
        val label: String get() = if (twin) "$base（分身）" else base
    }

    /**
     * Shared discovery path for listing and resolving launch requests.
     * The caller supplies its existing package boundary; scoped callers disable profile discovery.
     * A package-specific lookup may resolve a visible clone without a visible main entry.
     * The broad list retains its existing visibility boundary.
     */
    @Suppress("DEPRECATION")
    internal fun inventory(
        c: Context, includeClones: Boolean, pkg: String? = null,
        allowed: (String) -> Boolean
    ): List<InstanceRecord> {
        if (pkg != null && !allowed(pkg)) return emptyList()
        val pm = c.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        if (pkg != null) intent.setPackage(pkg)
        val originals = try {
            pm.queryIntentActivities(intent, 0)
                .filter { (pkg == null || it.activityInfo.packageName == pkg) && allowed(it.activityInfo.packageName) }
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }.toMap()
        } catch (e: Exception) { emptyMap() }
        val serial = if (includeClones) currentProfileSerial(c) else null
        val main = originals.map { (name, label) -> InstanceRecord(name, label, serial) }
        if (!includeClones) return main.sortedBy { it.base.lowercase() }
        val twins = clones(c, pkg).filter {
            allowed(it.key.pkg) && (pkg != null || it.key.pkg in originals)
        }.map {
            InstanceRecord(it.key.pkg, originals[it.key.pkg] ?: it.label, it.key.serial, it.key, it.evidence.wire)
        }
        return (main + twins).sortedWith(compareBy({ it.base.lowercase() }, { it.twin }, { it.id }))
    }

    internal fun currentProfileSerial(c: Context): Long? = try {
        c.getSystemService(UserManager::class.java)?.getSerialNumberForUser(Process.myUserHandle())
            ?.takeIf { it >= 0 }
    } catch (e: Exception) { null }

    /** API 35 publicly exposes the profile type. Other profiles are NOT necessarily clones. */
    internal fun isCloneProfile(type: String?): Boolean = AppInstanceEvidence.fromProfile(35, type, null, null) == AppInstanceEvidence.ProfileSource.SYSTEM_TYPE
    internal fun mainId(pkg: String): String = "$pkg#main"

    internal fun selectClone(keys: List<InstanceKey>, pkg: String, id: String?): InstanceKey? {
        val matching = keys.filter { it.pkg == pkg && it.serial >= 0 }.distinctBy { it.serial }
        return if (id == null) matching.singleOrNull() else matching.singleOrNull { it.id == id }
    }

    /** Old profile-label evidence only. Enterprise-managed labels can be customized. No app inventory or launch. */
    internal fun legacyBadgeHint(c: Context): Boolean {
        if (Build.VERSION.SDK_INT !in 30..34) return false
        val la = c.getSystemService(LauncherApps::class.java) ?: return false
        val users = try { la.profiles } catch (e: Exception) { return false }
        return users.filter { it != Process.myUserHandle() }.any { user ->
            try {
                val a = c.packageManager.getUserBadgedLabel(AppInstanceEvidence.PROBE_A, user)?.toString()
                val b = c.packageManager.getUserBadgedLabel(AppInstanceEvidence.PROBE_B, user)?.toString()
                AppInstanceEvidence.fromProfile(Build.VERSION.SDK_INT, null, a, b) == AppInstanceEvidence.ProfileSource.LEGACY_SYSTEM_BADGE
            } catch (e: Exception) { false }
        }
    }

    /** Enumerate only explicitly typed, visible clone profiles; never inspect unknown profile apps. */
    internal fun clones(c: Context, pkg: String? = null): List<Clone> {
        if (Build.VERSION.SDK_INT < 35) return emptyList()
        val la = c.getSystemService(LauncherApps::class.java) ?: return emptyList()
        val um = c.getSystemService(UserManager::class.java) ?: return emptyList()
        val users = try { la.profiles } catch (e: Exception) { return emptyList() }
        return users.filter { it != Process.myUserHandle() }.flatMap { user ->
            try {
                val evidence = AppInstanceEvidence.fromProfile(Build.VERSION.SDK_INT, la.getLauncherUserInfo(user)?.userType, null, null)
                if (!AppInstanceEvidence.canDirectLaunch(evidence)) emptyList()
                else {
                    val serial = um.getSerialNumberForUser(user)
                    if (serial < 0) emptyList()
                    else la.getActivityList(pkg, user).filter { it.user == user && (pkg == null || it.componentName.packageName == pkg) }
                        .sortedBy { it.componentName.flattenToString() }
                        .map { Clone(InstanceKey(it.componentName.packageName, serial), it.label.toString(), it, checkNotNull(evidence)) }
                }
            } catch (e: Exception) { emptyList() }
        }.distinctBy { it.key }.sortedWith(compareBy({ it.key.pkg }, { it.key.serial }))
    }

    /** Used by the stale-element tap guard, not by instance discovery. */
    internal fun isSystemHome(c: Context, pkg: String): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = c.packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        val flags = info?.applicationInfo?.flags ?: 0
        pkg.isNotBlank() && info?.packageName == pkg && (flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
            android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    } catch (e: Exception) { false }

    /** Multiple launcher activities in ONE profile do not mean app cloning. */
    fun hasTwin(c: Context, pkg: String): Boolean = clones(c, pkg).any { it.evidence == AppInstanceEvidence.ProfileSource.SYSTEM_TYPE }

    fun launch(c: Context, pkg: String, twin: Boolean): Boolean = launchInstance(c, pkg, twin, null)

    internal fun launchInstance(c: Context, pkg: String, twin: Boolean, id: String?): Boolean {
        val la = c.getSystemService(LauncherApps::class.java)
        if (twin) {
            val entries = clones(c, pkg).filter { AppInstanceEvidence.canDirectLaunch(it.evidence) }
            val key = selectClone(entries.map { it.key }, pkg, id) ?: return false
            val pick = entries.firstOrNull { it.key == key } ?: return false
            // A missing/disallowed clone must never fall back to the original.
            return try {
                la?.startMainActivity(pick.activity.componentName, pick.activity.user, null, null) ?: return false
                true
            } catch (e: Exception) { false }
        }
        if (id != null && id != mainId(pkg)) return false
        // Explicitly target the caller's own profile, independent of list order.
        val current = Process.myUserHandle()
        val entry = try {
            val preferred = c.packageManager.getLaunchIntentForPackage(pkg)?.component
            val entries = la?.getActivityList(pkg, current).orEmpty().filter { it.user == current && it.componentName.packageName == pkg }
            entries.firstOrNull { it.componentName == preferred } ?: entries.sortedBy { it.componentName.flattenToString() }.firstOrNull()
        } catch (e: Exception) { null }
        if (entry != null) {
            return try { la?.startMainActivity(entry.componentName, current, null, null) ?: return false; true }
            catch (e: Exception) { false }
        }
        // Compatibility with launchables not exposed through LauncherApps in the current profile.
        // This is ONLY a main-profile launch request; a vendor chooser may still appear.
        val intent = c.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        if (intent.component?.packageName != pkg) return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { c.startActivity(intent); true } catch (e: Exception) { false }
    }

    private fun collectTexts(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (n == null || depth > 20 || out.size > 80) return
        if (!(n.text ?: n.contentDescription).isNullOrBlank()) out.add(n)
        for (i in 0 until n.childCount) collectTexts(n.getChild(i), out, depth + 1)
    }

    /** 当前窗口里看得见的文字（最多 20 条），给 AI 看。 */
    fun windowTexts(service: FdsAccessibilityService): String {
        val root = service.rootInActiveWindow ?: return ""
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectTexts(root, nodes)
        return nodes.filter { it.isVisibleToUser && !it.isPassword }
            .map { (it.text ?: it.contentDescription).toString().trim() }
            .filter { it.isNotEmpty() }.take(20).joinToString(" | ")
    }

    /** 启动后等一会儿（约 2.5 秒）。应用到了前台返回 null；没到前台就返回窗口文字，由 AI 看着屏幕自己选。 */
    fun awaitApp(c: Context, pkg: String): String? {
        val service = FdsAccessibilityService.instance ?: return null
        for (t in 0 until 6) {
            Thread.sleep(400)
            if (service.rootInActiveWindow?.packageName?.toString() == pkg) return null
        }
        val texts = windowTexts(service)
        return if (texts.isEmpty()) null else texts
    }
}
