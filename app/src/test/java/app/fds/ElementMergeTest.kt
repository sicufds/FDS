package app.fds

import app.fds.tools.screen.Box
import app.fds.tools.screen.Element
import app.fds.tools.screen.ElementMerge
import org.junit.Assert.assertEquals
import org.junit.Test

class ElementMergeTest {
    @Test
    fun ocrInsideLabelledNodeIsNotDuplicated() {
        val nodes = listOf(Element(Box(0, 0, 100, 50), "发送", "button", "node"))
        val r = ElementMerge.merge(nodes, listOf(Box(10, 10, 60, 40) to "发送"))
        assertEquals(1, r.size)
        assertEquals("node", r[0].source)
    }

    @Test
    fun unlabelledNodeGetsOcrText() {
        val nodes = listOf(Element(Box(0, 0, 100, 50), ElementMerge.NO_LABEL, "button", "node"))
        val r = ElementMerge.merge(nodes, listOf(Box(10, 10, 60, 40) to "搜索"))
        assertEquals("搜索", r[0].label)
        assertEquals("node+ocr", r[0].source)
    }

    @Test
    fun ocrOutsideNodesIsAdded() {
        val r = ElementMerge.merge(emptyList(), listOf(Box(0, 100, 50, 120) to "开始游戏", Box(0, 10, 50, 30) to "标题"))
        assertEquals(listOf("标题", "开始游戏"), r.map { it.label })
        assertEquals("ocr", r[0].source)
    }
}
