package app.fds.relay

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.DocumentsContract
import java.util.concurrent.Semaphore

/**
 * Only the trusted local Activity starts a system document picker.
 * No tree selection, URI persistence, path resolution or write operation.
 * One reader process-wide; a blocked provider retains its slot.
 */
internal object SnapshotDocumentPicker {
    private val reader = Semaphore(1)
    // Separate from the Activity's credential result codes (1000 and above).
    // No reuse across Activity recreation during this process lifetime.
    private var nextCode = 1

    @Synchronized
    fun allocateRequestCode(): Int? = if (nextCode < 1000) nextCode++ else null

    fun intent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun selectedUri(context: Context, data: Intent?): Uri? {
        return try {
            if (data == null || data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
            val uri = data.data ?: return null
            if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrEmpty() ||
                uri.authority.orEmpty().contains('@') || uri.toString().length > 4096) return null
            val clip = data.clipData
            if (clip != null && (clip.itemCount != 1 || clip.getItemAt(0).uri != uri)) return null
            if (DocumentsContract.isDocumentUri(context, uri) &&
                !DocumentsContract.isTreeUri(uri)) uri else null
        } catch (_: Exception) { null }
    }

    /** Intent flags alone are not a permission grant. Ask Android for the exact URI. */
    private fun hasReadGrant(context: Context, uri: Uri): Boolean = try {
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    /** Result is delivered on the main thread; bytes are cleared after callback. */
    fun read(context: Context, uri: Uri, stillWanted: () -> Boolean,
             deliver: (ByteArray?) -> Unit): Boolean {
        val app = context.applicationContext
        if (!stillWanted() || !hasReadGrant(app, uri) || !reader.tryAcquire()) return false
        return try {
            val resolver = app.contentResolver
            val main = Handler(Looper.getMainLooper())
            Thread({
                val bytes = try {
                    if (!stillWanted() || !hasReadGrant(app, uri)) null
                    else resolver.openInputStream(uri)?.use {
                        LocalSnapshotImportReview.readBounded(it, stillWanted)
                    }
                } catch (_: Exception) { null }
                // Provider access is not persisted; the callback receives only a bounded copy.
                if (!main.post {
                    try { deliver(bytes) }
                    finally { bytes?.fill(0); reader.release() }
                }) {
                    bytes?.fill(0)
                    reader.release()
                }
            }, "fds-snapshot-picker").apply { isDaemon = true }.start()
            true
        } catch (_: Exception) {
            reader.release()
            false
        }
    }
}
