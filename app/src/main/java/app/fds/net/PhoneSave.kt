package app.fds.net

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** 把一个文件存进手机的「下载/FDS」。所有「保存到下载」都走这里：写全了、核对过才算成功，没成功不留空文件。 */
internal object PhoneSave {
    class Dropped : IOException("已取消")

    /** 一个字节都不能少。打不开写入位置也要说出来，不能当成写完了。 */
    internal fun copy(f: File, to: OutputStream?) { if (to == null) throw IOException("系统未提供写入位置")
        val n = to.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 17) } }; if (n != f.length()) throw IOException("写入不完整") }

    /** 返回系统里真正的名字（重名时系统会加编号）。 */
    fun put(c: Context, name: String, mime: String?, f: File, gone: () -> Boolean = { false }): String { val r = c.contentResolver; val all = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val at = r.insert(all, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); if (mime != null) put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FDS"); put(MediaStore.Downloads.IS_PENDING, 1) }) ?: throw IOException("系统拒绝保存")
        var ok = false
        try { copy(f, r.openOutputStream(at)); if (gone()) throw Dropped()
            val size = try { r.openFileDescriptor(at, "r")?.use { it.statSize } ?: -1L } catch (_: Exception) { -1L }
            if (size >= 0 && size != f.length()) throw IOException("写入不完整")
            r.update(at, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null); ok = true
            return r.query(at, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
        } finally { if (!ok) try { r.delete(at, null, null) } catch (_: Exception) { } } }
}
