package app.fds

import org.junit.Assert.*
import org.junit.Test

/** 底部四页和直达地址：旧地址一直有效，每个地址都有归属，返回时亮着的页不会错。 */
class NavTest {
    @Test fun everyAddressHasAHome() {
        val main = MAIN_TABS.map { it.first }.toSet(); assertEquals(listOf("智能体", "行动", "工具", "本机"), MAIN_TABS.map { it.second })
        for (p in FdsNav.PAGES.keys) assertTrue(p, FdsNav.home(p) in main + Tab.RECORDS)
        // 改版以前公开过的地址，别的应用和智能体可能还在用
        for (p in listOf("act", "chat", "records", "me", "bench", "model", "wallet", "undo", "selfcheck", "setup", "caps", "relay", "team", "wf", "webtools", "gh", "env", "toolbox", "shizuku", "memory", "demo", "log", "term", "about")) assertTrue(p, p in FdsNav.PAGES)
        assertEquals(Tab.TOOLS, FdsNav.home("gh")); assertEquals(Tab.AGENTS, FdsNav.home("toolbox")); assertEquals(Tab.RECORDS, FdsNav.home("undo")); assertEquals(Tab.DEVICE, FdsNav.home("shizuku"))
        // 本机页自己打开的面板，必须先切到本机页才有人接
        for (p in FdsNav.SUB) assertEquals(p, Tab.DEVICE, FdsNav.home(p))
    }
    @Test fun theRightTabStaysLit() {
        for ((t, _) in MAIN_TABS) for (from in 0..13) assertEquals(t, Tab.root(t, from))
        assertEquals(Tab.ACT, Tab.root(Tab.RECORDS, Tab.AGENTS)); assertEquals(Tab.ACT, Tab.root(Tab.TASK, Tab.AGENTS)); assertEquals(Tab.DEVICE, Tab.root(Tab.SUB, Tab.ACT))
        assertEquals(Tab.AGENTS, Tab.root(Tab.RIGHTS, Tab.AGENTS)); assertEquals(Tab.TOOLS, Tab.root(Tab.FOCUS, Tab.TOOLS)); assertEquals(Tab.ACT, Tab.root(Tab.TERM, Tab.RECORDS)); assertEquals(Tab.DEVICE, Tab.root(Tab.SYSTEM, Tab.SUB))
        for (t in 0..13) for (f in 0..13) assertTrue(Tab.root(t, f) in MAIN_TABS.map { it.first })
    }
}
