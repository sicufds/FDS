package app.fds

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.fds.core.kernel.SelfGuard

/** 放在能改权限的页面里：页面可见期间，AI 不能点击或输入。切到后台即解除。 */
@Suppress("DEPRECATION")
@Composable
internal fun ProtectSelf() {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val token = Any()
        val watch = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> SelfGuard.enter(token)
                Lifecycle.Event.ON_STOP -> SelfGuard.leave(token)
                else -> {}
            }
        }
        owner.lifecycle.addObserver(watch)
        onDispose { owner.lifecycle.removeObserver(watch); SelfGuard.leave(token) }
    }
}
