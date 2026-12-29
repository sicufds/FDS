package app.fds

import app.fds.tools.user.PermSwitches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1818Test {
    @Test
    fun permSwitchesParse() {
        assertEquals(listOf("files", "web"), PermSwitches.parse("files, web").map { it.id })
        assertEquals(listOf("files"), PermSwitches.parse("FILES，code，files").map { it.id })
        assertTrue(PermSwitches.parse("code").isEmpty())
        assertTrue(PermSwitches.prefixesFor("files").containsAll(listOf("fs.", "doc.", "image.")))
        assertTrue(PermSwitches.prefixesFor("").isEmpty())
        assertTrue(!PermSwitches.byId("root")!!.canToggle)
    }

    @Test
    fun headerStatus() {
        assertEquals("正在思考…", ChatView.headerStatus(true, true, 1, "在写日记 ✏"))
        assertEquals("等待您的回复", ChatView.headerStatus(false, true, 5, "在写日记 ✏"))
        assertEquals("在写日记 ✏", ChatView.headerStatus(false, true, 90, "在写日记 ✏"))
        assertEquals("在写日记 ✏", ChatView.headerStatus(false, false, 5, "在写日记 ✏"))
        assertEquals("上下文持续保留", ChatView.headerStatus(false, false, null, null))
    }
}
