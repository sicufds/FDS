package app.fds

import app.fds.tools.screen.PopupGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PopupGuardTest {
    @Test fun closesUpdateDialog() {
        val t = listOf("发现新版本 3.2", "优化了体验", "暂不更新", "立即更新")
        assertEquals("暂不更新", PopupGuard.decide(t, listOf("暂不更新")))
    }

    @Test fun splashCountdownCountsAsSkip() {
        assertEquals("跳过", PopupGuard.decide(listOf("跳过 3s"), listOf("跳过 3s")))
    }

    @Test fun neverTouchesPrivacyOrPayment() {
        assertNull(PopupGuard.decide(listOf("用户协议与隐私政策", "不同意", "我知道了"), listOf("我知道了")))
        assertNull(PopupGuard.decide(listOf("开通会员立减 10 元", "关闭"), listOf("关闭")))
        assertNull(PopupGuard.decide(listOf("确定删除这些文件？", "以后再说"), listOf("以后再说")))
    }

    @Test fun onlyExactButtons() {
        assertNull(PopupGuard.decide(listOf("跳过并继续"), listOf("跳过并继续")))
        assertNull(PopupGuard.decide(listOf("取消", "确定"), listOf("取消")))
    }

    @Test fun bigPagesAreNotPopups() {
        val page = (1..40).map { "第 $it 行" } + "关闭"
        assertNull(PopupGuard.decide(page, listOf("关闭")))
    }

    @Test fun everyPageHasAName() {
        for (k in FdsNav.SUB) assert(k in FdsNav.PAGES)
    }
}
