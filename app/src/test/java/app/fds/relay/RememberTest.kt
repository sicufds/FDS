package app.fds.relay

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RememberTest {
    @Test fun nameFragmentsNoLongerDecide() {
        for (t in listOf("screen.swipe", "screen.tap_keys", "memory.recall")) assertEquals(t, Remember.key(t))
        for (t in listOf("code.rm", "fs.delete", "inbox.clear", "root.shell", "sms.compose", "unknown.tool")) assertNull(t, Remember.key(t))
    }

    @Test fun webIsRememberedPerSiteAndUploadSeparately() {
        val a = Remember.key("web.call", "https://API.github.com/x?y=1")
        assertEquals("web.call@api.github.com", a)
        assertNotEquals(a, Remember.key("web.call", "https://github.com/x"))
        assertNotEquals(a, Remember.key("web.call", "https://api.github.com.evil.example/x"))
        assertEquals("web.call.upload@api.github.com", Remember.key("web.call", "https://api.github.com/x", upload = true))
        for (bad in listOf("", "http://github.com", "https://u@github.com/", "https://github.com:8443/", "https://localhost/", "https://", "nonsense"))
            assertNull(bad, Remember.key("web.call", bad))
    }

    @Test fun groupsDoNotOverlapAndEveryDeclaredToolIsClassified() {
        assertTrue((Remember.ONCE intersect Remember.TOOL).isEmpty() && (Remember.SITE intersect Remember.TOOL).isEmpty())
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val ids = root.walk().filter { it.extension == "kt" }.flatMap {
            Regex("ToolDescriptor\\(\\s*(?:id = )?\"([a-z_]+(?:\\.[a-z_0-9]+)*)\"").findAll(it.readText()).map { m -> m.groupValues[1] }
        }.toSet()
        assertTrue("found ${ids.size}", ids.size > 80)
        assertEquals(emptySet<String>(), ids - Remember.ONCE - Remember.TOOL - Remember.SITE - Remember.APP)
    }
}
