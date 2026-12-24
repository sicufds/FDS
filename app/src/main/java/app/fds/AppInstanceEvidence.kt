package app.fds

import java.text.Normalizer
import java.util.Locale

/**
 * Separates profile classification evidence from launch success or foreground identity.
 * System profile type has precedence. Legacy badges are only a compatibility signal;
 * UI text is never a profile credential, and neither signal grants permissions.
 */
internal object AppInstanceEvidence {
    enum class ProfileSource(val wire: String) {
        SYSTEM_TYPE("system_profile_type"),
        LEGACY_SYSTEM_BADGE("legacy_system_badge")
    }

    const val PROBE_A = "FDS-Bridge-Probe-A"
    const val PROBE_B = "FDS-Bridge-Probe-B"
    private const val CLONE_TYPE = "android.os.usertype.profile.CLONE"
    private val MARKERS = setOf(
        "分身", "应用分身", "应用双开", "双开", "应用分身版", "分身应用",
        "app twin", "twin app", "app clone", "clone app", "cloned app", "dual app", "dual apps", "clone", "cloned"
    )
    private val separators = charArrayOf(' ', '(', ')', '[', ']', ':', ',', '，', '：', '·', '-')

    private fun normalized(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

    /** Exact prefix/suffix only. A plain number, unread count, work badge, or substring is not evidence. */
    internal fun explicitCloneMarker(base: String, badged: String): String? {
        val name = normalized(base)
        val label = normalized(badged)
        if (name.isBlank() || label == name || name.length > 120 || label.length > 220) return null
        val rest = when {
            label.startsWith(name) -> label.removePrefix(name)
            label.endsWith(name) -> label.removeSuffix(name)
            else -> return null
        }.trim(*separators)
        return rest.takeIf { it in MARKERS }
    }

    internal fun fromProfile(
        sdk: Int, systemType: String?, legacyA: String?, legacyB: String?
    ): ProfileSource? {
        // On current systems an explicit non-clone or unavailable type cannot be overridden by a badge.
        if (sdk >= 35) return if (systemType == CLONE_TYPE) ProfileSource.SYSTEM_TYPE else null
        if (sdk < 30 || legacyA == null || legacyB == null) return null
        val a = explicitCloneMarker(PROBE_A, legacyA) ?: return null
        val b = explicitCloneMarker(PROBE_B, legacyB) ?: return null
        return if (a == b) ProfileSource.LEGACY_SYSTEM_BADGE else null
    }

    /** Display evidence may be administrator-customized; never treat it as a typed profile. */
    internal fun canDirectLaunch(source: ProfileSource?): Boolean = source == ProfileSource.SYSTEM_TYPE

}
