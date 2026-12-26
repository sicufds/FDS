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

/** No intent arguments. No remote dispatcher. Local biometric approval only. */
class GatewayActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var relayAllowed:CheckBox
    private lateinit var address: EditText
    private var current: AtomicBoolean? = null
    @Volatile private var running: GatewayCheck? = null

    private val protection = Any()
    override fun onStart() {
        super.onStart()
        app.fds.core.kernel.SelfGuard.enter(protection)
    }
    override fun onStop() {
        app.fds.core.kernel.SelfGuard.leave(protection)
        super.onStop()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36,60,36,36)
        }
        setContentView(ScrollView(this).apply {
            setOnApplyWindowInsetsListener { v, insets ->
                val bars=insets.getInsets(android.view.WindowInsets.Type.systemBars())
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom)
                insets
            }
            addView(column)
        })
        fun label(s:String) = TextView(this).apply { text=s; textSize=17f; column.addView(this) }
        fun button(s:String, action:()->Unit) = column.addView(Button(this).apply {
            text=s
            filterTouchesWhenObscured=true
            setOnClickListener { action() }
        })
        label("网络共享 · VPN（测试功能）\n仅允许自己信任的设备。对方上网会使用你的公网 IP 和流量。提供出口期间请保持此页打开。")
        status=label(GatewayVpn.state)
        button("停止出口和 VPN") {
            stopCheck()
            stopService(android.content.Intent(this,GatewayVpn::class.java))
        }
        label("通用 VPN · 当前用户下除 FDS 外的应用共用另一台手机的 Wi-Fi 公网出口。支持 TCP、UDP 和 DNS。DNS 默认经出口访问 223.5.5.5 和 119.29.29.29。出口需保持前台，连接持续到停止或断开。")
        label("优先 P2P 直连 · 两端需更新。配对设备会交换网络地址，并通过 Cloudflare STUN 探测公网地址。直连建立后，中继不转发上网数据。")
        val prefs=getSharedPreferences("gateway_route",MODE_PRIVATE)
        relayAllowed=CheckBox(this).apply {
            text="直连失败时允许中继（两端均同意才启用，消耗服务器流量）"
            filterTouchesWhenObscured=true
            isChecked=prefs.getBoolean("fallback",false)
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean("fallback",enabled).apply()
                status.text="下次连接生效"
            }
            column.addView(this)
        }
        for (r in rows(true)) button("出口端 · 允许公网出口 · ${r.name}") { startCheck(r,true,true) }
        for (r in rows(false)) button("使用端 · 启用通用 VPN · ${r.name}") {
            val consent=VpnService.prepare(this)
            if(consent!=null) {
                status.text="批准系统 VPN 后请再次点启用"
                startActivity(consent)
            } else startCheck(r,false,true)
        }
        button("查询使用端 VPN 状态") { if(current==null) status.text=GatewayVpn.state }
        if (app.fds.BuildConfig.DEBUG) {
        label("单次网络诊断")
        label("国内手机 · 允许下列设备一次连接 www.12315.cn:443。留空用中转，填 LAN 用局域网。仅 Wi-Fi，等待 5 分钟，连接最长 30 秒，合计 1 MiB。")
        for (r in rows(true)) button("授权一次 · ${r.name} · ${r.pin.take(8)}") { startCheck(r,true) }
        label("海外手机 · 留空走 FDS 中转，或填出口局域网 IPv4")
        address=EditText(this).apply { hint="留空使用中转"; column.addView(this) }
        for (r in rows(false)) button("检查 · ${r.name} · ${r.pin.take(8)}") { startCheck(r,false) }
        }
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
    private fun startCheck(row:LinkRegistry.Row, exit:Boolean, browser:Boolean=false) {
        if(current!=null) return
        val fallback=relayAllowed.isChecked
        val prompt=android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle(if(browser) (if(exit) "允许通用公网出口" else "启用通用 VPN") else if(exit) "允许一次 12315 出口检查" else "通过配对手机检查 12315")
            .setSubtitle("${row.pin.take(12)} · "+if(!browser) "诊断" else if(fallback) "直连优先，允许中继" else "仅直连")
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build()
        prompt.authenticate(android.os.CancellationSignal(),mainExecutor,
            object:android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result:android.hardware.biometrics.BiometricPrompt.AuthenticationResult) {
                    status.postDelayed({
                        if(!isFinishing && !isDestroyed && hasWindowFocus()) runCheck(row,exit,browser,fallback)
                        else status.text="请回到前台重试"
                    },500)
                }
                override fun onAuthenticationError(code:Int,msg:CharSequence) { status.text=msg }
            })
    }
    private fun runCheck(row:LinkRegistry.Row, exit:Boolean, browser:Boolean, fallback:Boolean) {
        if(browser && !exit) {
            if(VpnService.prepare(this)!=null) return
            GatewayVpn.ticket.set(row to fallback)
            try {
                startForegroundService(android.content.Intent(this,GatewayVpn::class.java))
                status.text="请查询 VPN 状态，连接后可切换到其他应用"
            } catch(_:Exception){ GatewayVpn.ticket.set(null); status.text="无法启动 VPN" }
            return
        }
        if(current!=null) return
        val active=AtomicBoolean(true)
        current=active
        val ip=if(browser) "" else address.text.toString().trim()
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
                val subject=app.fds.Principals.deviceId(row.id)
                val generation=app.fds.CageAccess.generation(subject)
                val policy=app.fds.core.cage.CageNetworkPolicy
                val effects=setOf(app.fds.core.cage.CageNetworkPolicy.Effect.NETWORK)
                var checkedAt=-1000L
                val policyLock=Any()
                fun allowed():Boolean = synchronized(policyLock) {
                    if(!exit) return@synchronized true
                    if(!app.fds.relay.pair.PairingHost.devices(this) ||
                        app.fds.CageAccess.generation(subject)!=generation) return@synchronized false
                    val now=SystemClock.elapsedRealtime()
                    if(now-checkedAt<500L) return@synchronized true
                    val snapshot=app.fds.CageAccess.snapshot(this,subject,provider=app.fds.core.cage.Cage.PAIRED)
                    val pass=policy.check(snapshot,effects)==app.fds.core.cage.CageNetworkPolicy.Decision.PASS_TO_CORE
                    if(pass) checkedAt=now
                    pass
                }
                if(exit) show("请检查 Wi-Fi、设备控制开关和该设备的联网权限")
                fun live()=active.get() && allowed() && (browser || SystemClock.elapsedRealtime()<until) && cm.activeNetwork==net &&
                    (!exit || wifi()) && rows(exit).any { it.id==row.id && it.pin==row.pin }
                check(live())
                val alias=if(exit) LinkKeys.EXECUTOR else row.extra.getValue("alias")
                val ctx=GatewayCheck.deviceContext(LinkKeys.manager(alias),!exit) { LinkCode.encode(it)==row.pin }
                GatewayRelay().use { relay ->
                GatewayCheck(::live,browser,::show).use { checkup ->
                    check(active.get())
                    running=checkup
                    if(exit) {
                        val props=requireNotNull(cm.getLinkProperties(net))
                        val local=if(browser) InetAddress.getLoopbackAddress() else props.linkAddresses.map { it.address }.first { it is Inet4Address && !it.isLinkLocalAddress }
                        val listen=if(ip.isEmpty()) InetSocketAddress(InetAddress.getLoopbackAddress(),0)
                            else InetSocketAddress(local,GatewayCheck.PORT)
                        fun dial(host:String,socket:Socket) {
                            val answers=net.getAllByName(host).filterIsInstance<Inet4Address>()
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
                        if(browser) {
                            checkup.preferDirect(fallback,relay::close){ GatewayIce.create(applicationContext,true) }
                            checkup.browserExit(ctx,{
                                relay.waitForClient(it)
                                show("公网出口等待连接，请保持本页打开")
                            },object:GatewayBrowser.Egress {
                                private fun checkTarget(dst:InetSocketAddress){
                                    check(live() && GatewayBrowser.publicIp(dst.address))
                                    val links=cm.allNetworks.map { requireNotNull(cm.getLinkProperties(it)) }
                                    check(links.none { lp ->
                                        lp.linkAddresses.any { it.address==dst.address } ||
                                        lp.routes.any { !it.isDefaultRoute && it.matches(dst.address) }
                                    })
                                }
                                override fun tcp(s:Socket,remote:InetSocketAddress){
                                    checkTarget(remote)
                                    net.bindSocket(s)
                                    check(live())
                                    s.connect(remote,10000)
                                }
                                override fun udp(s:DatagramSocket,remote:InetSocketAddress){
                                    checkTarget(remote)
                                    net.bindSocket(s)
                                    check(live())
                                    s.connect(remote)
                                }
                            })
                        } else {
                            checkup.serve(listen,ctx,{
                            if(ip.isEmpty()) {
                                relay.waitForClient(it)
                                show("等待 FDS 中转，请保持设备连接服务在线")
                            } else show("等待配对设备 · ${local.hostAddress} · 端口 $it")
                        }) { socket -> dial(GatewayCheck.HOST,socket) }
                            }
                        if(ip.isEmpty() && !browser) relay.awaitDrain()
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
            } } catch(e:DirectRequired) { "无法直连，未使用中继流量。请检查两端网络和版本。" } catch(e:Exception) { "未完成 · $phase · ${e.javaClass.simpleName}" }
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