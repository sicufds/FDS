package app.fds

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * FDS 自己有没有页面正在显示。悬浮球、授权弹窗、边缘光效是浮在别的应用上面的，不算「前台换成了 FDS」。
 */
internal object OwnScreens : Application.ActivityLifecycleCallbacks {
    private val started = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())
    @Synchronized fun visible(): Boolean = started.isNotEmpty()
    @Synchronized override fun onActivityStarted(a: Activity) { started.add(a) }
    @Synchronized override fun onActivityStopped(a: Activity) { started.remove(a) }
    @Synchronized override fun onActivityDestroyed(a: Activity) { started.remove(a) }
    override fun onActivityCreated(a: Activity, s: Bundle?) {}
    override fun onActivityResumed(a: Activity) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
}
