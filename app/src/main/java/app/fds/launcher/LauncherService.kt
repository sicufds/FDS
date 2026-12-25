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
    private val ui = Handler(Looper.getMainLooper()); private var finder: PortFinder? = null; private var port = 0; private var gate: String? = null; private var working = false; private var end = 0L
    override fun onBind(i: Intent?): IBinder? = null
    private val nm get() = getSystemService(NotificationManager::class.java)

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "高级权限的配对和启动", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        show("正在准备…"); val a = i?.action
        if (!BuiltInShell.supported || a == null || a == CANCEL) { over(if (a == CANCEL) "已取消" else ""); return START_NOT_STICKY }
        if (working) return START_NOT_STICKY
        when (a) {
            PAIR -> { end = now() + 180_000; if (gate == null) { val t = java.util.UUID.randomUUID().toString(); if (!confirmationGate.reserve(t)) { over("AI 正在操作，等它停下再开始"); return START_NOT_STICKY }; gate = t }; look() }
            CODE -> { val text = RemoteInput.getResultsFromIntent(i)?.getCharSequence(KEY)?.toString()?.filter { it.isDigit() }.orEmpty()
                if (text.length != 6 || port == 0) ask("配对码是 6 位数字，请重新填") else code(CharArray(6) { text[it] }) }
            START -> begin()
        }
        return START_NOT_STICKY
    }
    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun look() {
        port = 0; show("等你打开配对窗口", "在「无线调试」里点「使用配对码配对设备」，看到 6 位数字后下拉通知栏")
        finder?.cancel(); finder = PortFinder(getSystemService(NsdManager::class.java), true, (end - now()).coerceAtLeast(1)) { p -> finder = null; if (p == null) over("3 分钟内没有找到配对窗口。确认连着 Wi-Fi、无线调试已打开，再试一次") else { port = p; ask("填系统显示的 6 位配对码") } }.also { it.start() }
    }

    private fun code(c: CharArray) { val p = port; work("正在配对…", { BuiltInShell.pair(p, c) }) { e -> if (e == null) begin() else if (e is AdbLink.WrongCode && now() < end) { look(); toast("配对码不对，或窗口已经关了。重新打开配对窗口再填一次") } else over(why(e)) } }

    /** 找连接端口，启动服务。 */
    private fun begin() {
        show("正在启动…"); finder?.cancel()
        finder = PortFinder(getSystemService(NsdManager::class.java), false, 12_000) { p -> finder = null
            if (p == null) over("没有找到无线调试。连上 Wi-Fi，打开「无线调试」再点启动") else work("正在启动…", { BuiltInShell.start(p) }) { e -> over(if (e == null) "" else why(e)) } }.also { it.start() }
    }
    private fun why(e: Throwable) = when (e) { is AdbLink.WrongCode, is AdbLink.NotPaired -> e.message!!; is java.net.ConnectException, is java.net.SocketTimeoutException -> "连不上系统的无线调试，关掉再打开它，然后重试"; else -> e.message ?: e.javaClass.simpleName }

    @android.annotation.SuppressLint("NewApi")
    private fun work(text: String, job: () -> Unit, done: (Throwable?) -> Unit) { working = true; show(text); Thread { val e = try { job(); null } catch (e: Throwable) { e }; ui.post { working = false; done(e) } }.start() }

    /** problem 为空：成功。 */
    private fun over(problem: String) {
        finder?.cancel(); finder = null; free(); BuiltInShell.problem = problem; val ok = problem.isEmpty() && BuiltInShell.ready()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (problem != "已取消") nm.notify(NOTE + 1, base(if (ok) "高级权限已启动" else "没有启动", if (ok) (if (BuiltInShell.usbDebugging(this)) "现在可以关掉无线调试，「USB 调试」留着别关。手机重启后要再启动一次" else "先别关无线调试：到开发者选项打开「USB 调试」（不用插线）以后再关，不然服务会跟着停") else problem).setTimeoutAfter(60_000).setAutoCancel(true).build())
        stopSelf()
    }
    private fun free() { gate?.let { confirmationGate.release(it) }; gate = null }
    override fun onDestroy() { finder?.cancel(); ui.removeCallbacksAndMessages(null); free(); super.onDestroy() }
    private fun toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show()

    private fun base(title: String, text: String = "") = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_manage).setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setOnlyAlertOnce(false)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, app.fds.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    private fun act(a: String, n: Int, flag: Int = PendingIntent.FLAG_IMMUTABLE) = PendingIntent.getService(this, n, Intent(this, LauncherService::class.java).setAction(a), flag or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun put(b: Notification.Builder) { val n = b.setOngoing(true).addAction(Notification.Action.Builder(null, "取消", act(CANCEL, 1)).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTE, n) }
    private fun show(title: String, text: String = "") = put(base(title, text))
    private fun ask(text: String) = put(base("找到配对窗口了", text).addAction(Notification.Action.Builder(null, "填写配对码", act(CODE, 2, if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        .addRemoteInput(RemoteInput.Builder(KEY).setLabel("6 位配对码").build()).setAllowGeneratedReplies(false).build()))

    companion object {
        private const val CHANNEL = "fds_launcher"; private const val NOTE = 4731; private const val KEY = "code"
        private const val CODE = "app.fds.LAUNCH_CODE"; private const val CANCEL = "app.fds.LAUNCH_CANCEL"
        internal const val PAIR = "app.fds.LAUNCH_PAIR"; internal const val START = "app.fds.LAUNCH_START"
        internal fun go(c: Context, action: String): String? = try { c.startForegroundService(Intent(c, LauncherService::class.java).setAction(action)); null } catch (e: Exception) { "没能开始：" + (e.message ?: e.javaClass.simpleName).take(80) }
    }
}
