package app.fds

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 雕琢用的小东西：会呼吸的小点、慢慢浮现的内容、任务做完时的一行小结。
 * 规矩：动画只改透明度、位置、大小，不重新排版；都很短、很轻，不抢内容的风头。
 */
/** 任务做完时的一行小结：用时 · 问了 AI 几次 · 用了几次工具。纯逻辑。 */
fun doneLine(asks: Int, calls: Int, ms: Long): String {
    if (asks <= 0 && calls <= 0) return ""
    val s = (ms / 1000).coerceAtLeast(0)
    val took = if (s < 60) s.toString() + " 秒" else (s / 60).toString() + " 分 " + String.format(java.util.Locale.US, "%02d", s % 60) + " 秒"
    return listOfNotNull(
        "用时 " + took,
        if (asks > 0) "AI 请求 $asks 次" else null,
        if (calls > 0) "工具调用 $calls 次" else "未操作手机"
    ).joinToString(" · ")
}

/** 一个会呼吸的小点：AI 在干活时放在状态前面。 */
@Composable
fun BreathingDot(size: Dp = 9.dp, color: Color = MaterialTheme.colorScheme.primary) {
    val t = rememberInfiniteTransition()
    val k by t.animateFloat(0.55f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse))
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size * 1.9f)) {
        Box(Modifier.size(size * 1.9f).scale(0.6f + 0.4f * k).graphicsLayer { alpha = 0.25f * (1.1f - k) }.background(color, CircleShape))
        Box(Modifier.size(size).graphicsLayer { alpha = 0.6f + 0.4f * k }.background(color, CircleShape))
    }
}

/** 内容第一次出现时轻轻浮上来：key 变了就再浮一次。 */
@Composable
fun Reveal(key: Any?, content: @Composable () -> Unit) {
    val a = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { a.animateTo(1f, tween(420, easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f))) }
    Column(Modifier.graphicsLayer {
        alpha = a.value
        translationY = (1f - a.value) * 10.dp.toPx()
    }) { content() }
}
