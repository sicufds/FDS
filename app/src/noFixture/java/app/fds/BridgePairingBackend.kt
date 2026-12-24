package app.fds

import app.fds.core.isolation.BridgeLocalControl

internal object BridgePairingBackend {
    const val enabled = false
    val worker: ((BridgeLocalControl.Submission) -> Unit)? = null
}
