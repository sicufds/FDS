package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.BridgeForeground

internal object PairingScreenGuard {
    private val marker = Regex(
        """配对码|配對碼|无线调试|無線偵錯|wireless debugging|pairing code|codice di accoppiamento|debug wireless|(?:\p{Nd}[\s\p{Cf}-]*){6}""",
        RegexOption.IGNORE_CASE
    )
    fun sensitive(text: CharSequence) = marker.containsMatchIn(text)

    fun safeTree(root: AccessibilityNodeInfo): Boolean {
        val pkg = root.packageName?.toString() ?: return false
        if (!ScreenPrivacy.settingsPackage(pkg)) return true
        var left = 400
        fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (--left < 0 || depth > 30 || node.childCount > left) return false
            for (value in listOf(node.text, node.contentDescription, node.hintText, node.stateDescription)) {
                if (value != null && (value.length > 2048 || sensitive(value))) return false
            }
            for (i in 0 until node.childCount) {
                if (!visit(node.getChild(i) ?: return false, depth + 1)) return false
            }
            return true
        }
        return visit(root, 0)
    }

    // Display-wide OCR is unsafe when another application shares the screen.
    // No request for additional accessibility permissions.
    fun captureWindow(service: AccessibilityService): BridgeForeground.WindowStamp? {
        return try {
            val epoch = BridgeForeground.generation()
            val root = service.rootInActiveWindow ?: return null
            val stamp = BridgeForeground.stamp(root, epoch)
            if (stamp.pkg.isBlank() || stamp.windowId < 0 || ScreenPrivacy.settingsPackage(stamp.pkg) ||
                ScreenPrivacy.isReadProtected(stamp.pkg)) return null
            val rect = android.graphics.Rect()
            root.getBoundsInScreen(rect)
            app.fds.side.SideScreen.current()?.let { side ->
                val whole = android.graphics.Rect(0, 0, side.metrics.widthPixels, side.metrics.heightPixels)
                return if (!rect.contains(whole) || epoch != BridgeForeground.generation()) null else stamp
            }
            val metrics = service.getSystemService(android.view.WindowManager::class.java)
                ?.maximumWindowMetrics ?: return null
            val bounds = android.graphics.Rect(metrics.bounds)
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            // Rect.inset 的四边写法要 Android 12 才有
            bounds.set(bounds.left + insets.left, bounds.top + insets.top, bounds.right - insets.right, bounds.bottom - insets.bottom)
            if (bounds.isEmpty || !rect.contains(bounds) || epoch != BridgeForeground.generation()) null else stamp
        } catch (_: Exception) { null }
    }
}
