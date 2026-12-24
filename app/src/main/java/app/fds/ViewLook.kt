package app.fds

import android.content.Context
import android.content.res.Configuration

/**
 * 悬浮球、审批弹窗、输入框这些不是 Compose 画的窗口，也用同一套颜色：
 * 跟着设置里的外观走（纸 / 夜 / 跟随系统）。
 */
object ViewLook {
    fun dark(c: Context? = TaskOutputs.ctx): Boolean {
        if (c == null) return true
        return when (c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString(Look.KEY, "paper")) {
            "night" -> true
            "system" -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            else -> false
        }
    }

    private fun skin(c: Context?) = Skin.of(dark(c))

    /** 弹窗底色。 */
    fun panel(c: Context? = TaskOutputs.ctx): Int = skin(c).card
    /** 小气泡底色。 */
    fun bubble(c: Context? = TaskOutputs.ctx): Int = skin(c).card
    fun text(c: Context? = TaskOutputs.ctx): Int = skin(c).ink
    fun hint(c: Context? = TaskOutputs.ctx): Int = skin(c).muted
    /** 输入框底色。 */
    fun field(c: Context? = TaskOutputs.ctx): Int = skin(c).bg
    /** 细边框（印刷线条的感觉）。 */
    fun stroke(c: Context? = TaskOutputs.ctx): Int = skin(c).outline
    /** 主按钮底色（和应用里的“开始体检”那种按钮一样）。 */
    fun accent(c: Context? = TaskOutputs.ctx): Int = skin(c).primary
    fun onAccent(c: Context? = TaskOutputs.ctx): Int = skin(c).onPrimary

    /**
     * 弹窗里的按钮：圆角 8，和应用里一致。primary = 主要那个（允许、确定、执行），其余是描边的。
     */
    fun button(c: Context, primary: Boolean = false): android.widget.Button {
        val b = android.widget.Button(c)
        val d = c.resources.displayMetrics.density
        val bg = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 8 * d
            if (primary) setColor(accent(c)) else { setColor(0x00000000); setStroke((1.5f * d).toInt().coerceAtLeast(1), stroke(c)) }
        }
        b.background = android.graphics.drawable.InsetDrawable(bg, (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        b.setTextColor(if (primary) onAccent(c) else text(c))
        b.isAllCaps = false
        b.stateListAnimator = null
        b.textSize = 14f
        b.setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
        return b
    }
}
