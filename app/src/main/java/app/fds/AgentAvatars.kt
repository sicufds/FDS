package app.fds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.mutableIntStateOf
import java.io.File

/**
 * 1.9.202：智能体 / 群聊头像可以换成你自己的图片。
 * 图片缩到 256px 存在 FDS 私有目录 avatars/ 里，不动原图。
 */
object AgentAvatars {
    /** 换了头像就加一，界面据此刷新。 */
    val version = mutableIntStateOf(0)
    private const val SIZE = 256

    fun file(c: Context, key: String): File =
        File(File(c.filesDir, "avatars").apply { mkdirs() }, safe(key) + ".png")

    fun safe(key: String): String = key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80).ifEmpty { "x" }

    fun has(c: Context, key: String) = file(c, key).isFile

    fun load(c: Context, key: String): Bitmap? =
        try { file(c, key).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) } } catch (e: Throwable) { null }

    /** 从相册选的图：居中裁成正方形，缩到 256px 存起来。 */
    fun set(c: Context, key: String, uri: Uri): Boolean = try {
        val src = c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }!!
        val side = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val out = Bitmap.createScaledBitmap(sq, SIZE, SIZE, true)
        file(c, key).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        version.intValue++
        true
    } catch (e: Throwable) { false }

    fun clear(c: Context, key: String) {
        file(c, key).delete(); version.intValue++
    }
}
