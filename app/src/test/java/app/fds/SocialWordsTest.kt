package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialWordsTest {
    @Test fun lookOnlyGuard() {
        assertTrue(SocialWords.social("在 tv.danmaku.bili 里点击「投币」"))
        assertTrue(SocialWords.social("点击「未点赞，喜欢1.2万」（按钮）"))
        assertTrue(SocialWords.social("点击「发送」（按钮）"))
        assertTrue(SocialWords.social("点击「无文字的控件」（图标）"))
        assertFalse(SocialWords.social("在 com.baidu.tieba 里点击「评论 328」"))
        assertFalse(SocialWords.social("点击「分享一个我在山沟里收花生卖爆全网的故事，大家看看」"))
        assertFalse(SocialWords.social("点击「搜索」（按钮）"))
    }
}
