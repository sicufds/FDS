package app.fds.relay.link

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import android.system.OsConstants
import java.net.*
import java.util.concurrent.atomic.*
import kotlin.concurrent.thread

/** Debug only. Requires Chrome to honor Android's HTTP proxy. Unproxied packets stay in TUN. */
class GatewayVpn : VpnService() {
    internal companion object {
        const val CHROME="com.android.chrome"
        const val STOP="app.fds.gateway.STOP"
        private const val CHANNEL="fds_gateway_debug"
        val ticket=AtomicReference<LinkRegistry.Row?>()
        @Volatile var state="未连接"
    }
    private var tun:ParcelFileDescriptor?=null
    private var proxy:ServerSocket?=null
    private val active=AtomicBoolean()
    private var job:GatewayCheck?=null
    private fun notifyState(msg:String) {
        state=msg
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"FDS 12315",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,0,Intent(this,GatewayVpn::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(43125,Notification.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("FDS · Chrome 专用 VPN")
            .setContentText(msg).setOngoing(true).addAction(0,"停止 VPN",stop).build())
    }
    override fun onStartCommand(i:Intent?, flags:Int,id:Int):Int {
        if(i?.action==STOP){ shutdown(); return START_NOT_STICKY }
        val row=ticket.getAndSet(null)
        if(active.get()) return START_NOT_STICKY
        if(row==null){ stopSelf(); return START_NOT_STICKY }
        try {
            notifyState("正在建立受限连接")
            val uid=packageManager.getApplicationInfo(CHROME,0).uid
            val local=InetAddress.getByName("127.0.0.1")
            val server=ServerSocket(0,12,local)
            proxy=server
            tun=requireNotNull(Builder().setSession("FDS · 12315")
                .addAllowedApplication(CHROME)
                .addAddress("192.0.2.1",32).addAddress("2001:db8::1",128)
                .addRoute("0.0.0.0",0).addRoute("::",0)
                .addDnsServer("192.0.2.2")
                .setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1",server.localPort)).establish())
            active.set(true)
            val until=SystemClock.elapsedRealtime()+300000L
            val cm=getSystemService(ConnectivityManager::class.java)
            val checkup=GatewayCheck({
                active.get() && SystemClock.elapsedRealtime()<until &&
                    Devices.targets(this).any { it.id==row.id && it.pin==row.pin && it.state==LinkRegistry.State.ACTIVE }
            },true) {}
            job=checkup
            thread(isDaemon=true){
                try {
                    val ctx=GatewayCheck.deviceContext(LinkKeys.manager(row.extra.getValue("alias")),true){
                        LinkCode.encode(it)==row.pin
                    }
                    GatewayRelay().use { relay ->
                        val remote=relay.dial { got,gone -> Devices.dialPaired(applicationContext,row,got,gone) }
                        checkup.browserClient(remote,ctx,server,{ s ->
                            cm.getConnectionOwnerUid(OsConstants.IPPROTO_TCP,
                                s.remoteSocketAddress as InetSocketAddress,s.localSocketAddress as InetSocketAddress)==uid
                        }) {
                            mainExecutor.execute { if(active.get()) notifyState("已连接 · 请在 Chrome 打开 www.12315.cn") }
                        }
                    }
                } catch(_:Exception) {
                    // Do not leak endpoint, headers or authentication details.
                } finally {
                    checkup.close()
                    runCatching { server.close() }
                    mainExecutor.execute { if(active.get()) notifyState("通道已断，Chrome 流量仍阻断。停止 VPN 后恢复。") }
                }
            }
        } catch(_:Exception) { shutdown(); state="VPN 启动失败，请检查 Chrome 和系统授权" }
        return START_NOT_STICKY
    }
    private fun shutdown(){
        active.set(false)
        state="已停止"
        val j=job
        job=null
        thread { j?.close() }
        runCatching { proxy?.close() }
        runCatching { tun?.close() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onRevoke(){ mainExecutor.execute { shutdown() } }
    override fun onDestroy(){ if(active.get()) shutdown(); super.onDestroy() }
}