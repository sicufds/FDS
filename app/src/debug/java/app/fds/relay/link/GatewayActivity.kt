package app.fds.relay.link

import android.app.Activity
import android.net.*
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.*
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** No intent arguments. No remote dispatcher. Foreground-only manual debug check. */
class GatewayActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var address: EditText
    private var current: AtomicBoolean? = null
    @Volatile private var running: GatewayCheck? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36,60,36,36)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        fun label(s:String) = TextView(this).apply { text=s; textSize=17f; column.addView(this) }
        fun button(s:String, action:()->Unit) = column.addView(Button(this).apply {
            text=s
            filterTouchesWhenObscured=true
            setOnClickListener { action() }
        })
        label("FDS · 网络出口实验 P0\n仅调试，需已配对且双方地址可达。离开页面即停止。")
        status=label("尚未连接")
        button("立即停止") { stopCheck() }
        label("国内手机 · 允许下列设备一次连接 www.12315.cn:443。留空用中转，填 LAN 用局域网。仅 Wi-Fi，等待 5 分钟，连接最长 30 秒，合计 1 MiB。")
        for (r in rows(true)) button("授权一次 · ${r.name} · ${r.pin.take(8)}") { startCheck(r,true) }
        label("海外手机 · 留空走 FDS 中转，或填出口局域网 IPv4")
        address=EditText(this).apply { hint="留空使用中转"; column.addView(this) }
        for (r in rows(false)) button("检查 · ${r.name} · ${r.pin.take(8)}") { startCheck(r,false) }
        label("没有设备按钮时，请先在 FDS 多设备页面完成配对和首次连接。")
    }
    private fun rows(exit:Boolean) = (if(exit) Devices.controllers(this) else Devices.targets(this))
        .filter { it.state == LinkRegistry.State.ACTIVE }

    override fun onPause() {
        stopCheck()
        super.onPause()
    }
    private fun stopCheck() {
        current?.set(false)
        current=null
        val old=running
        running=null
        if(old!=null) thread { old.close() }
        status.text="已停止"
    }
    private fun startCheck(row:LinkRegistry.Row, exit:Boolean) {
        if(current!=null) return
        val prompt=android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle(if(exit) "允许一次 12315 出口检查" else "通过配对手机检查 12315")
            .setSubtitle("配对公钥标识 · ${row.pin.take(12)}")
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(android.os.CancellationSignal(),mainExecutor,
            object:android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result:android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                    status.postDelayed({
                        if(!isFinishing && !isDestroyed && hasWindowFocus()) runCheck(row,exit)
                        else status.text="请回到前台重试"
                    },500)
                }
                override fun onAuthenticationError(code:Int,msg:CharSequence) { status.text=msg }
            })
    }
    private fun runCheck(row:LinkRegistry.Row, exit:Boolean) {
        if(current!=null) return
        val active=AtomicBoolean(true)
        current=active
        val ip=address.text.toString().trim()
        val until=SystemClock.elapsedRealtime()+300000L
        status.text="准备中"
        thread {
            var phase="检查配对和网络"
            fun show(s:String) {
                phase=s
                runOnUiThread { if(current===active) status.text=s }
            }
            val result=try {
                val cm=getSystemService(ConnectivityManager::class.java)
                val net=requireNotNull(cm.activeNetwork)
                fun wifi()=cm.getNetworkCapabilities(net)?.run {
                    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                } == true
                fun live()=active.get() && SystemClock.elapsedRealtime()<until && cm.activeNetwork==net &&
                    (!exit || wifi()) && rows(exit).any { it.id==row.id && it.pin==row.pin }
                check(live())
                val alias=if(exit) LinkKeys.EXECUTOR else row.extra.getValue("alias")
                val ctx=GatewayCheck.deviceContext(LinkKeys.manager(alias),!exit) { LinkCode.encode(it)==row.pin }
                GatewayRelay().use { relay ->
                GatewayCheck(::live,::show).use { checkup ->
                    check(active.get())
                    running=checkup
                    if(exit) {
                        val props=requireNotNull(cm.getLinkProperties(net))
                        val local=props.linkAddresses.map { it.address }.first { it is Inet4Address && !it.isLinkLocalAddress }
                        val listen=if(ip.isEmpty()) InetSocketAddress(InetAddress.getLoopbackAddress(),0)
                            else InetSocketAddress(local,GatewayCheck.PORT)
                        checkup.serve(listen,ctx,{
                            if(ip.isEmpty()) {
                                relay.waitForClient(it)
                                show("等待 FDS 中转，请保持设备连接服务在线")
                            } else show("等待配对设备 · ${local.hostAddress} · 端口 $it")
                        }) { socket ->
                            val answers=net.getAllByName(GatewayCheck.HOST).filterIsInstance<Inet4Address>()
                            val links=cm.allNetworks.map { requireNotNull(cm.getLinkProperties(it)) }
                            check(answers.isNotEmpty() && answers.all { addr ->
                                GatewayCheck.publicV4(addr) && links.none { lp ->
                                    lp.linkAddresses.any { it.address==addr } ||
                                    lp.routes.any { !it.isDefaultRoute && it.matches(addr) }
                                }
                            })
                            check(live())
                            net.bindSocket(socket)
                            check(live())
                            socket.connect(InetSocketAddress(answers.first(),443),10000)
                        }
                        "转发结束，请在请求端查看结果"
                    } else {
                        val endpoint=if(ip.isEmpty()) {
                            show("连接 FDS 中转")
                            relay.dial { got,gone -> Devices.dialPaired(applicationContext,row,got,gone) }
                        } else {
                        val peer=InetAddresses.parseNumericAddress(ip)
                        require(peer is Inet4Address && !peer.isLoopbackAddress && !peer.isAnyLocalAddress && !peer.isMulticastAddress)
                        InetSocketAddress(peer,GatewayCheck.PORT)
                        }
                        val code=checkup.request(endpoint,ctx)
                        "站点 HTTP $code · 未检查拦截页内容"
                    }
                }
            } } catch(e:Exception) { "未完成 · $phase · ${e.javaClass.simpleName}" }
            runOnUiThread {
                if(current===active) {
                    status.text=result
                    running=null
                    current=null
                }
            }
        }
    }
}