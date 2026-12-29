package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.ToolEffects.Rule
import app.fds.relay.Remember
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ToolEffectsTest {
    private fun of(id: String, vararg a: Pair<String, String>) = ToolEffects.of(id) { k -> a.toMap()[k].orEmpty() }

    @Test fun everyToolIsClassifiedAndUnknownIsNull() {
        val listed = Remember.ONCE + Remember.TOOL + Remember.SITE + Remember.APP
        assertEquals(emptySet<String>(), listed - ToolEffects.ids)
        assertEquals(emptySet<String>(), ToolEffects.ids - listed)
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val declared = root.walk().filter { it.extension == "kt" }.flatMap {
            Regex("ToolDescriptor\\(\\s*(?:id = )?\"([a-z_]+(?:\\.[a-z_0-9]+)*)\"").findAll(it.readText()).map { m -> m.groupValues[1] }
        }.toSet()
        assertEquals(emptySet<String>(), declared - ToolEffects.ids - ToolEffects.ROUTED)
        for (id in ToolEffects.ROUTED + "nope" + "") assertNull(id, of(id))
    }

    @Test fun webCallFollowsWhatItActuallySends() {
        assertEquals(setOf(Effect.NETWORK), of("web.call", "url" to "https://a.b")!!.network)
        for (a in listOf("json" to "{}", "upload" to "files/a", "method" to "post", "method" to "PUT"))
            assertTrue("$a", Effect.UPLOAD in of("web.call", a)!!.network)
        assertTrue(Cls.D1 in of("web.call", "upload" to "files/a")!!.classes)
    }

    @Test fun networkEffectsMatchClasses() {
        for (id in ToolEffects.ids) {
            val e = of(id)!!
            assertTrue(id, e.main in e.classes)
            assertEquals(id, e.classes.any { it == Cls.E1 || it == Cls.E2 || it == Cls.E3 || it == Cls.E4 }, e.network.any { it != Effect.READ_NOTIFICATION })
            assertEquals(id, Cls.E4 in e.classes, Effect.USE_ACCOUNT in e.network)
            assertEquals(id, Cls.E4 in e.classes, e.accountService != null)
            assertEquals(id, Cls.E3 in e.classes, Effect.SEND_NOTIFICATION in e.network)
            assertEquals(id, Cls.P1 in e.classes, Effect.READ_NOTIFICATION in e.network)
            if (Effect.UPLOAD in e.network) assertTrue(id, Cls.E2 in e.classes)
        }
    }

    @Test fun argumentsNarrowOnlyWhenProven() {
        assertTrue(Cls.D2 in of("vision.look", "path" to "Download/a.png")!!.classes)
        assertTrue(Cls.D2 in of("vision.look", "path" to "files/../../a.png")!!.classes)
        assertFalse(Cls.D2 in of("vision.look", "path" to "files/a.png")!!.classes)
        assertTrue(Cls.D2 in of("image.edit", "path" to "files/a.png", "out" to "Download/b.png")!!.classes)
        assertTrue(Cls.D2 in of("image.view", "path" to "Download/a.png")!!.classes)
        assertEquals(setOf(Cls.D1), of("image.view", "path" to "files/a.png")!!.classes)
        assertEquals(setOf(Cls.B, Cls.D1), of("screen.capture")!!.classes)
        assertTrue(Cls.E1 in of("device.open_link")!!.classes)
        assertFalse(Cls.E1 in of("device.open_link", "url" to "geo:0,0?q=a")!!.classes)
        assertTrue(Cls.P1 in of("screen.nav", "action" to "notifications")!!.classes)
    }

    @Test fun levelTable() {
        for (c in Cls.values()) assertEquals(Rule.DENY, ToolEffects.rule(Level.CHAT, c))
        for (l in Level.values()) {
            assertNull(ToolEffects.rules(l, of("root.shell")!!)); assertNull(ToolEffects.rules(l, of("social.mark")!!))
        }
        assertNull(ToolEffects.rules(Level.Z, of("root.debloat")!!))
        assertEquals(Rule.ASK, ToolEffects.rule(Level.G, Cls.C2)); assertEquals(Rule.DIRECT, ToolEffects.rule(Level.T, Cls.C2))
        assertEquals(mapOf(Cls.F to Rule.LISTED, Cls.E2 to Rule.LISTED, Cls.D1 to Rule.DIRECT), ToolEffects.rules(Level.G, of("gh.push")!!))
        // 级别越高限制不会变严
        val order = listOf(Rule.DIRECT, Rule.LISTED, Rule.ASK, Rule.DENY)
        for (c in Cls.values()) if (c != Cls.E3 && c != Cls.E4) Level.values().map { order.indexOf(ToolEffects.rule(it, c)) }.zipWithNext { a, b -> assertTrue("$c", b <= a) }
    }

    @Test fun notificationContentIsCheckedByWhoReceivesIt() {
        val cloud = setOf(Effect.FORWARD_TO_PROVIDER); val others = setOf(Effect.FORWARD_NOTIFICATION)
        for (id in listOf("notifications.read", "screen.read", "screen.read_image", "social.inbox", "fds.task_result")) {
            val e = of(id)!!
            assertEquals(id, emptySet<Effect>(), ToolEffects.delivery(id, e, Recipient.ON_DEVICE))
            assertEquals(id, cloud, ToolEffects.delivery(id, e, Recipient.OWN_CLOUD_MODEL))
            assertEquals(id, cloud, ToolEffects.delivery(id, e, Recipient.EXTERNAL_AGENT))
            assertEquals(id, others, ToolEffects.delivery(id, e, Recipient.THIRD_PARTY))
        }
        // 普通读屏不受影响；专门读通知的工具不能靠「没露出来」豁免
        for (r in Recipient.values().filter { it != Recipient.ON_DEVICE }) {
            assertEquals(emptySet<Effect>(), ToolEffects.delivery("screen.read", of("screen.read")!!, r, notificationVisible = false))
            assertTrue(ToolEffects.delivery("notifications.read", of("notifications.read")!!, r, notificationVisible = false).isNotEmpty())
            for (id in listOf("calc.eval", "code.phone", "plan.run")) assertEquals(id, emptySet<Effect>(), ToolEffects.delivery(id, of(id)!!, r))
        }
    }

    @Test fun withheldResultCarriesNoContent() {
        val raw = Json.parseToJsonElement("""{"count":2,"notifications":[{"app":"银行","title":"秘密","text":"正文"}]}""").jsonObject
        val out = ToolEffects.withheld("notifications.read", raw)
        assertEquals("2", out["count"].toString())
        for (word in listOf("银行", "秘密", "正文")) assertFalse(word, word in out.toString())
        assertFalse("count" in ToolEffects.withheld("social.inbox", raw))
    }
}
