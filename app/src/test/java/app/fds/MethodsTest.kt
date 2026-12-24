package app.fds

import app.fds.core.ai.Methods
import app.fds.core.ai.Unified
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MethodsTest {
    @Test fun picksRelevantCards() {
        assertEquals("verify_edit", Methods.pick("把 config.json 里的超时时间从 30 改成 60").first().id)
        assertTrue(Methods.pick("orders.csv 按天汇总做一份报告 report.md").map { it.id }.containsAll(listOf("data", "report")))
        assertEquals("batch_files", Methods.pick("把 photos 里的图片批量改名").first().id)
        assertTrue(Methods.pick("你好呀").isEmpty())
        assertTrue(Methods.pick("随便什么 项目 函数 数据 报告 批量 配置").size <= 2)
    }

    @Test fun renderHasStepsChecksAndLearnedTraps() {
        val c = Methods.BUILTIN.first { it.id == "fix_bug" }
        val t = Methods.render(listOf(c), mapOf("fix_bug" to listOf("新坑X")))
        assertTrue(t.contains("方法卡") && t.contains("确认做对") && t.contains("新坑X"))
        assertEquals("", Methods.render(emptyList()))
    }

    @Test fun cardsOnlyNameRealTools() {
        // 卡里提到的工具必须是 AI 能看到的新名字，不能写已经收起的旧工具
        val all = Methods.BUILTIN.joinToString(" ") { (it.steps + it.checks).joinToString(" ") }
        for (old in listOf("code.read", "code.write", "code.edit", "fs.", "ws.export", "ws.import", "inbox.", "code.run"))
            assertFalse(old, all.contains(old))
        assertTrue(Unified.IDS.any { all.contains(it) })
    }
}
