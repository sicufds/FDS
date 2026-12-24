package app.fds.launcher

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.NetworkInterface

/**
 * 在广播里找这台手机自己的无线调试端口。只取端口号，之后只连回环地址；局域网里别的设备发来的跳过。
 * 只在主线程用；result 只回一次，时间到了还没找到就是空。
 */
@Suppress("DEPRECATION")
internal class PortFinder(private val nsd: NsdManager, pairing: Boolean, private val limitMs: Long, private var result: ((Int?) -> Unit)?) : NsdManager.DiscoveryListener {
    private val main = Handler(Looper.getMainLooper()); private val type = if (pairing) "_adb-tls-pairing._tcp" else "_adb-tls-connect._tcp"
    private val queue = ArrayDeque<NsdServiceInfo>(); private var busy = false; private var on = false

    fun start() { main.postDelayed({ finish(null) }, limitMs); try { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, this) } catch (_: Exception) { finish(null) } }
    fun cancel() { result = null; if (on) { on = false; try { nsd.stopServiceDiscovery(this) } catch (_: Exception) { } } }
    private fun finish(port: Int?) { val r = result ?: return; cancel(); r(port) }

    override fun onDiscoveryStarted(t: String) { main.post { on = true; if (result == null) cancel() } }
    override fun onStartDiscoveryFailed(t: String, error: Int) { main.post { finish(null) } }
    override fun onStopDiscoveryFailed(t: String, error: Int) {}
    override fun onDiscoveryStopped(t: String) {}
    override fun onServiceLost(info: NsdServiceInfo) {}
    override fun onServiceFound(info: NsdServiceInfo) { main.post { queue.add(info); next() } }

    /** 系统一次只能查一个。 */
    private fun next() {
        if (busy || result == null) return; val one = queue.removeFirstOrNull() ?: return; busy = true
        try { nsd.resolveService(one, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, error: Int) { main.post { busy = false; next() } }
            override fun onServiceResolved(s: NsdServiceInfo) {
                val mine = try { s.host?.let { !it.isLoopbackAddress && NetworkInterface.getByInetAddress(it)?.isUp == true } == true && s.port in 1024..65535 } catch (_: Exception) { false }
                main.post { busy = false; if (mine) finish(s.port) else next() }
            }
        }) } catch (_: Exception) { busy = false; next() }
    }
}
