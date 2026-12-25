package app.fds.core

import app.fds.core.runtime.Acceptance
import app.fds.core.runtime.Contract
import app.fds.core.runtime.Envelope
import app.fds.core.runtime.Envelopes
import app.fds.core.runtime.V3Prompt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RuntimeV3Test {
    private val known = setOf("code.exec", "code.phone", "screen.tap", "screen.read", "screen.read_image", "screen.wait_for",
        "device.open_app", "device.list_apps", "screen.tap_keys", "notify.send", "file.read")

    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun parsesNativeToolCall() {
        val msg = obj("""{"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"submit_plan","arguments":"{\"kind\":\"script\",\"code\":\"print(1)\",\"outputs\":[\"a.txt\"]}"}}]}""")
        val (e, id) = Envelopes.fromMessage(msg)!!
        assertEquals("script", e.kind)
        assertEquals("c1", id)
        assertEquals(listOf("a.txt"), e.outputs)
    }

    @Test fun parsesTextProtocol() {
        val msg = obj("""{"role":"assistant","content":"好的\n<fds_plan>{\"kind\":\"answer\",\"answer\":\"42\"}</fds_plan>"}""")
        val (e, id) = Envelopes.fromMessage(msg)!!
        assertEquals("answer", e.kind)
        assertEquals("42", e.answer)
        assertNull(id)
    }

    @Test fun infersKindAndRejectsEmpty() {
        assertEquals("script", Envelopes.parse(obj("""{"code":"print(1)"}"""))!!.kind)
        assertNull(Envelopes.parse(obj("{}")))
    }

    @Test fun lintCatchesBadPlans() {
        val e = Envelopes.parse(obj("""{"kind":"plan","steps":[{"do":"fly"},{"do":"call","tool":"bank.pay"},{"do":"call","tool":"plan.run"}],"outputs":["/etc/passwd","../x"]}"""))!!
        val p = Envelopes.lint(e, known)
        assertTrue(p.any { it.contains("fly") })
        assertTrue(p.any { it.contains("bank.pay") })
        assertTrue(p.any { it.contains("套计划") })
        assertEquals(2, p.count { it.contains("outputs") })
        val ok = Envelopes.parse(obj("""{"kind":"plan","steps":[{"do":"open","app":"计算器"},{"do":"if_seen","text":"跳过","then":[{"do":"tap","text":"跳过"}]}]}"""))!!
        assertTrue(Envelopes.lint(ok, known).isEmpty())
        assertTrue(Envelopes.lint(Envelope("script", tools = listOf("secret.read")), known).any { it.contains("secret.read") })
    }

    @Test fun contractOnlyAllowsDeclaredTools() {
        val e = Envelopes.parse(obj("""{"kind":"script","code":"x","tools":["file.read"]}"""))!!
        val c = Contract.of(e, known)
        assertNull(c.check("code.exec"))
        assertNull(c.check("file.read"))
        assertNotNull(c.check("notify.send"))       // 没声明：拒绝
        assertNotNull(c.check("screen.tap"))
    }

    @Test fun contractPlanToolsComeFromSteps() {
        val e = Envelopes.parse(obj("""{"kind":"plan","steps":[{"do":"open","app":"x"},{"do":"tap","text":"y"}]}"""))!!
        val c = Contract.of(e, known)
        assertNull(c.check("device.open_app"))
        assertNull(c.check("screen.tap"))
        assertNotNull(c.check("notify.send"))
        assertNotNull(c.check("code.exec"))   // 计划里没有脚本，不能顺手跑代码
    }

    @Test fun contractBudgetAndDeadline() {
        var t = 1000L
        val c = Contract("f", setOf("a"), maxCalls = 2, deadlineMs = 2000L, now = { t })
        assertNull(c.check("a")); assertNull(c.check("a"))
        assertNotNull(c.check("a"))
        val d = Contract("f", setOf("a"), maxCalls = 9, deadlineMs = 2000L, now = { t })
        t = 3000L
        assertNotNull(d.check("a"))
    }

    @Test fun fingerprintChangesWithPlan() {
        val a = Envelope("script", code = "print(1)")
        assertEquals(Envelopes.fingerprint(a), Envelopes.fingerprint(a.copy()))
        assertNotEquals(Envelopes.fingerprint(a), Envelopes.fingerprint(a.copy(code = "print(2)")))
        assertNotEquals(Envelopes.fingerprint(a), Envelopes.fingerprint(a.copy(tools = listOf("notify.send"))))
    }

    @Test fun acceptanceChecksFiles() {
        val root = createTempDir("fdsws")
        try {
            File(root, "out").mkdirs()
            File(root, "out/a.txt").writeText("hi")
            File(root, "out/empty.txt").writeText("")
            File(root, "out/bad.pdf").writeText("not a pdf")
            File(root, "out/good.pdf").writeText("%PDF-1.4\n1 0 obj << /Type /Page >> endobj\n")
            val r = Acceptance.check(root, listOf("out/a.txt", "out/empty.txt", "out/missing.txt", "out/bad.pdf", "out/good.pdf", "../escape.txt"))
            val ok = r.items.associate { it.path to it.ok }
            assertTrue(ok["out/a.txt"]!!)
            assertFalse(ok["out/empty.txt"]!!)
            assertFalse(ok["out/missing.txt"]!!)
            assertFalse(ok["out/bad.pdf"]!!)
            assertTrue(ok["out/good.pdf"]!!)
            assertFalse(ok["../escape.txt"]!!)
            assertFalse(r.ok)
            assertTrue(Acceptance.check(root, emptyList()).ok)
        } finally { root.deleteRecursively() }
    }

    @Test fun acceptanceRejectsStaleFiles() {
        val root = createTempDir("fdsws")
        try {
            val f = File(root, "old.txt"); f.writeText("x"); f.setLastModified(1_000L)
            assertFalse(Acceptance.check(root, listOf("old.txt"), startedAt = 1_000_000L).ok)
        } finally { root.deleteRecursively() }
    }

    @Test fun promptStaysSmallWithManyTools() {
        val lines = (1..5000).map { "plug$it.tool — 做第 $it 件事（a,b,c）" }
        val p = V3Prompt.build(V3Prompt.catalog(lines), "说明".repeat(5000))
        assertTrue("提示词 " + p.length, p.length <= V3Prompt.BUDGET + 200)
        assertTrue(p.contains("submit_plan"))
        assertTrue(p.contains(V3Prompt.STEPS) && p.contains("browser.*"))
    }

    @Test fun stepToolsWalksNested() {
        val steps = Json.parseToJsonElement("""[{"do":"if_seen","text":"x","then":[{"do":"call","tool":"notify.send"}],"else":[{"do":"back"}]}]""") as JsonArray
        val t = Envelopes.stepTools(steps)
        assertTrue("notify.send" in t)
        assertTrue("screen.back" in t)
    }
}
