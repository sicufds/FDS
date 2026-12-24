package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.update.confirmationGate

internal fun AccessibilityNodeInfo.guardedAction(action: Int, args: Bundle? = null): Boolean =
    // 权限页面或授权弹窗可见时不代点，覆盖脚本和计划里的步骤
    if (app.fds.core.kernel.SelfGuard.active() || !app.fds.CageRuntime.touchAllowed() ||
        !app.fds.CageRuntime.nodeAllowed(packageName?.toString())) false else confirmationGate.input(false) {
        if (args == null) performAction(action) else performAction(action, args)
    }

internal fun AccessibilityService.guardedGlobalAction(action: Int): Boolean =
    confirmationGate.input(false) { performGlobalAction(action) }
