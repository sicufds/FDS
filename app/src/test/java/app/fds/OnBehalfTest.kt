package app.fds

import app.fds.OnBehalf.Entry
import app.fds.core.cage.CageGate
import app.fds.core.cage.CageGate.Decision
import app.fds.core.cage.CageGate.Verdict
import app.fds.core.cage.Cls
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.Grant
import org.junit.Assert.*
import org.junit.Test

class OnBehalfTest {
    @Test fun aConnectionIsMatchedToTheAiThatWasAsked() {
        assertTrue(OnBehalf.mayBe("chatgpt", "ChatGPT")); assertTrue(OnBehalf.mayBe("com.openai.chatgpt", "OpenAI Codex"))
        assertFalse(OnBehalf.mayBe("chatgpt", "Claude")); assertFalse(OnBehalf.mayBe("deepseek", "ChatGPT"))
        // 认不出就当作是，不能靠改名字绕开
        assertTrue(OnBehalf.mayBe("chatgpt", "我的助手")); assertTrue(OnBehalf.mayBe("mysite", "ChatGPT")); assertTrue(OnBehalf.mayBe("chatgpt", ""))
        // 普通的谷歌应用不是 AI
        assertNull(OnBehalf.family("com.google.android.youtube")); assertNull(OnBehalf.family("tv.danmaku.bili")); assertEquals("gemini", OnBehalf.family("com.google.android.apps.bard"))
    }

    @Test fun onlyOthersWhoAreStillWaitingCount() {
        val l = listOf(Entry(1, "chatgpt", "local:lumi", 100), Entry(2, "chatgpt", "ext:gpt", 100), Entry(3, "claude", "local:b", 100), Entry(4, "chatgpt", "local:old", 50))
        assertEquals(setOf("local:lumi"), OnBehalf.pick(l, 60, "ext:gpt", "ChatGPT"))
        assertEquals(setOf("local:b"), OnBehalf.pick(l, 60, "ext:c", "Claude")); assertEquals(emptySet<String>(), OnBehalf.pick(l, 100, "ext:gpt", "ChatGPT"))
    }

    @Test fun theStricterOfTheTwoAlwaysWins() {
        val g = setOf(Grant(Cls.D2, null, "")); val yes = Decision(Verdict.DIRECT, level = Level.T, generation = 7, apps = setOf("a"))
        val ask = Decision(Verdict.ASK, asks = setOf(Cls.C1), grants = g, rememberable = true, level = Level.T, generation = 7); val no = Decision(Verdict.DENY, "用户禁止")
        assertEquals(yes, CageGate.both(yes, yes.copy(level = Level.Z), "因为"))
        CageGate.both(yes, no, "因为").let { assertEquals(Verdict.DENY, it.verdict); assertEquals("因为用户禁止", it.reason) }
        CageGate.both(yes, ask, "因为").let { assertEquals(Verdict.ASK, it.verdict); assertEquals("因为", it.note); assertTrue(it.grants.isEmpty()); assertFalse(it.rememberable); assertEquals(7L, it.generation); assertEquals(Level.T, it.level); assertEquals(setOf("a"), it.apps) }
        CageGate.both(ask, ask, "因为").let { assertTrue("替别人办的事不能换来长期放行", it.grants.isEmpty()) }
        assertEquals(no, CageGate.both(no, yes, "因为")); assertEquals(ask, CageGate.both(ask, yes, "因为"))
        // 同意之后对方又被加了禁令，之前的同意不算数
        assertFalse(CageGate.both(yes, ask, "因为").stillCovers(CageGate.both(yes, no, "因为")))
    }
}
