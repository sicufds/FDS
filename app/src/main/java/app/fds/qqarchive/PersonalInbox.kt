package app.fds.qqarchive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.security.NetworkSecurityPolicy
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** Visible, user-started, one local conversation. No boot receiver, exported server, saved secrets or reconnects. */
internal object PersonalInbox {
    internal data class View(val binding: PersonalBinding? = null, val state: InboxState = InboxState())
    internal data class Records(val rows: List<String>, val total: Int)
    private val worker = ScheduledThreadPoolExecutor(1).apply { setRemoveOnCancelPolicy(true) }
    private val ui = Handler(Looper.getMainLooper())
    private val model = MutableStateFlow(View())
    val view = model.asStateFlow()
    @Volatile private var active: Link? = null
    private val client by lazy {
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).connectTimeout(6,TimeUnit.SECONDS).pingInterval(30,TimeUnit.SECONDS).build()
    }

    private class Link(val c: Context, val binding: PersonalBinding, var secret: String) {
        val key = UUID.randomUUID().toString()
        val allowed = AtomicBoolean(true)
        val pending = AtomicInteger()
        @Volatile var socket: WebSocket? = null
        var store: PersonalStore? = null
        var engine: PersonalSession? = null
        var timer: ScheduledFuture<*>? = null
        var attached = false
        fun valid() = allowed.get() && active === this
        fun run(task: () -> Unit) {
            if (valid()) worker.execute {
                if (valid()) try { task() } catch (_: Exception) {
                    fail("会话核对或本地存储失败，已断开")
                }
            }
        }
        fun fail(note: String) {
            if (!allowed.compareAndSet(true,false)) return
            socket?.cancel()
            ui.post { if (active === this) retire(this,note) }
        }
        fun send(data: String) = synchronized(this) {
            valid() && socket?.send(data) == true
        }
        fun start(token: String) {
            val b = binding
            val archive = PersonalStore(c,b.account,b.room,allowed)
            store = archive
            val protocol = PersonalSession(b,::send,
                { rows,old -> archive.accept(rows,old) },
                { id,text,dispatch -> archive.submitApproved(id,text,dispatch) },
                { SystemClock.elapsedRealtime() }) { state ->
                if (valid()) model.value = View(b,state)
            }
            engine = protocol
            if (!valid()) return
            val req = Request.Builder().url(b.url).header("Authorization","Bearer $token").build()
            val opened = AtomicBoolean()
            val start = SystemClock.elapsedRealtime()
            val ws = client.newWebSocket(req,object:WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    this@Link.run { opened.set(true); protocol.open() }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!valid()) return
                    if (text.length > 1048576 || pending.addAndGet(text.length+1024) > 4194304) {
                        fail("消息积压，已断开。请重新连接并核对历史记录")
                        return
                    }
                    this@Link.run { try { protocol.receive(text) } finally { pending.addAndGet(-text.length-1024) } }
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = fail("需要 JSON 文本消息，连接已停止")
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = fail("消息服务已断开")
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fail("消息服务已断开")
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                    fail("无法连接本机消息服务，请核对地址、授权和服务状态")
            })
            socket = ws
            if (!valid()) { ws.cancel(); return }
            timer = worker.scheduleWithFixedDelay({
                if (valid()) try {
                    if (!opened.get() && SystemClock.elapsedRealtime()-start > 15000L) fail("连接超时")
                    else protocol.tick()
                } catch (_: Exception) { fail("服务响应超时，连接已停止") }
            },1,1,TimeUnit.SECONDS)
        }
    }

    /** Called on main, only after the owner has reviewed the exact target and permissions. */
    fun begin(c: Context, b: PersonalBinding, token: String): String {
        if (active != null) return "请先停止当前连接"
        if (!PersonalBinding.token(token)) return "请核对本机服务令牌"
        if (b.url.startsWith("ws:") && !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("127.0.0.1"))
            return "系统未允许本机明文连接，请使用可信的本机 WSS 服务"
        if (c.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != true)
            return "请先允许显示服务通知，便于随时停止"
        val link = Link(c.applicationContext,b,token)
        active = link
        model.value = View(b,InboxState(phase="正在连接本机服务",busy=true))
        return try {
            c.startForegroundService(Intent(c,PersonalInboxService::class.java).putExtra("lease",link.key))
            ui.postDelayed({ if (link.valid() && !link.attached) retire(link,"服务未能启动") },10000L)
            "正在连接"
        } catch (_: Exception) {
            retire(link,"服务启动失败")
            "服务启动失败"
        }
    }
    fun current(key: String) = active?.let { it.key==key && it.valid() } == true
    fun attach(key: String) {
        val link = active?.takeIf { it.key==key && it.valid() && !it.attached } ?: return
        link.attached = true
        val token = link.secret
        link.secret = ""
        link.run { link.start(token) }
    }
    fun stop(key: String, note: String) {
        active?.takeIf { it.key==key }?.let { retire(it,note) }
    }
    fun stop(b: PersonalBinding) {
        active?.takeIf { it.binding===b }?.let { retire(it,"已停止接收") }
    }
    private fun retire(link: Link, note: String) {
        if (active !== link) return
        synchronized(link) { link.allowed.set(false) }
        link.secret = ""
        link.socket?.cancel()
        worker.execute {
            link.timer?.cancel(false)
            val finalState = link.engine?.close(note) ?: InboxState(phase=note)
            runCatching { link.store?.close() }
            ui.post {
                if (active === link) {
                    active = null
                    model.value = View(null,finalState)
                    link.c.stopService(Intent(link.c,PersonalInboxService::class.java))
                }
            }
        }
    }
    fun more(b: PersonalBinding) {
        val link = active?.takeIf { it.binding===b } ?: return
        link.run { link.engine?.more() }
    }
    fun approved(b: PersonalBinding, id: UUID, text: String): String {
        val link = active?.takeIf { it.binding===b && it.valid() && b.send } ?: return "授权已失效，未提交"
        if (model.value.state.busy || !model.value.state.ready || !Outgoing.safe(text)) return "服务暂不可用，未提交"
        link.run { link.engine?.approved(id,text) }
        return "已提交核对，请查看回执"
    }
    /** The result is delivered only to the requesting dialog. It never enters an app-wide state or log. */
    fun records(c:Context, b:PersonalBinding, own:Boolean, offset:Int, erase:Boolean, done:(Records?) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val link = active
            val result = runCatching {
                check(link == null || (!erase && link.binding === b && link.valid()))
                val store = if (link!=null) requireNotNull(link.store)
                    else PersonalStore(app,b.account,b.room,AtomicBoolean(true))
                try {
                    if (erase) { store.erase(); Records(emptyList(),0) }
                    else Records(store.recent(own,offset),store.count(own))
                } finally { if (link==null) store.close() }
            }.getOrNull()
            ui.post { done(result) }
        }
    }
}

class PersonalInboxService : Service() {
    private val channel = "qq_personal_session"
    private var lease = ""
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val key = intent?.getStringExtra("lease").orEmpty()
        if (!PersonalInbox.current(key)) {
            if (!PersonalInbox.current(lease)) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == "app.fds.qqarchive.STOP") {
            PersonalInbox.stop(key,"已从通知停止")
            return START_NOT_STICKY
        }
        lease = key
        try {
            val manager = requireNotNull(getSystemService(NotificationManager::class.java))
            manager.createNotificationChannel(NotificationChannel(channel,"个人 QQ 收件",NotificationManager.IMPORTANCE_LOW))
            check(requireNotNull(manager.getNotificationChannel(channel)).importance != NotificationManager.IMPORTANCE_NONE)
            val stop = Intent(this,PersonalInboxService::class.java).setAction("app.fds.qqarchive.STOP").putExtra("lease",key)
            val action = PendingIntent.getService(this,7514,stop,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(this,channel).setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("FDS · 个人 QQ 收件").setContentText("正在连接或接收授权会话。点此通知停止")
                .setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(action).setOngoing(true)
                .addAction(Notification.Action.Builder(null,"停止",action).build()).build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(7514,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(7514,notification)
            PersonalInbox.attach(key)
        } catch (_: Exception) {
            PersonalInbox.stop(key,"无法显示前台服务通知，已停止")
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        PersonalInbox.stop(lease,"服务已停止")
        super.onDestroy()
    }
}
