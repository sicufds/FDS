package app.fds

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.fds.core.isolation.EmbeddedShellStartup.Phase
import app.fds.update.confirmationGate
import java.util.UUID

/**
 * 本机配对输入。不导出；防截屏、隐藏悬浮窗、丢弃被遮挡的触摸；打开期间阻断 AI 读屏和自动点击。
 * 用自带数字键盘，不经过输入法。离开页面即清空并取消本次尝试。
 */
class BridgePairingActivity : Activity() {
    private val pin = BridgePinEntry()
    private var port = ""
    private var discovery: BridgePortDiscovery? = null
    private var portHint = "点此输入"

    private fun discoverPort() {
        if (closed || busy || !began || port.isNotEmpty() || discovery != null) return
        val nsd = getSystemService(android.net.nsd.NsdManager::class.java) ?: return
        portHint = "正在查找，也可手填"
        discovery = BridgePortDiscovery(nsd) { value ->
            discovery = null
            if (!closed && !busy && port.isEmpty()) {
                portHint = "未确认本机端口，请手填"
                if (value != null) {
                    port = value.toString()
                    editingPort = false
                }
                render()
            }
        }
        discovery?.start()
        render()
    }
    private var editingPort = true
    private var token: String? = null
    private var submitted = false
    /** 本页真的开始过一次尝试；没开始成功就不能去取消，那可能是别人的。 */
    private var began = false
    private var busy = false
    private var closed = false
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var portView: TextView
    private lateinit var pinView: TextView
    private lateinit var hint: TextView
    private lateinit var ok: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        if (!BridgeControls.wired) { finish(); return }
        val id = UUID.randomUUID().toString()
        if (!confirmationGate.reserve(id)) {
            android.widget.Toast.makeText(this, "自动操作或另一项确认尚未结束，请稍后重试", android.widget.Toast.LENGTH_LONG).show()
            finish(); return
        }
        token = id
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 31) { try { window.setHideOverlayWindows(true) } catch (_: Exception) { finish(); return } }
        setContentView(content())
        render()
        busy = true
        BridgeControls.begin { started ->
            busy = false
            if (closed) { if (started) BridgeControls.cancel(); return@begin }
            began = started
            if (!started) { android.widget.Toast.makeText(this, "暂时无法开始配对", android.widget.Toast.LENGTH_LONG).show(); finish() }
            else { render(); poll(); discoverPort() }
        }
    }

    private fun content(): ScrollView {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); filterTouchesWhenObscured = true }
        fun text(s: String, size: Float) = TextView(this).apply { text = s; textSize = size; setPadding(0, pad / 4, 0, pad / 4); body.addView(this) }
        fun key(label: String, run: () -> Unit) = Button(this).apply {
            text = label; filterTouchesWhenObscured = true
            setOnClickListener { if (!closed && !busy) { run(); render() } }
        }
        text("输入系统显示的配对信息", 20f)
        hint = text("", 13f)
        portView = text("", 18f).apply { setOnClickListener { editingPort = true; render() } }
        pinView = text("", 18f).apply { setOnClickListener { editingPort = false; render() } }
        body.addView(key("重新查找本机端口") {
            if (began) {
                discovery?.cancel()
                discovery = null
                pin.clear()
                port = ""
                editingPort = true
                discoverPort()
            }
        })
        for (row in listOf("123", "456", "789")) body.addView(LinearLayout(this).apply {
            for (c in row) addView(key(c.toString()) { digit(c) }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        body.addView(LinearLayout(this).apply {
            addView(key("清空") { if (editingPort) port = "" else pin.clear() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(key("0") { digit('0') }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(key("退格") { if (editingPort) port = port.dropLast(1) else pin.pop() }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            addView(Button(context).apply { text = "取消"; filterTouchesWhenObscured = true; setOnClickListener { finish() } })
            ok = key("开始配对") { submit() }
            addView(ok)
        })
        return ScrollView(this).apply { addView(body) }
    }

    private fun digit(c: Char) {
        if (!editingPort) { pin.push(c); return }
        discovery?.cancel()
        discovery = null
        portHint = "点此输入"
        if (port.length < 5) port += c
        if (port.length == 5) editingPort = false
    }

    private fun render() {
        if (closed || !::ok.isInitialized) return
        hint.text = if (isInMultiWindowMode) "请保持系统的配对窗口打开。核对端口与配对窗口中冒号后的数字一致，未找到时可手填。"
            else "当前未分屏。切换应用通常会使系统的配对窗口关闭、配对码失效，请先分屏再开始。"
        portView.text = (if (editingPort) "▶ " else "　 ") + "配对端口：" + port.ifEmpty { portHint }
        // 只显示已填位数，不回显数字
        pinView.text = (if (editingPort) "　 " else "▶ ") + "配对码：" + "●".repeat(pin.size) + "○".repeat(BridgePinEntry.LENGTH - pin.size)
        ok.isEnabled = !busy && pin.complete && BridgePinEntry.port(port) != null
    }

    private fun submit() {
        val p = BridgePinEntry.port(port) ?: return
        val code = pin.take() ?: return
        busy = true
        BridgeControls.submit(p, code) { accepted ->
            busy = false
            // 接受只表示已交给配对通道，结果以「高级权限」页的状态为准
            submitted = accepted
            if (closed) { if (accepted) BridgeControls.cancel(); return@submit }
            android.widget.Toast.makeText(this, if (accepted) "已提交，请查看状态" else "未提交，请重新开始", android.widget.Toast.LENGTH_LONG).show()
            finish()
        }
    }

    /** 到期或被撤销就关掉页面。 */
    private fun poll() {
        if (closed) return
        BridgeControls.snapshot { s ->
            if (closed || busy || submitted) return@snapshot
            if (s?.phase != Phase.AWAITING_USER) {
                // 已到期或已在别处撤销：保留原来的状态说明，不再取消一次
                began = false
                finish()
            } else ui.postDelayed({ poll() }, 1000)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val blocked = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
        if (event.flags and blocked != 0) return true
        return super.dispatchTouchEvent(event)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration?) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        render()
    }

    private fun wipe() {
        if (closed) return
        closed = true
        discovery?.cancel()
        discovery = null
        pin.clear()
        port = ""
        if (::pinView.isInitialized) { pinView.text = ""; portView.text = "" }
        ui.removeCallbacksAndMessages(null)
        // 没提交就离开：撤销本次尝试。已提交的由配对通道继续
        if (began && !submitted) BridgeControls.cancel()
    }

    override fun onStop() { wipe(); finish(); super.onStop() }

    override fun onDestroy() {
        wipe()
        try { super.onDestroy() } finally { token?.let { confirmationGate.release(it) } }
    }
}
