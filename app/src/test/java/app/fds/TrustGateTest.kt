package app.fds

import app.fds.relay.TrustGate
import app.fds.relay.TrustGate.Decision
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class TrustGateTest {
    private fun j(s: String) = Json.parseToJsonElement(s) as JsonObject
    private val none = j("{}")

    @Test fun everydayActionsAreAutomatic() {
        val g = TrustGate()
        assertEquals(Decision.AUTO, g.judge("code.write", none, "写代码文件", false, true).decision)
        assertEquals(Decision.AUTO, g.judge("code.exec", none, "运行工作区代码", false, false).decision)
        assertEquals(Decision.AUTO, g.judge("screen.read", none, "读屏幕", true, true).decision)
    }

    @Test fun moneyIsBlockedDeleteIsAsked() {
        val g = TrustGate()
        assertEquals(Decision.BLOCK, g.judge("screen.tap", none, "点击「立即支付」", false, false).decision)
        assertEquals(Decision.ASK, g.judge("fs.delete", none, "删除 Download/a.txt", false, false).decision)
    }

    @Test fun moneyWordsInTextAreNotActions() {
        val g = TrustGate()
        // 问别的 AI、搜文件、写文档时出现「余额/密码」这类词，不是在付钱或输密码
        assertEquals(Decision.AUTO, g.judge("web.ask_ai", none, "问 ChatGPT：钱包充值、密码规则怎么设计", true, true).decision)
        assertEquals(Decision.AUTO, g.judge("file.list", none, "在代码里搜「密码」", true, true).decision)
        assertEquals(Decision.AUTO, g.judge("file.write", none, "写文件：支付模块说明", false, true).decision)
        assertEquals(Decision.ASK, g.judge("ai_app.ask", none, "问 DeepSeek：怎么充值", false, false).decision)
        // 真正动手的仍然拦
        assertEquals(Decision.BLOCK, g.judge("screen.type_text", none, "在密码框输入", false, false).decision)
        assertEquals(Decision.BLOCK, g.judge("web.call", j("""{"url":"https://pay.example.com/支付"}"""), "调用", false, false).decision)
    }

    @Test fun uploadAskedOncePerHostThenTrusted() {
        val g = TrustGate()
        val a = j("""{"url":"https://x-y.hf.space/gradio_api/upload","upload":"files/a.png"}""")
        val v = g.judge("web.call", a, "上传", false, false)
        assertEquals(Decision.ASK, v.decision)
        g.trust(v.key)
        assertEquals(Decision.AUTO, g.judge("web.call", a, "上传", false, false).decision)
        // 另一个网站重新问
        assertEquals(Decision.ASK, g.judge("web.call", j("""{"url":"https://evil.com/u","upload":"files/a.png"}"""), "上传", false, false).decision)
    }

    @Test fun afterReadingTheWebSendingOutIsAskedEvenIfTrusted() {
        val g = TrustGate()
        val v = g.judge("share.text", none, "分享文字", false, false)
        assertEquals(Decision.ASK, v.decision)
        g.trust(v.key)
        assertEquals(Decision.AUTO, g.judge("share.text", none, "分享文字", false, false).decision)
        g.after("web.fetch")
        assertEquals(Decision.ASK, g.judge("share.text", none, "分享文字", false, false).decision)
        // 读过网页不影响普通动作
        assertEquals(Decision.AUTO, g.judge("code.write", none, "写代码文件", false, true).decision)
        g.reset()
        assertEquals(Decision.ASK, g.judge("share.text", none, "分享文字", false, false).decision)
    }
}
