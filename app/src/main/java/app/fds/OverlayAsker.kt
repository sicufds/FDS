package app.fds

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Lets the AI ask the user a question with a small box drawn over whatever app is open.
 * The user taps one of the options, or types an answer when there are no options. No answer in 2 minutes,
 * "取消", or any error means "no answer" (null).
 */
class OverlayAsker(context: Context, private val nameProvider: () -> String) {
    companion object {
        /** 1.9.20：user.ask 带的图（工作区路径），问的时候一起给用户看。 */
        @Volatile var pendingImage: String? = null
    }

    /** 要给用户看的图：AI 指定的，或专注台上 10 分钟内刚生成的对比图。 */
    private fun imageToShow(): android.graphics.Bitmap? = try {
        val p = pendingImage; pendingImage = null
        val f = if (!p.isNullOrBlank()) app.fds.tools.device.CodeWorkspace.resolve(appContext, p)
            else java.io.File(app.fds.FocusBench.root(appContext), "preview.png").takeIf { System.currentTimeMillis() - it.lastModified() < 10 * 60_000L }
        if (f != null && f.isFile) android.graphics.BitmapFactory.decodeFile(f.path) else null
    } catch (e: Throwable) { null }
    private val appContext = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())

    /** Blocks until the user answers. Must be called from a background thread. */
    fun ask(question: String, options: List<String>): String? =
        app.fds.core.kernel.SelfGuard.during { askGuarded(question, options) }

    private fun askGuarded(question: String, options: List<String>): String? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val answer = CompletableFuture<String?>()
        if (!Settings.canDrawOverlays(appContext) || PromptBridge.overlaysHidden()) {
            val req = PromptBridge.Req(nameProvider().ifBlank { "AI" } + " 想问你", question, options, answer)
            return PromptBridge.show(appContext, req, answer, 120, null)
        }
        val holder = AtomicReference<View?>(null)
        AssistantSignals.waiting?.invoke(true)
        ui.post {
            try {
                holder.set(show(question, options, answer))
            } catch (e: Exception) {
                answer.complete(null)
            }
        }
        return try {
            val req = PromptBridge.Req(nameProvider().ifBlank { "AI" } + " 想问你", question, options, answer)
            PromptBridge.awaitOverlay(appContext, answer, 120, null, { holder.get() }, req) {
                ui.post { holder.getAndSet(null)?.let { v -> try { wm().removeView(v) } catch (e: Exception) { } } }
            }
        } catch (e: Exception) {
            null
        } finally {
            AssistantSignals.waiting?.invoke(false)
            ui.post {
                val v = holder.get()
                if (v != null) {
                    try {
                        wm().removeView(v)
                    } catch (e: Exception) {
                        // already gone
                    }
                }
            }
        }
    }

    private fun wm(): WindowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private fun dp(v: Int): Int = (v * appContext.resources.displayMetrics.density).toInt()

    private fun show(question: String, rawOptions: List<String>, answer: CompletableFuture<String?>): View {
        // The dialog already has its own 取消 button; drop cancel-like options the AI added itself.
        val cancelWords = setOf("取消", "取消。", "算了", "不用了", "cancel")
        val options = rawOptions.filter { it.trim().lowercase() !in cancelWords }
        val title = TextView(appContext)
        title.text = nameProvider().ifBlank { "AI" } + " 想问你"
        title.setTextColor(ViewLook.text())
        title.textSize = 16f

        val body = TextView(appContext)
        body.text = question
        body.setTextColor(ViewLook.text())
        body.textSize = 15f
        body.setPadding(0, dp(8), 0, dp(8))

        val box = LinearLayout(appContext)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(16), dp(20), dp(8))
        box.background = GradientDrawable().apply {
            setColor(ViewLook.panel()); setStroke(2, ViewLook.stroke())
            cornerRadius = dp(16).toFloat()
        }
        val screenH = appContext.resources.displayMetrics.heightPixels
        box.addView(title)
        imageToShow()?.let { bmp ->
            val iv = android.widget.ImageView(appContext)
            iv.setImageDrawable(android.graphics.drawable.BitmapDrawable(appContext.resources, bmp).apply { paint.isFilterBitmap = false })
            iv.adjustViewBounds = true
            iv.maxHeight = (screenH * 0.32).toInt()
            iv.setPadding(0, dp(8), 0, 0)
            // 1.9.21：点图放大 / 再点缩回
            var big = false
            iv.setOnClickListener { big = !big; iv.maxHeight = (screenH * (if (big) 0.72 else 0.32)).toInt(); iv.requestLayout() }
            box.addView(iv)
            box.addView(TextView(appContext).apply { text = "点图放大 / 缩小"; textSize = 12f; setTextColor(ViewLook.hint()) })
        }
        box.addView(MaxHeightScrollView(appContext, (screenH * 0.38).toInt()).also { it.addView(body) })

        val cancel = ViewLook.button(appContext)
        cancel.text = "取消"
        cancel.setOnClickListener { answer.complete(null) }

        var input: EditText? = null
        if (options.isNotEmpty()) {
            val optBox = LinearLayout(appContext)
            optBox.orientation = LinearLayout.VERTICAL
            for (o in options) {
                val b = ViewLook.button(appContext)
                b.text = o
                b.setOnClickListener { answer.complete(o) }
                optBox.addView(b)
            }
            box.addView(MaxHeightScrollView(appContext, (screenH * 0.3).toInt()).also { it.addView(optBox) })
            box.addView(cancel)
        } else {
            val edit = EditText(appContext)
            edit.setTextColor(ViewLook.text())
            edit.setHintTextColor(ViewLook.hint())
            edit.hint = "输入你的回答"
            edit.minLines = 1
            edit.maxLines = 4
            edit.setBackgroundColor(ViewLook.field())
            edit.setPadding(dp(12), dp(8), dp(12), dp(8))
            input = edit
            val ok = ViewLook.button(appContext, true)
            ok.text = "确定"
            ok.setOnClickListener {
                val t = edit.text.toString().trim()
                answer.complete(if (t.isEmpty()) null else t)
            }
            val row = LinearLayout(appContext)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.END
            row.addView(cancel)
            row.addView(ok)
            box.addView(edit)
            box.addView(row)
        }

        // With options the box is not focusable (the app underneath stays the active window).
        // A typed answer needs focus so the keyboard can open.
        val flags = if (input == null) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        val lp = WindowManager.LayoutParams(
            (appContext.resources.displayMetrics.widthPixels * 0.9).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.CENTER
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        wm().addView(box, lp)
        val edit = input
        if (edit != null) {
            edit.requestFocus()
            ui.postDelayed({
                val imm = appContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
            }, 150)
        }
        return box
    }
}
