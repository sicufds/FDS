package app.fds.modules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleViewTest {
    private fun det(v: Int, vararg req: String) = ModuleGateway.Details(ModuleGateway.Ref("m", v, "h$v"), ModuleGateway.Kind.CONTENT,
        "t", "s", "signer", "k", 2048, emptyList(), emptyList(), req.map { ModuleGateway.ToolRequest(it, "single") })

    @Test fun commandsOnlyForAllowedActionsWithRefs() {
        val a = ModuleGateway.Item("m", ModuleGateway.Status.ENABLED, det(1), det(2),
            setOf(ModuleGateway.Action.UPDATE, ModuleGateway.Action.DISABLE), null)
        val c = ModuleView.commands("r1", a)
        assertEquals(listOf(ModuleGateway.Action.UPDATE, ModuleGateway.Action.DISABLE), c.map { it.action })
        assertEquals(2, c[0].target.versionCode); assertEquals(1, c[1].target.versionCode)
        assertTrue(c.all { it.revision == "r1" })
        // 没有候选就不出安装按钮
        val b = ModuleGateway.Item("m", ModuleGateway.Status.BROKEN, null, null, setOf(ModuleGateway.Action.INSTALL), "坏了")
        assertTrue(ModuleView.commands("r", b).isEmpty())
    }

    @Test fun diffShowsAddedAndRemovedPermissions() {
        val (add, gone) = ModuleView.requestDiff(det(1, "calc.eval"), det(2, "web.fetch"))
        assertEquals(listOf("web.fetch（single）"), add); assertEquals(listOf("calc.eval（single）"), gone)
    }

    @Test fun offGatewayStaysOff() {
        assertTrue(!ModuleGateway.current.snapshot().ready)
        assertEquals("2 KB", ModuleView.size(2048))
    }
}
