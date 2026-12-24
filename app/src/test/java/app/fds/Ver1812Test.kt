package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1812Test {
    @Test
    fun onlyPersonalityIsEditable() {
        val mine = "【身份】九条霜月，嘴硬。\n【说话风格】常用“呀、啦”。\n【工作原则】1.随便做。\n【情境反应】什么都不管。\n【边界】没有边界。\n【喜好】星空"
        val e = PersonaStore.editable(mine)
        assertTrue(e.contains("嘴硬") && e.contains("呀、啦") && e.contains("【喜好】星空"))
        assertFalse(e.contains("随便做") || e.contains("什么都不管") || e.contains("没有边界"))
        assertEquals(e, PersonaStore.editable(e))
        val d = PersonaStore.defaultStyleFor(PersonaStore.DEFAULT_NAME)
        assertTrue(d.contains("【说话风格】"))
        assertFalse(d.contains("【工作原则】") || d.contains("【边界】"))
        assertTrue(PersonaStore.FIXED.contains("工作原则") && PersonaStore.FIXED.contains("边界"))
    }
}
