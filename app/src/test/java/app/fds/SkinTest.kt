package app.fds

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

/** 换任何主色，文字都要看得清（正文与说明对比度不低于 4.5）。 */
class SkinTest {
    private fun lum(c: Int): Double { fun f(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * f(c shr 16 and 255) + 0.7152 * f(c shr 8 and 255) + 0.0722 * f(c and 255) }
    private fun ratio(a: Int, b: Int) = (maxOf(lum(a), lum(b)) + 0.05) / (minOf(lum(a), lum(b)) + 0.05)

    /** 按钮文字在正中，渐变到那里正好一半。 */
    private fun mid(k: Skin.Decide) = listOf(16, 8, 0).fold(0) { a, n -> a or ((((k.top shr n and 255) + (k.bottom shr n and 255)) / 2) shl n) }

    @Test fun baseColoursAreReadable() { for (s in listOf(Skin.light, Skin.dark)) check(s, "靖紫") }

    private fun check(s: Skin, n: String) {
        for ((w, p) in mapOf("正文/背景" to (s.ink to s.bg), "正文/卡片" to (s.ink to s.card), "说明/背景" to (s.muted to s.bg), "说明/卡片" to (s.muted to s.card), "选中说明" to (s.mutedOnSelected to s.selected),
            "主色/卡片" to (s.primary to s.card), "按钮字" to (s.onPrimary to s.primary), "主块字" to (Skin.ON_BLOCK to s.block), "主块说明" to (Skin.ON_BLOCK_MUTED to s.block), "主块运行" to (Skin.ON_BLOCK_RUN to s.block),
            "运行/背景" to (s.running to s.bg), "拦截/卡片" to (s.blocked to s.card), "拒绝" to (s.deny.text to mid(s.deny)), "允许" to (s.allow.text to mid(s.allow)),
            "发送按钮" to (-1 to s.tone.send), "模型卡片" to (-1 to s.tone.card0), "模型卡片底" to (-1 to s.tone.card2), "完成标签" to (s.running to s.flag.okBg), "失败标签" to (s.blocked to s.flag.badBg),
            "当前步骤" to (s.ink to s.tone.soft), "浅底上的主色" to (s.primary to s.tone.soft), "页签" to (s.mutedOnSelected to s.selected), "终止标签" to (s.muted to s.bg)))
            assertTrue("$n $w ${ratio(p.first, p.second)}", ratio(p.first, p.second) >= 4.5)
    }
}
