package app.fds

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 四个主页用的图形和版块。渐变和光晕只在这里出现两处：进度图形、「当前模型」卡片。见 docs/DESIGN.md。 */
internal object Boards {
    /** 正 n 边形的顶点，从正上方顺时针，半径为 1。 */
    fun corners(n: Int): List<Offset> = List(n) { val a = (-90f + 360f * it / n) * PI / 180; Offset(cos(a).toFloat(), sin(a).toFloat()) }

    /** 最下面的顶点离中心多远（半径的倍数）：五边形的底边比圆高，画面高度按它算，不留空。 */
    fun bottom(n: Int): Float = if (n < 3) 1f else corners(n).maxOf { it.y }

    /** 连在一起的「已完成」合成一段，画成一条不断开的线：起点步和步数。 */
    fun runs(states: List<Int>, want: Int = 1): List<IntRange> {
        val out = ArrayList<IntRange>(); var i = 0
        while (i < states.size) { if (states[i] == want) { var j = i; while (j + 1 < states.size && states[j + 1] == want) j++; out.add(i..j); i = j + 1 } else i++ }
        return out
    }
}

/** 画一条带光晕的线。光晕用阴影实现，硬件加速下也能显示。 */
private fun DrawScope.glowPath(path: Path, width: Float, glow: Int, blur: Float) = drawIntoCanvas {
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = glow or (0xFF shl 24); setShadowLayer(blur, 0f, 0f, glow) }
    it.nativeCanvas.drawPath(path.asAndroidPath(), p)
}

/**
 * 任务进度：有几步就是正几边形，从正上方顺时针，走完一步亮一条边。
 * states：0 = 没到，1 = 完成，2 = 进行中，3 = 失败。没有步骤清单时是一整圈绿色，只表示在运行，不编造进度。
 */
@Composable
internal fun ProgressStage(states: List<Int>, label: String, content: @Composable ColumnScope.() -> Unit) {
    val s = LocalSkin.current; val n = states.size
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val pad = 12.dp
        // 字放大时图形跟着变大，字才放得下
        // 三角形里面窄，画大一些；它上下短，总高度和别的差不多
        val big = LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
        val r = if (n == 3) minOf(178.dp * big, (maxWidth - 8.dp) / 1.7321f) else minOf(142.dp * big, (maxWidth - 8.dp) / 2)
        val low = r * Boards.bottom(n)
        Box(Modifier.fillMaxWidth().height(r + low + pad * 2)) {
            Canvas(Modifier.matchParentSize().semantics { contentDescription = label }) {
                val c = Offset(center.x, (pad + r).toPx()); val rr = r.toPx(); val wide = 9.dp.toPx()
                if (n < 3) {
                    val on = listOf(Color(s.tone.track), Color(s.primary), Color(s.flag.live), Color(s.blocked)); val each = 360f / maxOf(1, n)
                    val list = states.ifEmpty { listOf(2) }
                    list.forEachIndexed { i, k -> val gap = if (list.size > 1) 5f else 0f
                        drawArc(on[k], -90f + each * i + gap / 2, each - gap, false, Offset(c.x - rr, c.y - rr), androidx.compose.ui.geometry.Size(rr * 2, rr * 2), style = Stroke(if (k == 0) wide * .78f else wide, cap = StrokeCap.Round)) }
                    return@Canvas
                }
                val v = Boards.corners(n).map { Offset(c.x + rr * it.x, c.y + rr * it.y) }
                fun line(from: Int, to: Int) = Path().apply { moveTo(v[from % n].x, v[from % n].y); for (i in from + 1..to) lineTo(v[i % n].x, v[i % n].y); if (to - from == n) close() }
                for (run in Boards.runs(states, 0)) drawPath(line(run.first, run.last + 1), Color(s.tone.track), style = Stroke(wide * .78f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                val done = Brush.linearGradient(listOf(Color(s.tone.from), Color(s.tone.to)), Offset(c.x, c.y - rr), Offset(c.x + rr * .6f, c.y + low.toPx()))
                for (run in Boards.runs(states)) { val p = line(run.first, run.last + 1)
                    glowPath(p, wide, s.tone.glow, 13.dp.toPx()); drawPath(p, done, style = Stroke(wide, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                // 正在做的、失败的单独一条边，两头留空，不和前后混在一起
                for (i in states.indices) if (states[i] >= 2) { val a = v[i]; val b = v[(i + 1) % n]; val len = hypot(b.x - a.x, b.y - a.y); val g = minOf(13.dp.toPx(), len * .22f)
                    val dx = (b.x - a.x) / len * g; val dy = (b.y - a.y) / len * g
                    drawLine(Color(if (states[i] == 2) s.flag.live else s.blocked), Offset(a.x + dx, a.y + dy), Offset(b.x - dx, b.y - dy), wide, StrokeCap.Round) }
            }
            // 文字以图形的中心为准：三角形、五边形的中心都不在画面正中
            Column(Modifier.padding(top = pad + (if (n == 3) 8.dp else 0.dp)).fillMaxWidth().height(r * 2), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Column(Modifier.widthIn(max = r * (if (n == 3) .92f else if (n == 4) 1.2f else 1.4f)), horizontalAlignment = Alignment.CenterHorizontally, content = content)
            }
        }
    }
}

/** 今天 24 小时，0 时在正上方。有记录的小时涂色，超过一条的更深。平涂。 */
@Composable
internal fun DayRing(counts: List<Int>, total: String, modifier: Modifier) {
    val s = LocalSkin.current
    BoxWithConstraints(modifier.clip(Round.card).background(Color(s.card)).border(1.dp, Color(s.cardEdge), Round.card), contentAlignment = Alignment.Center) {
        val d = minOf(maxWidth, maxHeight); val r = d * .39f; val u = d / 206.dp
        val on = counts.withIndex().filter { it.value > 0 }.map { it.index }
        Canvas(Modifier.matchParentSize().semantics { contentDescription = if (on.isEmpty()) "今天还没有记录" else "今天有记录的时间：" + on.joinToString("、") { "$it 时" } }) {
            val rr = r.toPx()
            for (h in 0 until 24) drawArc(if (counts[h] == 0) Color(s.selected) else if (counts[h] == 1) androidx.compose.ui.graphics.lerp(Color(s.selected), Color(s.primary), .58f) else Color(s.primary),
                -90f + h * 15f + 2.4f, 10.2f, false, Offset(center.x - rr, center.y - rr), androidx.compose.ui.geometry.Size(rr * 2, rr * 2), style = Stroke(13.dp.toPx() * u))
        }
        for (h in listOf(0, 6, 12, 18)) { val a = (-90f + h * 15f) * PI / 180; val k = r * .71f
            Text("$h", Modifier.offset(k * cos(a).toFloat(), k * sin(a).toFloat()), style = Type.small, color = Color(s.muted)) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(total, style = Type.title); Text("今天", style = Type.small, color = Color(s.muted)) }
    }
}

/** 页面最上面的一组怎么排。小块里要放得下两个字：平时两小块并排；放不下就竖着排成三条；字特别大时一条一条占满整行。 */
internal enum class SplitForm { PAIR, STACK, ROWS;
    companion object { fun of(width: Float, font: Float): SplitForm { val side = (width - 10) * .394f
        return if ((side - 10) / 2 >= 42 * font) PAIR else if (side >= 78 * font) STACK else ROWS } } }

/** 页面最上面的一组：左边一大块，右边上面一条、下面两小块。记录页和我的页共用。 */
@Composable
internal fun Split(big: @Composable (Modifier) -> Unit, wide: @Composable (Modifier) -> Unit, left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit) {
    val gap = 10.dp; val f = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val form = SplitForm.of(maxWidth.value, LocalDensity.current.fontScale)
        if (form == SplitForm.ROWS) { Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            big(Modifier.fillMaxWidth().height(136.dp * f)); wide(Modifier.fillMaxWidth().height(66.dp * f))
            Row(Modifier.fillMaxWidth().height(70.dp * f), horizontalArrangement = Arrangement.spacedBy(gap)) { left(Modifier.weight(1f).fillMaxHeight()); right(Modifier.weight(1f).fillMaxHeight()) }
        }; return@BoxWithConstraints }
        // 屏幕很宽时不跟着变高；字放大时变高
        val side = minOf((maxWidth - gap) * .606f, 240.dp); val high = maxOf(side, 206.dp * (if (f > 1.15f) f * .87f else 1f).coerceAtLeast(.9f), if (form == SplitForm.STACK) 206.dp * f else 0.dp)
        Row(Modifier.fillMaxWidth().height(high), horizontalArrangement = Arrangement.spacedBy(gap)) {
            big(Modifier.weight(.606f).fillMaxHeight())
            Column(Modifier.weight(.394f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                wide(Modifier.weight(1f).fillMaxWidth())
                if (form == SplitForm.STACK) { left(Modifier.weight(1f).fillMaxWidth()); right(Modifier.weight(1f).fillMaxWidth()) }
                else Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) { left(Modifier.weight(1f).fillMaxHeight()); right(Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}

/** 白色小卡片，可以点。 */
@Composable
internal fun TileBox(modifier: Modifier, label: String? = null, pad: Dp = 0.dp, align: Alignment.Horizontal = Alignment.CenterHorizontally, onClick: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val s = LocalSkin.current
    Column(modifier.clip(Round.tile).background(Color(s.card)).border(1.dp, Color(s.cardEdge), Round.tile).clickable(role = Role.Button, onClickLabel = label, onClick = onClick).padding(horizontal = pad),
        horizontalAlignment = align, verticalArrangement = Arrangement.Center, content = content)
}

/** 上面数字或图标，下面两三个字。 */
@Composable
internal fun NumTile(word: String, value: String?, modifier: Modifier, icon: ImageVector? = null, on: Boolean = true, label: String? = null, onClick: () -> Unit) = TileBox(modifier, label, 2.dp, onClick = onClick) {
    val s = LocalSkin.current
    if (value != null) Text(value, style = Type.block, fontWeight = FontWeight.Bold, maxLines = 1) else if (icon != null) { GlyphIcon(icon, if (on) s.primary else s.muted, 24); Spacer(Modifier.height(6.dp)) }
    Text(word, style = Type.small, color = Color(s.muted), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
}

/** 四个一排的入口：图标在上，名称在下。 */
@Composable
internal fun IconTiles(items: List<Triple<ImageVector, String, () -> Unit>>) {
    val s = LocalSkin.current
    // 字放大时四个一排放不下，改成两排
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { for (line in items.chunked(if (LocalDensity.current.fontScale > 1.3f) 2 else 4)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((icon, label, act) in line) TileBox(Modifier.weight(1f).fillMaxHeight().heightIn(min = 78.dp), onClick = act) {
            GlyphIcon(icon, s.primary, 24, modifier = Modifier.padding(top = 2.dp)); Spacer(Modifier.height(8.dp)); Text(label, style = Type.small, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } }
}

/** 「当前模型」：全 App 唯一用渐变和光晕的卡片。 */
@Composable
internal fun ModelCard(name: String, modifier: Modifier, onClick: () -> Unit) {
    val s = LocalSkin.current; val t = s.tone
    Column(modifier.drawBehind { val r = 16.dp.toPx(); drawIntoCanvas {
        it.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = t.card1; setShadowLayer(16.dp.toPx(), 0f, 7.dp.toPx(), (t.card1 and 0xFFFFFF) or (0x59 shl 24)) })
    } }.clip(Round.card).background(Brush.linearGradient(listOf(Color(t.card0), Color(t.card1), Color(t.card2)))).padding(16.dp)) {
        Text("当前模型", style = Type.small, color = Color.White.copy(alpha = .92f))
        // 「DeepSeek 网页版」在空格处换行，不把「网页版」拆开
        Text(name.replace(" 网页版", "\n网页版").replace(" · ", "\n"), Modifier.weight(1f).padding(top = 4.dp), style = Type.block, color = Color.White, overflow = TextOverflow.Ellipsis)
        Text("切换", Modifier.fillMaxWidth().clip(Round.button).background(Color.White).clickable(role = Role.Button, onClickLabel = "切换模型", onClick = onClick).heightIn(min = 46.dp).wrapContentHeight(),
            style = Type.bodyStrong, color = Color(t.card2).let { c -> if (s.card == -1) c else Color(Skin.of(false).tone.card2) }, textAlign = TextAlign.Center)
    }
}

/** 状态小标签：底色加文字。 */
@Composable
internal fun Pill(text: String, back: Int, ink: Int, modifier: Modifier = Modifier) =
    Text(text, modifier.clip(RoundedCornerShape(6.dp)).background(Color(back)).padding(horizontal = 8.dp, vertical = 1.dp), style = Type.small.copy(fontWeight = FontWeight.Medium), color = Color(ink), maxLines = 1)
