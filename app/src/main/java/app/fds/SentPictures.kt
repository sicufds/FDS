package app.fds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fds.tools.files.Inbox
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 对话里用户发出的图片：气泡里直接显示，点一下看大图。原件在收集箱里，被清理后只显示文件名。 */
internal object SentPictures {
    private const val SMALL = 720
    private const val LARGE = 2048
    private val seen = LruCache<String, Bitmap>(8)

    /** 名字来自消息文字，只认收集箱里直接放着的文件。 */
    fun file(c: Context, name: String): File? = if ('/' in name || '\\' in name) null else File(Inbox.dir(c), name).takeIf { it.isFile }

    /** 缩小到长边不超过 max 的两倍以内，避免大照片占用过多内存。 */
    fun sample(w: Int, h: Int, max: Int): Int { var n = 1; while (maxOf(w, h) / (n * 2) >= max) n *= 2; return n }

    fun small(f: File): Bitmap? = seen.get(f.path) ?: read(f, SMALL)?.also { seen.put(f.path, it) }
    fun large(f: File): Bitmap? = read(f, LARGE)

    private fun read(f: File, max: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) null else Upright.decode(f.path, BitmapFactory.Options().apply { inSampleSize = sample(o.outWidth, o.outHeight, max) })
    } catch (_: Throwable) { null }
}

/** 高度固定，读完图也不会把下面的内容顶开。 */
@Composable
internal fun SentPictureRow(files: List<File>) {
    var open by remember { mutableStateOf<File?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in files) {
            val got by produceState<Pair<Boolean, Bitmap?>>(false to null, f.path) { value = true to withContext(Dispatchers.IO) { SentPictures.small(f) } }
            val (done, b) = got
            val shape = (b?.let { it.width.toFloat() / it.height } ?: 1f).coerceIn(0.5f, 1.35f)
            Box(Modifier.height(190.dp).aspectRatio(shape, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(8.dp)).background(Color(LocalSkin.current.tone.soft))
                .clickable(enabled = b != null, onClickLabel = "查看大图") { open = f }, contentAlignment = Alignment.Center) {
                if (b != null) Image(b.asImageBitmap(), "图片 " + f.name.substringAfter('_'), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else if (done) Text("无法预览", style = Type.small)
            }
        }
    }
    open?.let { f ->
        val big by produceState<Bitmap?>(null, f.path) { value = withContext(Dispatchers.IO) { SentPictures.large(f) ?: SentPictures.small(f) } }
        Dialog(onDismissRequest = { open = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = "关闭") { open = null }, contentAlignment = Alignment.Center) {
                big?.let { Image(it.asImageBitmap(), "图片 " + f.name.substringAfter('_'), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
        }
    }
}

/** 一条用户消息里能直接显示的图片。 */
@Composable
internal fun sentPictures(task: String): List<File> {
    val c = LocalContext.current
    return remember(task) { ChatView.attachedImages(task).mapNotNull { SentPictures.file(c, it) } }
}
