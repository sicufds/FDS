package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import app.fds.tools.files.Inbox

/**
 * 「分享 → 放进 FDS 收集箱」：把别的应用里的文件、图片、文字先存起来，攒够了让 AI 一次整理。
 * 这里只存，不运行任何工具，也不读内容；分享来的内容里夹带的“指令”不会被执行。
 */
class InboxShareActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("terms_ok", false)) {
            Toast.makeText(this, "请先打开 FDS，阅读并同意使用须知", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val i = intent
        val app = applicationContext
        Thread {
            var ok = 0
            var fail = 0
            var left = 0
            try {
                val uris = ArrayList<Uri>()
                when (i.action) {
                    Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
                    Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
                }
                val text = i.getStringExtra(Intent.EXTRA_TEXT)
                if (uris.isEmpty() && !text.isNullOrBlank()) {
                    if (Inbox.addText(app, i.getStringExtra(Intent.EXTRA_SUBJECT), text) != null) ok++ else fail++
                }
                left = (uris.size - MOST).coerceAtLeast(0)
                for (u in uris.take(MOST)) {
                    val saved = try {
                        contentResolver.openInputStream(u)?.use { Inbox.add(app, nameOf(u), it) }
                    } catch (e: Exception) { null }
                    if (saved != null) ok++ else fail++
                }
            } catch (e: Exception) {
                fail++
            }
            val msg = when {
                ok > 0 && fail == 0 -> "已放入 FDS 收集箱（" + ok + " 项），收集箱共 " + Inbox.count(app) + " 项"
                ok > 0 -> "已放入 " + ok + " 项，有 " + fail + " 项添加失败（文件过大或工作区已满）"
                else -> "添加失败（文件过大、工作区已满或未收到内容）"
            }
            runOnUiThread {
                Toast.makeText(this, msg + (if (left > 0) "。一次最多添加 $MOST 项，另有 $left 项未添加，请分次分享" else ""), Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    private companion object { const val MOST = 100 }

    private fun nameOf(uri: Uri): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (e: Exception) { }
        var n = name?.takeIf { it.isNotBlank() } ?: (uri.lastPathSegment ?: "shared")
        if (!n.contains('.')) {
            val ext = contentResolver.getType(uri)?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            if (ext != null) n = "$n.$ext"
        }
        return n
    }
}
