package app.fds

import app.fds.core.ai.Unified
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.ToolDescriptor
import app.fds.relay.RelayLogic
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGuideTest {
    private fun d(id: String) = ToolDescriptor(id, 1, id, id + " 说明。后面的话", buildJsonObject { }, RiskLevel.LOW, emptySet(), ApprovalMode.NEVER, 1000, true)

    @Test fun guideTeachesFirstAndHidesLegacy() {
        val all = Unified.facades().map { it.descriptor } + listOf(d("code.read"), d("fs.write"), d("screen.tap"), d("gh.pull"), d("methods"), d("web.search"))
        val g = RelayLogic.toolGuide(all)
        assertTrue(g.indexOf("fds file mv") in 1 until g.indexOf("【其他工具怎么用】")); assertTrue(g.indexOf("【其他工具怎么用】") < g.indexOf("【核心工具】"))
        assertTrue(g.contains("file.read") && g.contains("methods") && g.contains("screen.tap") && g.contains("gh.pull"))
        assertFalse(g.contains("code.read —") || g.contains("fs.write —"))
        assertTrue(g.indexOf("screen.tap") > g.indexOf("【技能包】"))
        assertTrue(g.indexOf("web.search") < g.indexOf("【技能包】"))
    }
}
