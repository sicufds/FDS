package app.fds

import app.fds.core.isolation.BridgeLocalControl

internal object BridgePairingBackend {
    const val enabled = true
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    val worker: ((BridgeLocalControl.Submission) -> Unit)? = { item ->
        io.execute { app.fds.core.isolation.LocalAdbPairing.run(item) }
    }
}
