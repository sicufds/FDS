package app.fds

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Calendar

/**
 * 界面里“人”的部分：角色的小头像（用户换过就用用户的图）、看时间打招呼。
 * 可以在 设置 → 可选功能 里关掉（show_avatar）。
 */
object Avatar {
    const val KEY = "show_avatar"
    private val cache = HashMap<String, ImageBitmap?>()

    fun on(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun load(c: Context, state: String): ImageBitmap? = synchronized(cache) {
        cache.getOrPut(state) {
            try {
                val custom = LumiImages.load(c, state)
                (custom ?: c.assets.open("pets/lumi_$state.webp").use { android.graphics.BitmapFactory.decodeStream(it) })?.asImageBitmap()
            } catch (e: Throwable) { null }
        }
    }

    fun clearCache() = synchronized(cache) { cache.clear(); version.value++ }

    /** 换了头像就加一，所有头像跟着刷新。 */
    val version = androidx.compose.runtime.mutableStateOf(0)

    /** 用户自己设的头像（没设过是 null）。 */
    fun custom(c: Context): ImageBitmap? = synchronized(cache) {
        cache.getOrPut("#avatar") { try { LumiImages.load(c, LumiImages.AVATAR)?.asImageBitmap() } catch (e: Throwable) { null } }
    }

    /** 纯逻辑：看时间打招呼。 */
    fun greeting(hour: Int): String = when (hour) {
        in 0..4 -> "夜深了"
        in 5..10 -> "早上好"
        in 11..12 -> "中午好"
        in 13..17 -> "下午好"
        else -> "晚上好"
    }

    /** 纯逻辑：这会儿角色是什么表情。 */
    fun mood(hour: Int, running: Boolean): String = when {
        running -> "working"
        hour in 0..5 -> "sleepy"
        hour in 6..9 -> "happy"
        else -> "idle"
    }

    private val LINES = listOf(
        "今天想让我帮你做点什么？",
        "说一句话就行，剩下的我来。",
        "有什么麻烦事，交给我试试。",
        "手机上的琐事，可以丢给我。"
    )

    /** 每天换一句，同一天里不变。 */
    fun line(dayOfYear: Int, hour: Int): String =
        if (hour in 0..4) "还没睡呀。有什么急事交给我，你早点休息。" else LINES[dayOfYear % LINES.size]
}

/** 角色的圆形小头像；没有图就画一弯月亮。 */
@Composable
fun PersonaAvatar(state: String, size: Dp, label: String? = PersonaStore.shown) {
    val c = LocalContext.current
    val v = Avatar.version.value
    val mine = remember(v) { Avatar.custom(c) }
    val img = remember(state, v) { Avatar.load(c, state) ?: Avatar.load(c, "idle") }
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)),
        contentAlignment = Alignment.Center
    ) {
        if (mine != null) androidx.compose.foundation.Image(
            mine, contentDescription = label,
            modifier = Modifier.size(size), contentScale = androidx.compose.ui.layout.ContentScale.Crop
        ) else if (img != null) androidx.compose.foundation.Image(
            img, contentDescription = label,
            modifier = Modifier.size(size * 0.92f).padding(top = size * 0.06f),
            contentScale = androidx.compose.ui.layout.ContentScale.Fit
        ) else MoonMark(size * 0.6f)
    }
}
