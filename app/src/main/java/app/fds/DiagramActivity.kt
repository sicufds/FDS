package app.fds

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.PixelCopy
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import app.fds.core.runtime.DirectoryBoundary
import app.fds.tools.device.WebTools
import java.io.File

/** 示意图画板：全屏显示 AI 画的图，可以双指放大，也能把当前画面存成图片（相册里的 Pictures/FDS）。 */
class DiagramActivity : Activity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path")
        val f = if (path != null) File(path) else null
        if (f == null || !f.isFile || !DirectoryBoundary.contains(WebTools.dir(this), f)) {
            finish()
            return
        }
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.WHITE)
        root.fitsSystemWindows = true

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.END
        val save = Button(this)
        save.text = "保存图片"
        save.setOnClickListener { saveImage() }
        val close = Button(this)
        close.text = "关闭"
        close.setOnClickListener { finish() }
        bar.addView(save)
        bar.addView(close)

        val w = WebView(this)
        w.settings.javaScriptEnabled = false
        w.settings.allowFileAccess = false
        w.settings.allowContentAccess = false
        w.settings.blockNetworkLoads = true
        w.settings.setSupportZoom(true)
        w.settings.builtInZoomControls = true
        w.settings.displayZoomControls = false
        w.settings.useWideViewPort = true
        w.settings.loadWithOverviewMode = true
        w.loadDataWithBaseURL(null, f.readText(), "text/html", "utf-8", null)
        web = w

        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(w, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun saveImage() {
        val v = web ?: return
        if (v.width <= 0 || v.height <= 0) return
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        try {
            PixelCopy.request(window, rect, bmp, { result ->
                if (result == PixelCopy.SUCCESS) writeToGallery(bmp)
                else Toast.makeText(this, "保存失败，请使用系统截屏", Toast.LENGTH_SHORT).show()
            }, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            Toast.makeText(this, "保存失败，请使用系统截屏", Toast.LENGTH_SHORT).show()
        }
    }

    private fun writeToGallery(bmp: Bitmap) {
        try {
            val cv = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "FDS-图-" + System.currentTimeMillis() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FDS")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
            if (uri == null) {
                Toast.makeText(this, "保存失败，请使用系统截屏", Toast.LENGTH_SHORT).show()
                return
            }
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Toast.makeText(this, "已保存到相册（Pictures/FDS）", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "保存失败，请使用系统截屏", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        web?.destroy()
        super.onDestroy()
    }
}
