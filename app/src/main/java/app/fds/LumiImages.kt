package app.fds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/** The user's own replacement pictures for Lumi's four states. Stored privately in the app; nothing is uploaded. */
object LumiImages {
    val STATES = listOf(
        "idle", "thinking", "working", "done",
        "welcome", "listening", "waiting", "error", "sleep", "peek", "poked", "held", "stomp",
        "scared", "blush", "success",
        "happy", "tsun", "curious", "confused", "shy", "proud",
        "worried", "sleepy", "angry", "surprised", "sad", "helpless"
    )
    private const val MAX_SIDE = 720

    private fun file(context: Context, state: String) = File(File(context.filesDir, "lumi"), "$state.png")

    fun hasCustom(context: Context, state: String): Boolean = file(context, state).exists()

    /** The user's picture for this state, or null to use the built-in one. */
    fun load(context: Context, state: String): Bitmap? {
        val f = file(context, state)
        if (!f.exists()) return null
        return try {
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (e: Throwable) {
            null
        }
    }

    fun clear(context: Context, state: String) {
        file(context, state).delete()
    }

    /** Saves a finished picture (used by the pet studio). */
    fun save(context: Context, state: String, bmp: Bitmap) {
        val out = file(context, state)
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 头像：用户选的图从中间裁成正方形（512），存成 avatar。读不了返回 false。 */
    fun importSquare(context: Context, uri: Uri, state: String = AVATAR): Boolean {
        if (!import(context, uri, state)) return false
        return try {
            val f = file(context, state)
            val src = BitmapFactory.decodeFile(f.absolutePath) ?: return false
            val side = minOf(src.width, src.height)
            val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
            val out = if (side > 512) Bitmap.createScaledBitmap(sq, 512, 512, true) else sq
            FileOutputStream(f).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            true
        } catch (e: Throwable) { false }
    }

    const val AVATAR = "avatar"

    /** Copies the chosen picture (shrunk if big) into the app. Returns false if it could not be read. */
    fun import(context: Context, uri: Uri, state: String): Boolean {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return false
            val out = file(context, state)
            out.parentFile?.mkdirs()
            FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return true
        } catch (e: Throwable) {
            return false
        }
    }
}
