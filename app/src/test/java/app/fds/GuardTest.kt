package app.fds

import app.fds.core.ai.Protect
import app.fds.tools.device.SymbolIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GuardTest {
    @Test fun protectedZones() {
        for (p in listOf("repos/x/.github/workflows/ci.yml", "repos/x/app/build.gradle.kts", "repos/x/settings.gradle",
                "repos/x/gradle.properties", "repos/x/app/src/main/AndroidManifest.xml", "repos/x/app/src/test/java/A.kt",
                "repos/x/app/src/main/java/app/fds/WorkExam.kt", "/repos/x/key.jks"))
            assertNotNull(p, Protect.blocked(p))
        for (p in listOf("repos/x/app/src/main/java/app/fds/Ui.kt", "files/build.gradle", "app/main.py", null))
            assertNull(p, Protect.blocked(p))
    }

    @Test fun symbolFindsDefinitionAndUses() {
        val files = sequenceOf(
            "a/Loop.kt" to "class AgentLoop(x: Int) {\n    fun runTask(g: String) = g\n}",
            "b/Use.kt" to "val l = AgentLoop(1)\nl.runTask(\"hi\")\nfun String.runTask2() = 1"
        )
        val (d, r) = SymbolIndex.find(files, "runTask")
        assertEquals(1, d.size); assertEquals("a/Loop.kt", d[0].file); assertEquals(2, d[0].line)
        assertEquals(1, r.size); assertEquals("b/Use.kt", r[0].file)
        val (d2, r2) = SymbolIndex.find(files, "AgentLoop")
        assertEquals("a/Loop.kt", d2.single().file); assertEquals(1, r2.size)
    }
}
