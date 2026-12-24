package app.fds.assistant.skins

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import app.fds.R
import app.fds.assistant.AssistantHost
import app.fds.assistant.AssistantSkin
import app.fds.assistant.AssistantState
import kotlin.math.abs

/** The default skin: a draggable round icon. Tap it to open the input panel. */
class BallSkin : AssistantSkin {
    private var view: ImageView? = null
    private var host: AssistantHost? = null

    override fun attach(context: Context, host: AssistantHost) {
        if (view != null) return
        this.host = host
        val density = context.resources.displayMetrics.density
        val size = (56 * density).toInt()

        val ball = ImageView(context)
        ball.setImageResource(R.mipmap.ic_launcher)
        ball.scaleType = ImageView.ScaleType.CENTER_CROP
        ball.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.BLACK)
        }
        ball.clipToOutline = true
        ball.alpha = IDLE_ALPHA

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (8 * density).toInt()
        lp.y = (240 * density).toInt()

        val slop = ViewConfiguration.get(context).scaledTouchSlop
        ball.setOnTouchListener(object : View.OnTouchListener {
            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false
            var longPressed = false
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val longPress = Runnable {
                if (!moved) {
                    longPressed = true
                    host.startVoice()
                }
            }

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = e.rawX
                        touchY = e.rawY
                        moved = false
                        longPressed = false
                        handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - touchX).toInt()
                        val dy = (e.rawY - touchY).toInt()
                        if (abs(dx) > slop || abs(dy) > slop) {
                            moved = true
                            handler.removeCallbacks(longPress)
                        }
                        if (moved) {
                            lp.x = startX + dx
                            lp.y = startY + dy
                            host.windowManager.updateViewLayout(v, lp)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        handler.removeCallbacks(longPress)
                        if (!moved && !longPressed) host.openInput()
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(longPress)
                        return true
                    }
                }
                return false
            }
        })
        host.windowManager.addView(ball, lp)
        view = ball
    }

    override fun detach() {
        val v = view ?: return
        try {
            host?.windowManager?.removeView(v)
        } catch (e: Exception) {
            // already gone
        }
        view = null
        host = null
    }

    override fun onState(state: AssistantState, message: String?) {
        view?.alpha = if (state == AssistantState.THINKING || state == AssistantState.WORKING) {
            BUSY_ALPHA
        } else {
            IDLE_ALPHA
        }
    }

    private companion object {
        const val IDLE_ALPHA = 0.9f
        const val BUSY_ALPHA = 0.5f
    }
}
