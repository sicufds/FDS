package app.fds.tools.user

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.ViewLook
import app.fds.core.tool.*
import app.fds.plugin.PluginFloat
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.HandWatch
import app.fds.tools.screen.ScreenChange
import app.fds.tools.screen.ScreenPrivacy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.serialization.json.*

/** user.help：请用户动手做一小步，做完 AI 接着做。只请人帮忙，不给任何权限，也不把屏幕上的内容带回去。 */
class HelpTool : Tool {
    override val descriptor = ToolDescriptor("user.help", 1, "请用户动手",
        "请用户亲手做一小步，等他做完再接着做。适合自己点不中、滑不对、要输入密码或过人机验证，而人点两下就好的地方。request 写清楚要他做什么，一次一件事。" +
            "能指出位置时加上 text、element 或 x 和 y，屏幕上会圈出来，他一动手、画面变了就算做完；要做好几下的（比如输密码）不要写位置，让他自己点击「做好了」。done=true 表示他做了，先重新看屏幕再继续；declined=true 表示他不想做，换其他办法。不要请用户替你点付款、转账或授权。",
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                for ((k, n) in listOf("request" to 120, "text" to 100)) put(k, buildJsonObject { put("type", "string"); put("maxLength", n) })
                for (k in listOf("element", "index", "x", "y", "seconds")) put(k, buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add("request") }); put("additionalProperties", false)
        }, RiskLevel.LOW, setOf(Capability.ACCESSIBILITY_TOUCH), ApprovalMode.NEVER, 155_000, readOnly = false)

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    private fun JsonObject.n(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    override fun describeAction(arguments: JsonObject) = "请求您协助：" + arguments.s("request").take(120)

    override fun execute(arguments: JsonObject): JsonObject {
        val s = FdsAccessibilityService.instance ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val request = arguments.s("request").filter { !it.isISOControl() || it == '\n' }.take(120)
        if (request.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "request is required")
        val root = s.rootInActiveWindow; val pkg = root?.packageName?.toString().orEmpty()
        if (ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "这个应用中的事由用户自己决定，不能在上面请他点。需要的话直接在回答里告诉他。")
        if (app.fds.side.SideScreen.current() != null) {
            // 圈不到那块屏幕上：把它的画面打开给用户，他直接在画面里点
            s.startActivity(android.content.Intent(s, app.fds.side.SideViewActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return answer(HelpMark.ask(s, app.fds.PersonaStore.shown, request, null, (arguments.n("seconds") ?: 120).coerceIn(10, 150)))
        }
        val at = Rect(); val text = arguments.s("text"); val x = arguments.n("x"); val y = arguments.n("y"); val element = arguments.n("element")
        fun missing(): Nothing = throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "屏幕上未找到要圈的地方。先重新看屏幕，或者不写位置，只写要他做什么。")
        if (element != null) (FdsAccessibilityService.snapshot.getOrNull(element)?.takeIf { it.refresh() && it.isVisibleToUser && it.packageName?.toString() == pkg } ?: missing()).getBoundsInScreen(at)
        else if (text.isNotEmpty()) (root?.findAccessibilityNodeInfosByText(text)?.filter { it.isVisibleToUser }?.getOrNull((arguments.n("index") ?: 0).coerceIn(0, 50)) ?: missing()).getBoundsInScreen(at)
        else if (x != null && y != null) { val m = s.resources.displayMetrics; if (x !in 0 until m.widthPixels || y !in 0 until m.heightPixels) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "the position is outside the screen")
            val r = (28 * m.density).toInt(); at.set(x - r, y - r, x + r, y + r) }
        val end = HelpMark.ask(s, app.fds.PersonaStore.shown, request, at.takeIf { !it.isEmpty }, (arguments.n("seconds") ?: 120).coerceIn(10, 150))
        return answer(end)
    }
    private fun answer(end: HelpMark.End) = buildJsonObject {
        put("done", end == HelpMark.End.DONE)
            when (end) { HelpMark.End.DONE -> put("note", "用户已完成操作，画面可能已变化，请重新读取屏幕后继续。"); HelpMark.End.DECLINED -> { put("declined", true); put("note", "用户不想做这一步。不要再请同样的忙，换其他办法，或在回答里说明。") }
                HelpMark.End.LATE -> put("note", "用户在等待时间内未回应。请先处理其他步骤，不要立即再次请求。") }
    }
}

/** 屏幕上的圈和一条说明。圈不挡手指；两个按钮只认用户的手。 */
internal object HelpMark {
    enum class End { DONE, DECLINED, LATE }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** 正在显示的说明条。 */
    @Volatile internal var showing: View? = null
        private set

    @Synchronized fun ask(s: FdsAccessibilityService, name: String, request: String, at: Rect?, seconds: Int): End = app.fds.core.kernel.SelfGuard.during {
        val end = CompletableFuture<End>(); val shown = ArrayList<View>(); val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        HandWatch.arm(s); app.fds.AssistantSignals.waiting?.invoke(true)
        try {
            main.post { try { show(s, wm, name, request, at, shown) { end.complete(it) } } catch (e: Exception) { end.completeExceptionally(e) } }
            val was = ScreenChange.snap(s); val from = System.currentTimeMillis(); val until = from + seconds * 1000L
            while (true) {
                val left = until - System.currentTimeMillis(); if (left <= 0) return@during End.LATE
                try { return@during end.get(minOf(left, 400), TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { }
                // 圈了位置的：手碰过、画面也变了、手已经离开，就当做好了，不用再点按钮
                if (at != null && HandWatch.touchedSince(from) && !HandWatch.busy() && !HandWatch.same(was, ScreenChange.snap(s))) return@during End.DONE
            }
            @Suppress("UNREACHABLE_CODE") End.LATE
        } catch (e: java.util.concurrent.ExecutionException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "提示没有显示出来") }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }
        finally { app.fds.AssistantSignals.waiting?.invoke(false); main.post { showing = null; shown.forEach { try { wm.removeViewImmediate(it) } catch (_: Exception) { } } } }
    }

    private fun params(w: Int, h: Int, more: Int) = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or more, PixelFormat.TRANSLUCENT).apply {
        if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (android.os.Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0 }

    private fun show(s: Context, wm: WindowManager, name: String, request: String, at: Rect?, shown: MutableList<View>, done: (End) -> Unit) {
        if (at != null) { val v = ring(s, at); wm.addView(v, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)); shown.add(v) }
        val m = s.resources.displayMetrics; val v = bar(s, name, request, at != null, done)
        // 说明放在圈的另一半，不挡住要点的地方
        wm.addView(v, params((m.widthPixels * 0.92).toInt(), WindowManager.LayoutParams.WRAP_CONTENT, 0).apply {
            gravity = (if (at != null && at.centerY() < m.heightPixels / 2) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL; y = (56 * m.density).toInt() }); shown.add(v); showing = v
    }

    internal fun ring(c: Context, at: Rect): View = object : View(c) {
        private val d = resources.displayMetrics.density; private val born = System.currentTimeMillis()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }; private val color = ViewLook.accent(c); private val back = ViewLook.panel(c)
        override fun onDraw(g: Canvas) {
            val t = (System.currentTimeMillis() - born) % 1400 / 1400f; val r = RectF(at).apply { inset(-6 * d, -6 * d) }; val k = minOf(r.width(), r.height(), 48 * d) / 2
            p.color = back; p.alpha = 230; p.strokeWidth = 6 * d; g.drawRoundRect(r, k, k, p); p.color = color; p.strokeWidth = 3 * d; g.drawRoundRect(r, k, k, p)
            val wide = 12 * d * t; r.inset(-wide, -wide); p.alpha = ((1 - t) * 150).toInt(); p.strokeWidth = 2 * d; g.drawRoundRect(r, k + wide, k + wide, p); postInvalidateDelayed(33)
        }
    }

    @SuppressLint("ViewConstructor")
    private class Panel(c: Context) : LinearLayout(c) { override fun dispatchTouchEvent(e: MotionEvent) = if (PluginFloat.byHand(e.flags, e.deviceId)) super.dispatchTouchEvent(e) else true }

    internal fun bar(c: Context, name: String, request: String, marked: Boolean, done: (End) -> Unit): View {
        val d = c.resources.displayMetrics.density; fun dp(n: Int) = (n * d).toInt()
        return Panel(c).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(20), dp(10))
            background = GradientDrawable().apply { setColor(ViewLook.panel(c)); setStroke(dp(1), ViewLook.stroke(c)); cornerRadius = dp(16).toFloat() }
            addView(TextView(c).apply { text = name.ifBlank { "AI" } + " 请求您协助"; textSize = 13f; setTextColor(ViewLook.hint(c)) })
            addView(TextView(c).apply { text = request; textSize = 16f; setTextColor(ViewLook.text(c)); maxLines = 5; setPadding(0, dp(4), 0, dp(4)) })
            addView(TextView(c).apply { text = if (marked) "请在圈出的位置操作，完成后任务自动继续。" else "完成后请点击「已完成」，任务将继续执行。"; textSize = 12f; setTextColor(ViewLook.hint(c)); setPadding(0, 0, 0, dp(6)) })
            addView(LinearLayout(c).apply { for ((t, e) in listOf("拒绝" to End.DECLINED, "已完成" to End.DONE)) addView(ViewLook.button(c, e == End.DONE).apply { text = t; setOnClickListener { done(e) } }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) })
        }
    }
}
