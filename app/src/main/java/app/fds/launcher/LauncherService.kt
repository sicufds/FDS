package app.fds.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import app.fds.update.confirmationGate

/**
 * 配对和启动的过程。只由用户在「高级权限」页点开始，不导出，不给 AI 用。
 * 配对码在通知栏里输入：系统的配对窗口一离开就关，不能切回 FDS 填。配对期间 AI 的自动操作暂停。
 */
class LauncherService : Service() {
    private val ui = Handler(Looper.getMainLooper()); private var finder: PortFinder? = null; private var port = 0; private var gate: String? = null; private var working = false; /** 每轮一个编号：取消或重新开始后，上一轮迟到的结果不算数。 */ private var round = 0; private var end = 0L
    override fun onBind(i: Intent?): IBinder? = null
    private val nm get() = getSystemService(NotificationManager::class.java)

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "高级权限的配对和启动", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        show("正在准备…"); val a = i?.action
        if (!BuiltInShell.supported || a == null || a == CANCEL) { over(if (a == CANCEL) "已取消" else ""); return START_NOT_STICKY }
        if (working) return START_NOT_STICKY
        when (a) {
            PAIR -> { end = now() + 180_000; if (gate == null) { val t = java.util.UUID.randomUUID().toString(); if (!confirmationGate.reserve(t)) { over("AI 正在操作，请在其停止后开始"); return START_NOT_STICKY }; gate = t }; look() }
            CODE -> { val text = RemoteInput.getResultsFromIntent(i)?.getCharSequence(KEY)?.toString()?.filter { it.isDigit() }.orEmpty()
                if (text.length != 6 || port == 0) ask("配对码为 6 位数字，请重新填写") else code(CharArray(6) { text[it] }) }
            START -> begin()
        }
        return START_NOT_STICKY
    }
    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun look() {
        port = 0; show("等待打开配对窗口", "在「无线调试」中点击「使用配对码配对设备」，显示 6 位数字后下拉通知栏")
        finder?.cancel(); finder = PortFinder(getSystemService(NsdManager::class.java), true, (end - now()).coerceAtLeast(1)) { p -> finder = null; if (p == null) over("3 分钟内未找到配对窗口。请确认已连接 Wi-Fi 并开启无线调试后重试") else { port = p; ask("填写系统显示的 6 位配对码") } }.also { it.start() }
    }

    private fun code(c: CharArray) { val p = port; work("正在配对…", { BuiltInShell.pair(p, c) }) { e -> if (e == null) begin() else if (e is AdbLink.WrongCode && now() < end) { look(); toast("配对码错误或窗口已关闭，请重新打开配对窗口并填写") } else over(why(e)) } }

    /** 找连接端口，启动服务。 */
    private fun begin() {
        show("正在启动…"); finder?.cancel()
        finder = PortFinder(getSystemService(NsdManager::class.java), false, 12_000) { p -> finder = null
            if (p == null) over("未找到无线调试。请连接 Wi-Fi，开启「无线调试」后启动") else work("正在启动…", { BuiltInShell.start(p) }) { e -> over(if (e == null) "" else why(e)) } }.also { it.start() }
    }
    private fun why(e: Throwable) = when (e) { is AdbLink.WrongCode, is AdbLink.NotPaired -> e.message!!; is java.net.ConnectException, is java.net.SocketTimeoutException -> "无法连接系统的无线调试，请关闭后重新开启并重试"; else -> e.message ?: e.javaClass.simpleName }

    @android.annotation.SuppressLint("NewApi")
    private fun work(text: String, job: () -> Unit, done: (Throwable?) -> Unit) { working = true; val mine = ++round; show(text); Thread { val e = try { job(); null } catch (e: Throwable) { e }; ui.post { if (mine == round) { working = false; done(e) } } }.start() }

    /** problem 为空：成功。 */
    private fun over(problem: String) {
        round++; working = false; finder?.cancel(); finder = null; free(); BuiltInShell.problem = problem; val ok = problem.isEmpty() && BuiltInShell.ready()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (problem != "已取消") nm.notify(NOTE + 1, base(if (ok) "高级权限已启动" else "启动失败", if (ok) (if (BuiltInShell.usbDebugging(this)) "现在可关闭无线调试，请保持「USB 调试」开启。手机重启后需重新启动" else "请暂勿关闭无线调试：先在开发者选项中开启「USB 调试」（无需连接数据线），否则服务将停止") else problem).setTimeoutAfter(60_000).setAutoCancel(true).build())
        stopSelf()
    }
    private fun free() { gate?.let { confirmationGate.release(it) }; gate = null }
    override fun onDestroy() { round++; finder?.cancel(); ui.removeCallbacksAndMessages(null); free(); super.onDestroy() }
    private fun toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()

    private fun base(title: String, text: String = "") = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_manage).setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setOnlyAlertOnce(false)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, app.fds.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    private fun act(a: String, n: Int, flag: Int = PendingIntent.FLAG_IMMUTABLE) = PendingIntent.getService(this, n, Intent(this, LauncherService::class.java).setAction(a), flag or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun put(b: Notification.Builder) { val n = b.setOngoing(true).addAction(Notification.Action.Builder(null, "取消", act(CANCEL, 1)).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTE, n) }
    private fun show(title: String, text: String = "") = put(base(title, text))
    private fun ask(text: String) = put(base("已找到配对窗口", text).addAction(Notification.Action.Builder(null, "填写配对码", act(CODE, 2, if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        .addRemoteInput(RemoteInput.Builder(KEY).setLabel("6 位配对码").build()).setAllowGeneratedReplies(false).build()))

    companion object {
        private const val CHANNEL = "fds_launcher"; private const val NOTE = 4731; private const val KEY = "code"
        private const val CODE = "app.fds.LAUNCH_CODE"; private const val CANCEL = "app.fds.LAUNCH_CANCEL"
        internal const val PAIR = "app.fds.LAUNCH_PAIR"; internal const val START = "app.fds.LAUNCH_START"
        internal fun go(c: Context, action: String): String? = try { c.startForegroundService(Intent(c, LauncherService::class.java).setAction(action)); null } catch (e: Exception) { "未能开始：" + (e.message ?: e.javaClass.simpleName).take(80) }
    }
}
