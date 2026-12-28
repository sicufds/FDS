package app.fds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri

/**
 * 按拍照时的方向读图。手机竖着拍的照片，文件里其实是横的，另记了一笔「要转多少度」；
 * 直接用 BitmapFactory 读会忽略它，头像、识别文字、发给 AI 看的图都会是倒的。
 */
object Upright {
    /** 要顺时针转多少度、要不要先左右翻。 */
    fun turn(orientation: Int): Pair<Int, Boolean> = when (orientation) {
        2 -> 0 to true
        3 -> 180 to false
        4 -> 180 to true
        5 -> 270 to true
        6 -> 90 to false
        7 -> 90 to true
        8 -> 270 to false
        else -> 0 to false
    }

    fun decode(path: String, o: BitmapFactory.Options = BitmapFactory.Options()): Bitmap? {
        val b = BitmapFactory.decodeFile(path, o) ?: return null
        return fix(b, o) { ExifInterface(path) }
    }

    fun decode(c: Context, uri: Uri, o: BitmapFactory.Options = BitmapFactory.Options()): Bitmap? {
        val b = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        return fix(b, o) { c.contentResolver.openInputStream(uri)!!.use { ExifInterface(it) } }
    }

    private fun fix(b: Bitmap, o: BitmapFactory.Options, exif: () -> ExifInterface): Bitmap {
        if (o.outMimeType != "image/jpeg") return b   // 别的格式系统读的时候已经转好，或者根本没有这一笔
        val (deg, flip) = turn(try { exif().getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (e: Exception) { 1 })
        if (deg == 0 && !flip) return b
        val m = Matrix().apply { if (flip) postScale(-1f, 1f); postRotate(deg.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }
}
