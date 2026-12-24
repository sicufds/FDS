package app.fds

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.NetworkInterface

/** A hint for manual confirmation, never a network destination. */
@Suppress("DEPRECATION")
internal class BridgePortDiscovery(
    private val manager: NsdManager,
    private var result: ((Int?) -> Unit)?
) : NsdManager.DiscoveryListener {
    private val main = Handler(Looper.getMainLooper())
    private var candidate: String? = null
    private var port: Int? = null
    private var started = false

    fun start() {
        main.postDelayed({ finish(null) }, 8000)
        try { manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, this) }
        catch (_: Exception) { finish(null) }
    }

    fun cancel() { result = null; stop() }

    private fun stop() {
        // A late onDiscoveryStarted must still run so it can stop discovery.
        if (started) {
            started = false
            runCatching { manager.stopServiceDiscovery(this) }
        }
    }

    private fun finish(value: Int?) {
        val deliver = result ?: return
        cancel()
        deliver(value)
    }

    override fun onDiscoveryStarted(type: String) {
        main.post {
            started = true
            if (result == null) stop()
        }
    }
    override fun onStartDiscoveryFailed(type: String, error: Int) { main.post { finish(null) } }
    override fun onStopDiscoveryFailed(type: String, error: Int) { main.post { finish(null) } }
    override fun onDiscoveryStopped(type: String) { main.post { finish(null) } }
    override fun onServiceLost(info: NsdServiceInfo) { main.post { finish(null) } }

    override fun onServiceFound(info: NsdServiceInfo) {
        main.post {
            if (result == null) return@post
            if (info.serviceType.trim('.') != TYPE.trim('.') || candidate != null ||
                info.serviceName.isNullOrBlank()) {
                finish(null)
                return@post
            }
            candidate = info.serviceName
            try {
                manager.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, error: Int) { main.post { finish(null) } }
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        val address = s.host
                        val local = runCatching {
                            address != null && !address.isLoopbackAddress && !address.isAnyLocalAddress &&
                                !address.isMulticastAddress && NetworkInterface.getByInetAddress(address)?.isUp == true
                        }.getOrDefault(false)
                        main.post {
                            if (result != null) {
                                if (!local || s.serviceName != candidate || s.port !in 1024..65535) finish(null)
                                else {
                                    port = s.port
                                    main.postDelayed({ finish(port) }, 1200)
                                }
                            }
                        }
                    }
                })
            } catch (_: Exception) { finish(null) }
        }
    }

    companion object { private const val TYPE = "_adb-tls-pairing._tcp." }
}
