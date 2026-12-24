package app.fds.experiments

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.View
import android.view.WindowManager

/**
 * PHASE 0 EXPERIMENT ONLY. Not part of the product design yet.
 *
 * Shows a tiny, nearly invisible overlay window so we can measure whether Android lets
 * FDS start an app from the background while it has a visible overlay.
 * Requires the user to grant "display over other apps". Never touches other apps' content.
 */
object OverlayAnchor {

    fun show(context: Context): View? {
        val ctx = context.applicationContext
        if (!Settings.canDrawOverlays(ctx)) return null
        return try {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = View(ctx)
            view.setBackgroundColor(0x01000000)
            val params = WindowManager.LayoutParams(
                2,
                2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            )
            wm.addView(view, params)
            view
        } catch (e: Exception) {
            null
        }
    }

    fun hide(context: Context, view: View?) {
        if (view == null) return
        try {
            val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeView(view)
        } catch (e: Exception) {
            // Already removed or never attached: nothing to do.
        }
    }
}
