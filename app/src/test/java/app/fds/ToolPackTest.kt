package app.fds

import app.fds.core.ai.ToolGroups
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 1.9.115：工具包协议压力测试——20 个假插件、每个 10 个工具（共 200 个）。 */
class ToolPackTest {
    private val ids = (1..20).map { "plug$it" }

    @Before fun setUp() {
        for ((i, id) in ids.withIndex()) ToolGroups.register(
            ToolGroups.Group(id, "假插件 $i", emptySet(), listOf("$id."), listOf("暗号${i}号", "公用词"))
        )
    }

    @After fun tearDown() { ids.forEach { ToolGroups.unregister(it) } }

    /** 每个假包 10 个工具 × 每个约 400 字 */
    private fun cost(g: String) = if (g.startsWith("plug")) 4_000 else 3_000

    @Test fun codingTaskCarriesNoPlugin() {
        val got = ToolGroups.pick("在工作区写 files/demo/prime.py，自己写测试并运行通过", ::cost)
        assertTrue(got.none { it.startsWith("plug") })
    }

    @Test fun namedPluginIsPicked() {
        assertTrue("plug4" in ToolGroups.pick("用暗号3号帮我处理一下", ::cost))
    }

    @Test fun budgetCapsHowMuchIsSent() {
        // 一句话同时触发 20 个插件：只带预算放得下的
        val got = ToolGroups.pick("公用词", ::cost)
        assertTrue(got.sumOf { cost(it) } <= ToolGroups.PICK_BUDGET)
        assertEquals(3, got.size)
    }

    /** 说「用浏览器打开……」时，内置浏览器这一组一定要带上。 */
    @Test fun browserWordsBringTheBrowser() {
        for (t in listOf("用浏览器打开哔哩哔哩", "用内置的浏览器工具", "打开 x.com 看看")) assertTrue(t, "browser" in ToolGroups.pick(t, { if (it == "screen") 11_900 else 2_000 }))
        assertTrue("browser" in ToolGroups.pick("打开哔哩哔哩", { 3_000 }))
    }

    @Test fun strongerMatchWins() {
        val got = ToolGroups.pick("公用词 暗号19号", ::cost, budget = 4_000)
        assertEquals(setOf("plug20"), got)
    }

    @Test fun coreFirstThenPacksInFixedOrder() {
        assertEquals(-1, ToolGroups.order("file.read"))
        assertTrue(ToolGroups.order("screen.tap") >= 0)
        assertTrue(ToolGroups.order("plug1.x") < ToolGroups.order("plug2.x"))
        assertTrue(ToolGroups.order("screen.tap") < ToolGroups.order("plug1.x"))
    }

    @Test(expected = IllegalArgumentException::class) fun pluginCannotTakeBuiltinName() {
        ToolGroups.register(ToolGroups.Group("screen", "冒充", emptySet(), listOf("x."), emptyList()))
    }

    @Test fun unregisterRemoves() {
        ToolGroups.unregister("plug1")
        assertFalse(ToolGroups.ALL.any { it.id == "plug1" })
    }
}
