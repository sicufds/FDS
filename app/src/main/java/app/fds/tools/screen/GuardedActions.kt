package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.update.confirmationGate

internal fun AccessibilityNodeInfo.guardedAction(action: Int, args: Bundle? = null): Boolean {
    if (app.fds.side.SideScreen.display == 0) HeldFingers.letGo("又做了别的屏幕操作")
    // 权限页面或授权弹窗可见时不代点，覆盖脚本和计划里的步骤
    return if (app.fds.core.kernel.SelfGuard.active() || !app.fds.CageRuntime.touchAllowed() ||
        !app.fds.CageRuntime.nodeAllowed(packageName?.toString())) false else confirmationGate.input(false) {
        if (args == null) performAction(action) else performAction(action, args)
    }
}

internal fun AccessibilityService.guardedGlobalAction(action: Int): Boolean {
    // 系统的返回、桌面都是对用户的屏幕说的
    if (app.fds.side.SideScreen.display != 0) {
        if (action != AccessibilityService.GLOBAL_ACTION_BACK) throw app.fds.core.tool.ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "你自己的屏幕上没有桌面、最近任务和通知栏。换应用就直接打开它")
        return confirmationGate.input(false) { app.fds.side.SideScreen.back() }
    }
    HeldFingers.letGo("又做了别的屏幕操作")
    return confirmationGate.input(false) { performGlobalAction(action) }
}
