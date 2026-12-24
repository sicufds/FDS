package app.fds

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import app.fds.core.cage.CageNetworkPolicy.Level

/** 设计规范 docs/DESIGN.md 的数值，只在这里写一次；弹窗（View）和页面（Compose）共用。 */
internal class Skin private constructor(
    val bg: Int, val card: Int, val cardEdge: Int, val line: Int, val selected: Int, val primary: Int, val onPrimary: Int,
    val ink: Int, val muted: Int, val mutedOnSelected: Int, val running: Int, val blocked: Int, val outline: Int,
    /** 主块 */
    val block: Int, val blockLine: Int,
    val allow: Decide, val deny: Decide, val tone: Tone, val flag: Flag
) {
    /** 用户选了别的主色：紫色系全部换色相；金、绿、红有固定含义，不变。 */
    internal fun tint(a: Themes.Accent): Skin {
        if (a.id == "violet") return this
        fun t(c: Int) = turn(c, a.hue, a.sat)
        return Skin(t(bg), card.let { if (it == -1) it else t(it) }, t(cardEdge), t(line), t(selected), t(primary), t(onPrimary), t(ink), t(muted), t(mutedOnSelected),
            running, blocked, t(outline), t(block), t(blockLine), allow, Decide(t(deny.top), t(deny.bottom), t(deny.shine), t(deny.edge), t(deny.text)),
            tone.run { Tone(t(soft), t(track), t(send), t(from), t(to), t(glow), t(card0), t(card1), t(card2)) }, flag)
    }

    /** 决定按钮：渐变上、渐变下、上沿高光、下沿暗边（方框同色）、文字。 */
    class Decide(val top: Int, val bottom: Int, val shine: Int, val edge: Int, val text: Int)

    /** 1.9.294：浅底（图标底、当前步骤）、进度的底色、发送按钮、进度渐变和光晕、「当前模型」卡片的三段渐变。渐变和光晕只给进度图形和这张卡片用。 */
    class Tone(val soft: Int, val track: Int, val send: Int, val from: Int, val to: Int, val glow: Int, val card0: Int, val card1: Int, val card2: Int)

    /** 含义固定、换主色也不变：完成底色、失败底色、进行中、等你处理。 */
    class Flag(val okBg: Int, val badBg: Int, val live: Int, val wait: Int)

    companion object {
        private fun c(v: Long) = v.toInt()
        const val ON_BLOCK = -1
        val ON_BLOCK_MUTED = c(0xFFDAD0EE)
        val ON_BLOCK_RUN = c(0xFFA5E3BB)
        val ON_BLOCK_LINE = c(0xFFA897D6)
        val light = Skin(c(0xFFF1ECFA), c(0xFFFFFFFF), c(0xFFFFFFFF), c(0xFFE8E1F6), c(0xFFE5DCF8), c(0xFF6244BC), c(0xFFFFFFFF),
            c(0xFF2A2633), c(0xFF5D566F), c(0xFF4F4768), c(0xFF1F6B47), c(0xFFAE343B), c(0xFFC3B6E2), c(0xFF4C3699), c(0xFF7F68CC),
            Decide(c(0xFFF1C468), c(0xFFCF9434), c(0xFFFFF0C8), c(0xFFA66E18), c(0xFF2A2633)),
            Decide(c(0xFFF1EAFC), c(0xFFCBBBEA), c(0xFFFFFFFF), c(0xFFA48FD2), c(0xFF2A2633)),
            Tone(c(0xFFEDE6FC), c(0xFFDACFF2), c(0xFF6546C0), c(0xFFA78BF2), c(0xFF5A39B4), c(0x738E6CEB), c(0xFF7D5BD9), c(0xFF6546C1), c(0xFF4B2F9B)),
            Flag(c(0xFFE0F3E8), c(0xFFFBE5E6), c(0xFF4FB483), c(0xFFD99A2B)))
        val dark = Skin(c(0xFF0F0B19), c(0xFF1A1430), c(0xFF2E2549), c(0xFF2E2549), c(0xFF2A2049), c(0xFFBBA4F7), c(0xFF1C1430),
            c(0xFFF0ECF8), c(0xFFABA2C0), c(0xFFC5BCD8), c(0xFF7CD3A0), c(0xFFF49C9A), c(0xFF5C4F80), c(0xFF38297A), c(0xFF6D58B8),
            Decide(c(0xFFE2B056), c(0xFFB97F25), c(0xFFFFE3A3), c(0xFF8A580C), c(0xFF2A2633)),
            Decide(c(0xFF3B2D64), c(0xFF231A3F), c(0xFF7A66B3), c(0xFF6D58A6), c(0xFFECE8F4)),
            Tone(c(0xFF2D2252), c(0xFF3A2F5C), c(0xFF7A59D6), c(0xFFC9B4FF), c(0xFF7E5AE0), c(0xBF8E6CEC), c(0xFF7552D6), c(0xFF5637AC), c(0xFF3A2280)),
            Flag(c(0xFF17322A), c(0xFF40202F), c(0xFF5CC492), c(0xFFE8B551)))
        fun of(c: Context) = of(ViewLook.dark(c))
        fun of(isDark: Boolean): Skin { val a = Themes.current(); return tinted.getOrPut(a.id to isDark) { (if (isDark) dark else light).tint(a) } }
        private val tinted = java.util.concurrent.ConcurrentHashMap<Pair<String, Boolean>, Skin>()

        /** 换成另一种色相，明暗（相对亮度）和原来一样，所以文字对比度不变。 */
        internal fun turn(color: Int, hue: Float, sat: Float): Int {
            val hsl = FloatArray(3); ColorUtils.colorToHSL(color, hsl)
            if (hsl[1] < 0.02f) return color
            val want = ColorUtils.calculateLuminance(color)
            hsl[0] = hue; hsl[1] = (hsl[1] * sat).coerceIn(0f, 1f)
            var lo = 0f; var hi = 1f
            repeat(16) { hsl[2] = (lo + hi) / 2; if (ColorUtils.calculateLuminance(ColorUtils.HSLToColor(hsl)) < want) lo = hsl[2] else hi = hsl[2] }
            return (ColorUtils.HSLToColor(hsl) and 0xFFFFFF) or (color and (0xFF shl 24))
        }

        val BLOCK_BOXES = listOf(14f to .9f, 32f to .7f, 54f to .5f, 80f to .35f, 110f to .22f)
        val BUTTON_BOXES = listOf(6f to .5f, 14f to .4f, 23f to .3f, 33f to .2f)
    }
}

private fun alpha(color: Int, a: Float) = (color and 0xFFFFFF) or ((255 * a).toInt() shl 24)

internal abstract class SkinDrawable(protected val d: Float) : Drawable() {
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(f: ColorFilter?) { p.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    protected fun boxes(c: Canvas, cx: Float, cy: Float, color: Int, sizes: List<Pair<Float, Float>>) {
        p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * d
        for ((half, a) in sizes) { p.color = alpha(color, a); c.drawRect(cx - half * d, cy - half * d, cx + half * d, cy + half * d, p) }
    }
}

/** 主块：平涂底色，右上角层层展开的方框。圆角由外层裁切。 */
internal class BlockDrawable(density: Float, private val s: Skin, private val fromRight: Float, private val fromTop: Float) : SkinDrawable(density) {
    override fun draw(canvas: Canvas) {
        p.shader = null; p.style = Paint.Style.FILL; p.color = s.block
        canvas.drawRect(bounds, p)
        canvas.save(); canvas.clipRect(bounds)
        boxes(canvas, bounds.right - fromRight * d, bounds.top + fromTop * d, s.blockLine, Skin.BLOCK_BOXES)
        canvas.restore()
    }
}

/** 允许 / 拒绝：有厚度的一块，右侧淡淡的方框。只给需要用户决定的操作用。 */
internal class DecideDrawable(density: Float, private val k: Skin.Decide) : SkinDrawable(density) {
    private val clip = Path(); private val r = RectF()
    override fun draw(canvas: Canvas) {
        r.set(bounds); clip.reset(); clip.addRoundRect(r, 12 * d, 12 * d, Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, k.top, k.bottom, Shader.TileMode.CLAMP); canvas.drawRect(r, p)
        boxes(canvas, r.right - 28 * d, r.centerY(), k.edge, Skin.BUTTON_BOXES)
        p.style = Paint.Style.FILL
        p.color = k.shine; canvas.drawRect(r.left, r.top, r.right, r.top + d, p)
        p.color = k.edge; canvas.drawRect(r.left, r.bottom - 2 * d, r.right, r.bottom, p)
        canvas.restore()
    }
}

/** 级别图标：填得越满权限越大。画布 28，见 DESIGN.md 第 3 节。 */
internal class LevelDrawable(density: Float, private val level: Level, private val color: Int, private val size: Float = 28f) : SkinDrawable(density) {
    override fun getIntrinsicWidth() = (size * d).toInt()
    override fun getIntrinsicHeight() = (size * d).toInt()
    override fun draw(canvas: Canvas) {
        val u = minOf(bounds.width(), bounds.height()) / 28f
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(u, u)
        p.shader = null; p.color = color; p.pathEffect = null
        if (level == Level.DPM) {
            p.style = Paint.Style.FILL
            canvas.drawPath(Path().apply { moveTo(14f, .5f); lineTo(27.5f, 14f); lineTo(14f, 27.5f); lineTo(.5f, 14f); close() }, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f
            if (level == Level.CHAT) p.pathEffect = DashPathEffect(floatArrayOf(3.6f, 3.6f), 0f)
            canvas.drawRect(5f, 5f, 23f, 23f, p)
            p.pathEffect = null; p.style = Paint.Style.FILL
            if (level == Level.G) canvas.drawRect(9f, 15f, 19f, 19f, p)
            if (level == Level.T) canvas.drawRect(9f, 9f, 19f, 19f, p)
        }
        canvas.restore()
    }
}

/** 方形勾选框：勾上是框里填满，和级别图标同一种画法。 */
internal class TickDrawable(density: Float, private val color: Int, private val on: Boolean) : SkinDrawable(density) {
    override fun getIntrinsicWidth() = (22 * d).toInt()
    override fun getIntrinsicHeight() = (22 * d).toInt()
    override fun draw(canvas: Canvas) {
        val b = bounds
        p.shader = null; p.color = color; p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d
        canvas.drawRect(b.left + d, b.top + d, b.right - d, b.bottom - d, p)
        if (on) { p.style = Paint.Style.FILL; canvas.drawRect(b.left + 5 * d, b.top + 5 * d, b.right - 5 * d, b.bottom - 5 * d, p) }
    }
}
