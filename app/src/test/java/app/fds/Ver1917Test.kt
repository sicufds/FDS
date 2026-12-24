package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1917Test {

    @Test
    fun benchRolesAndTools() {
        assertTrue(FocusBench.allowedTool("code.edit"))
        assertFalse(FocusBench.allowedTool("screen.tap"))
        assertFalse(FocusBench.allowedTool("open_app"))
        assertEquals(listOf("检查员"), FocusBench.followers(FocusBench.DEFAULT_ROLES).map { it.name })
        assertEquals("检查员", FocusBench.roleOf("xx【你在这张台上的角色：检查员】yy"))
    }
}
