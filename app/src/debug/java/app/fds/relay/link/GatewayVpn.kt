package app.fds.relay.link

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import org.amnezia.awg.hevtunnel.TProxyService
import java.net.*
import java.util.concurrent.atomic.*
import kotlin.concurrent.thread

/** Full TUN, excluding the relay owner to prevent recursive transport. */
class GatewayVpn : VpnService() {
    internal companion object {
        const val STOP="app.fds.gateway.STOP"
        private const val CHANNEL="fds_gateway_vpn"
        val ticket=AtomicReference<Pair<LinkRegistry.Row,Boolean>?>()
        @Volatile var state="未连接"
    }
    private var tun:ParcelFileDescriptor?=null
    private var proxy:ServerSocket?=null
    private val active=AtomicBoolean()
    private var config:java.io.File?=null
    private var nativeStarted=false
    private var job:GatewayCheck?=null
    private fun notifyState(msg:String) {
        state=msg
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"FDS Gateway",NotificationManager.IMPORTANCE_LOW))
        val stop=PendingIntent.getService(this,0,Intent(this,GatewayVpn::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(43125,Notification.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("FDS · 通用 VPN")
            .setContentText(msg).setOngoing(true).addAction(0,"停止 VPN",stop).build())
    }
    override fun onStartCommand(i:Intent?, flags:Int,id:Int):Int {
        if(i?.action==STOP){ shutdown(); return START_NOT_STICKY }
        val request=ticket.getAndSet(null)
        if(active.get()) return START_NOT_STICKY
        if(request==null || VpnService.prepare(this)!=null){ stopSelf(); return START_NOT_STICKY }
        val (row,fallback)=request
        try {
            notifyState("正在建立设备通道")
            val local=InetAddress.getByName("127.0.0.1")
            val server=ServerSocket(0,96,local)
            proxy=server
            val secret=java.util.UUID.randomUUID().toString()
            val file=java.io.File(noBackupFilesDir,"gateway-v2.yml")
            config=file
            file.writeText("""
                tunnel:
                  mtu: 1400
                  ipv4: 198.18.0.1
                  ipv6: 'fd02:2::1'
                socks5:
                  address: 127.0.0.1
                  port: ${server.localPort}
                  udp: 'tcp'
                  username: 'fds'
                  password: '$secret'
                misc:
                  log-level: warn
            """.trimIndent()+"\n")
            val device=requireNotNull(Builder().setSession("FDS Gateway")
                .addDisallowedApplication(packageName)
                .setMtu(1400)
                .addAddress("198.18.0.1",32).addAddress("fd02:2::1",128)
                .addRoute("0.0.0.0",0).addRoute("::",0)
                .addDnsServer("223.5.5.5").addDnsServer("119.29.29.29")
                .establish())
            tun=device
            TProxyService.TProxyStartService(file.absolutePath,device.fd)
            nativeStarted=true
            active.set(true)
            val checkup=GatewayCheck({
                active.get() &&
                    Devices.targets(this).any { it.id==row.id && it.pin==row.pin && it.state==LinkRegistry.State.ACTIVE }
            },true) { msg -> mainExecutor.execute { if(active.get()) notifyState(msg) } }
            job=checkup
            thread(isDaemon=true){
                var reason="通道已断"
                try {
                    val ctx=GatewayCheck.deviceContext(LinkKeys.manager(row.extra.getValue("alias")),true){
                        LinkCode.encode(it)==row.pin
                    }
                    GatewayRelay().use { relay ->
                        checkup.preferDirect(fallback,relay::close){ GatewayIce.create(applicationContext,false) }
                        val remote=relay.dial { got,gone -> Devices.dialPaired(applicationContext,row,got,gone) }
                        checkup.browserClient(remote,ctx,server,secret.toByteArray()) {
                            mainExecutor.execute { if(active.get()) notifyState("已连接 · ${checkup.route} · TCP / UDP") }
                        }
                    }
                } catch(_:DirectRequired) {
                    reason="未能直连，未使用中继"
                } catch(_:Exception) {
                    // Do not leak endpoint, headers or authentication details.
                } finally {
                    checkup.close()
                    runCatching { server.close() }
                    mainExecutor.execute { if(active.get()) notifyState("${reason}，应用流量仍阻断。停止 VPN 后恢复。") }
                }
            }
        } catch(_:Exception) { shutdown(); state="VPN 启动失败，请检查系统授权" }
        catch(_:LinkageError) { shutdown(); state="无法加载 VPN 网络组件" }
        return START_NOT_STICKY
    }
    private fun shutdown(){
        active.set(false)
        state="已停止"
        val j=job
        job=null
        thread { j?.close() }
        runCatching { proxy?.close() }
        if(nativeStarted) runCatching { TProxyService.TProxyStopService() }
        nativeStarted=false
        config?.delete()
        runCatching { tun?.close() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onRevoke(){ mainExecutor.execute { shutdown() } }
    override fun onDestroy(){ if(active.get()) shutdown(); super.onDestroy() }
}