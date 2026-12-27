package app.fds.tools.device

import app.fds.core.ai.ToolGroups
import app.fds.core.cage.Cls
import app.fds.core.cage.Holds
import app.fds.core.cage.ToolEffects
import app.fds.core.policy.ToolConsent
import app.fds.relay.Remember
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ApkPageTest {
    private val id = "device.apk_resources"
    private val targetPkg = "example.game"
    private fun args(extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("package", targetPkg)
        extra()
    }
    private fun reject(extra: JsonObjectBuilder.() -> Unit) {
        try {
            ApkPage.parse(args(extra))
            fail("Invalid request accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun onlyMainPackageAndExplicitVersionForMorePages() {
        assertEquals(0, ApkPage.parse(args()).part)
        val p = ApkPage.parse(args { put("revision", "1-42"); put("part", 1); put("entry", "assets/关卡.json"); put("offset", 2) })
        assertEquals(targetPkg, p.pkg)
        assertEquals(2, p.offset)
        reject { put("path", "/data/app/app/base.apk") }
        reject { put("instance_id", "example.game#clone:7") }
        reject { put("twin", true) }
        reject { put("offset", 1) }
        reject { put("part", 1) }
        reject { put("entry", "assets/config.json") }
        reject { put("entry", "assets/config.json"); put("query", "game"); put("revision", "1-42") }
        reject { put("entry", "assets/../res/raw/game.xml"); put("revision", "1-42") }
        reject { put("query", "bad\nname") }
        reject { put("part", 4294967296L) }
        reject { put("limit", 0) }
        reject { put("limit", 61) }
        reject { put("limit", "3") }
        reject { put("offset", -1) }
    }
    @Test fun nestedPageStaysBoundToAnExactPublicArchiveAndRevision() {
        val path = "assets/sub/game.npk"
        val text = "config/关卡.json"
        val p = ApkPage.parse(args { put("archive",path); put("entry",text); put("revision","1-42") })
        assertEquals(path,p.archive)
        assertEquals(text,p.entry)
        assertFalse(p.configsOnly)
        assertTrue(ApkPage.parse(args { put("archive",path); put("revision","1-42"); put("configs_only",true) }).configsOnly)
        reject { put("configs_only",true) }
        reject { put("archive",path); put("revision","1-42"); put("configs_only","true") }
        reject { put("archive",path); put("revision","1-42"); put("entry",text); put("configs_only",true) }
        reject { put("archive",path) }
        reject { put("archive",path); put("revision"," ") }
        reject { put("entry",text); put("revision","1-42") }
        for (bad in listOf("private/a.npk","assets/../a.npk","assets/file.zip","assets/.npk/./a.npk")) {
            reject { put("archive",bad); put("revision","1-42") }
        }
        for (bad in listOf("/etc/test.json","../file.txt","data/../x.xml","x.bin","other.npk","x.py","a//b.json")) {
            reject { put("archive",path); put("revision","1-42"); put("entry",bad) }
        }
        reject { put("archive",path); put("revision","1-42"); put("entry",text); put("query","abc") }
        reject { put("archive",path); put("revision","1-42"); put("byte_offset",0) }
        reject { put("archive",path); put("revision","1-42"); put("query","abc||def") }
        reject { put("archive",path); put("revision","1-42"); put("query","x|".repeat(12)+"x") }
    }

    @Test fun policyTiesReadToCallingRoleAndPackage() {
        val effect = checkNotNull(ToolEffects.of(id) { "" })
        assertEquals(setOf(Cls.C1), effect.classes)
        assertTrue(Holds.FILE in effect.holds)
        assertTrue(effect.network.isEmpty())
        assertTrue(ToolConsent.each(id))
        assertTrue(id in Remember.ONCE)
        assertNull(Remember.key(id))
        assertEquals("screen", ToolGroups.groupOf(id)?.id)
        assertTrue(id in app.fds.Principals.appScopedTools)
    }
}
