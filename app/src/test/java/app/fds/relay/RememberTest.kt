package app.fds.relay

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RememberTest {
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
