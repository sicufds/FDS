package app.fds

import app.fds.tools.dev.GitHub
import app.fds.tools.dev.LogDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubLogicTest {
    @Test fun blobShaMatchesGit() {
        // git hash-object of "hello\n"
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", GitHub.blobSha("hello\n".toByteArray()))
    }

    @Test fun logDigestPicksErrors() {
        val log = """
            2026-11-26T10:00:00.1234567Z > Task :app:compileDebugKotlin
            2026-11-26T10:00:01.0000000Z some noise
            2026-11-26T10:00:02.0000000Z e: file:///home/runner/app/src/main/java/app/fds/X.kt:12:5 Unresolved reference 'dp'.
            2026-11-26T10:00:03.0000000Z more noise
            2026-11-26T10:00:04.0000000Z * What went wrong:
            2026-11-26T10:00:04.0000000Z Execution failed for task ':app:compileDebugKotlin'.
        """.trimIndent()
        val d = LogDigest.extract(log)
        assertTrue(d.contains("X.kt:12:5 Unresolved reference"))
        assertTrue(d.contains("Execution failed"))
        assertTrue(!d.contains("2026-11-26T"))
        assertTrue(!d.contains("some noise"))
    }

    @Test fun logDigestFallsBackToTail() {
        val d = LogDigest.extract((1..100).joinToString("\n") { "line $it" })
        assertTrue(d.endsWith("line 100"))
        assertTrue(!d.contains("line 1\n"))
    }

    @Test fun scriptsKeepTheirMode() {
        val tree = kotlinx.serialization.json.Json.parseToJsonElement("""{"tree":[{"path":"gradlew","mode":"100755","type":"blob"},{"path":"a","mode":"040000","type":"tree"},{"path":"a/b.kt","mode":"100644","type":"blob"}]}""") as kotlinx.serialization.json.JsonObject
        assertEquals(mapOf("gradlew" to "100755", "a/b.kt" to "100644"), app.fds.tools.dev.GitHub.modes(tree))
    }
}
