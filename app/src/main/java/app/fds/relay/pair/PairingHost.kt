package app.fds.relay.pair

import android.content.Context
import app.fds.relay.DeviceTrustKey
import app.fds.relay.ExternalPairing
import app.fds.relay.LinkKeeper
import app.fds.relay.RelayLogic
import app.fds.relay.RelayV3Transport
import app.fds.relay.link.Devices

/**
 * 配对登录：开关 [KEY] 打开时连中转站的 v3 通道。外部 AI 只有这一种接入方式。
 * 收回某个配对时，它的「以后都允许」一并删除。
 */
object PairingHost {
    const val KEY = "relay_v3_test"
    const val TEST_HOST = "fds-pair.anan2007102199.workers.dev"
    @Volatile private var transport: RelayV3Transport? = null
    private var launch: Any? = null
    @Volatile var state = "未开启"
        private set(v) { field = v; app.fds.relay.RelayService.refresh() }

    /** 给人看的状态。连上中转站不等于能做事：执行服务没起来时，对方发来的操作做不了。 */
    val shown: String get() = if (state == "已连接" && PairedTools.host == null) "已连接，执行服务未就绪" else state

    /** 外部 AI 能不能连进来。 */
    fun on(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY, false)
    /** 其他手机能不能控制这台。两样共用一条到中转站的连接，各开各的。 */
    fun devices(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(app.fds.relay.link.Devices.KEY, false)
    fun wanted(c: Context) = on(c) || devices(c)
    /** 现在这条连接是按哪几样开的。 */
    private var mode = false to false

    @Synchronized fun sync(c: Context) {
        if (wanted(c)) {
            if ((transport != null || launch != null) && mode != (on(c) to devices(c))) stop()
            start(c); LinkKeeper.guard(c)
            try { app.fds.relay.RelayService.start(c) } catch (e: Exception) { if (PairedTools.host == null) try { (c.applicationContext as app.fds.FdsApp).log.add("【AI 连接】执行服务未能启动，稍后重试：" + (e.message ?: e.javaClass.simpleName).take(80)) } catch (_: Exception) { } }
        } else {
            stop()
            LinkKeeper.disarm(c)
            app.fds.relay.RelayService.stop(c)
        }
    }

    /** 服务被系统重启以后接着连：以前只有打开 FDS 才会连，半夜被关掉就一直断到早上。已经在连的什么都不做。 */
    @Synchronized fun resume(c: Context) { if (wanted(c)) start(c) }

    @Synchronized private fun start(c: Context) {
        transport?.let { t -> Thread { t.nudge() }.start(); return }
        // 正在启动就别再开一条：更新后系统广播和打开界面几乎同时到，曾经开出两条连接，
        // 各拿各的钥匙、互相把对方踢下线，表现为频繁断线和反复要求登录
        if (launch != null) return
        val mine = Any()
        launch = mine
        val (ai, phones) = (on(c) to devices(c)).also { mode = it }
        watchNetwork(c.applicationContext)
        val app = c.applicationContext
        state = "正在启动…"
        Thread {
            try {
                // 配对登录走 fds-pair 中转站
                val origin = "https://" + TEST_HOST
                val resource = origin + "/mcp-v3/" + DeviceTrustKey.deviceId()
                val core = (app as app.fds.FdsApp).core.coordinator
                val bridge = if (ai) PairingBridge.create(app, resource, VerifiedTools.onPhone(app, core)) else null
                val t = RelayV3Transport(origin, bridge ?: RelayV3Transport.Reject, if (phones) Devices.host(app) else null, onState = { if (it != state) try { (app as app.fds.FdsApp).log.add("【AI 连接】$it") } catch (_: Exception) { }; state = it; LinkKeeper.arm(app, it == "已连接") })
                synchronized(this) {
                    // 启动途中被关掉（或关了又开）：这一条作废，不留没人管的连接
                    if (launch !== mine) return@Thread
                    launch = null
                    if (!wanted(app)) return@Thread
                    if (bridge != null) ExternalPairing.current = Revoking(app, bridge)
                    transport = t
                    t.start()
                }
            } catch (e: Throwable) {
                synchronized(this) { if (launch !== mine) return@Thread; launch = null }
                state = "启动失败：" + (e.message ?: e.javaClass.simpleName).take(80)
                LinkKeeper.arm(app, false)   // 几分钟后再试，不等用户打开 FDS
            }
        }.start()
    }

    // 手机切网、走出没信号的地方后，网络一恢复就重连，不干等最长 60 秒的退避
    private var watching = false
    private fun watchNetwork(c: Context) {
        if (watching) return
        try {
            c.getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) { transport?.nudge() }
                })
            watching = true
        } catch (_: Exception) { }
    }

    @Synchronized fun stop() {
        launch = null
        transport?.stop(); transport = null
        ExternalPairing.current = ExternalPairing.Off
        state = "未开启"
    }

    /** 收回配对时顺手清掉这个连接的「以后都允许」。 */
    private class Revoking(val c: Context, val p: ExternalPairing) : ExternalPairing by p {
        override fun revoke(id: String) {
            p.revoke(id)
            app.fds.AgentGrants.all(c).filter { it.agent == "ext:$id" || it.agent.endsWith(" #" + id.take(4)) }
                .forEach { app.fds.AgentGrants.remove(c, it.agent, it.tool) }
        }
        override fun revokeAll() {
            p.revokeAll()
            app.fds.AgentGrants.all(c).filter { it.agent.startsWith("ext:") || it.agent.contains(" #") && it.agent != app.fds.relay.AGENT_EXTERNAL }
                .forEach { app.fds.AgentGrants.remove(c, it.agent, it.tool) }
        }
    }
}
