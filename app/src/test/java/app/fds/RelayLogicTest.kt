package app.fds

import app.fds.relay.RelayLogic
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayLogicTest {
    private val apps = listOf("设置" to "com.android.settings", "设置向导" to "com.x.wizard", "微信" to "com.tencent.mm")

    @Test
    fun picksExactNameFirst() {
        assertEquals("com.android.settings", RelayLogic.pickPackage(apps, "设置"))
        assertEquals("com.tencent.mm", RelayLogic.pickPackage(apps, "com.tencent.mm"))
        assertEquals("com.x.wizard", RelayLogic.pickPackage(apps, "向导"))
        assertNull(RelayLogic.pickPackage(apps, "抖音"))
    }

    @Test
    fun mapsTools() {
        val tap = RelayLogic.map("screen_tap", buildJsonObject { put("text", "电池") }) { null }
        assertEquals("screen.tap", tap.mapped!!.toolId)
        val point = RelayLogic.map("screen_tap", buildJsonObject { put("x", 10.6); put("y", 20) }) { null }
        assertEquals("screen.tap_point", point.mapped!!.toolId)
        assertEquals(JsonPrimitive(10), point.mapped!!.args["x"])
        assertNotNull(RelayLogic.map("screen_tap", buildJsonObject { }) { null }.error)
        val open = RelayLogic.map("open_app", buildJsonObject { put("name", "设置") }) { RelayLogic.pickPackage(apps, it) }
        assertEquals(JsonPrimitive("com.android.settings"), open.mapped!!.args["package"])
        assertNotNull(RelayLogic.map("open_app", buildJsonObject { put("name", "抖音") }) { null }.error)
        assertNotNull(RelayLogic.map("rm_rf", buildJsonObject { }) { null }.error)
        assertEquals("screen.read", RelayLogic.map("screen_read", buildJsonObject { }) { null }.mapped!!.toolId)
    }

    @Test
    fun reconnectBackoffIsBounded() {
        assertEquals(2L, RelayLogic.backoffSeconds(0))
        assertEquals(60L, RelayLogic.backoffSeconds(10))
    }

    @Test
    fun longWaitsAreCapped() {
        val m = RelayLogic.fitTimeout(RelayLogic.Mapped("gh.runs", buildJsonObject { put("repo", "a/b"); put("wait_seconds", 240) }))
        assertEquals("80", (m.args["wait_seconds"] as JsonPrimitive).content)
        assertEquals("a/b", (m.args["repo"] as JsonPrimitive).content)
        val k = RelayLogic.fitTimeout(RelayLogic.Mapped("screen.read", buildJsonObject { }))
        assertEquals("screen.read", k.toolId)
    }

    @Test
    fun genericCall() {
        val m = RelayLogic.map("fds_call", buildJsonObject {
            put("tool", "screen.scroll"); put("args", buildJsonObject { put("direction", "down") })
        }) { null }.mapped!!
        assertEquals("screen.scroll", m.toolId)
        assertEquals("down", (m.args["direction"] as JsonPrimitive).content)
        assertNotNull(RelayLogic.map("fds_call", buildJsonObject { }) { null }.error)
    }

    @Test
    fun commandsAreRecognisedOnlyByTheirOwnEntry() {
        fun call(tool: String, line: String?) = RelayLogic.command("fds_call", buildJsonObject { put("tool", tool); put("args", buildJsonObject { line?.let { put("command", it) } }) })
        assertEquals("fds file ls", call("fds", "fds file ls")); assertEquals("", call("fds", null))
        assertEquals("fds file ls /sdcard", call("fds file ls /sdcard", null))
        assertEquals("fds undo", RelayLogic.command("fds", buildJsonObject { put("command", "fds undo") }))
        assertEquals("fds undo", RelayLogic.command("fds_read", buildJsonObject { put("command", "fds undo") }))
        // 其他工具的参数里出现命令文字，一律不当命令
        assertNull(call("fs.write", "fds file rm /sdcard/a")); assertNull(call("fds.help", "fds file ls"))
        assertNull(RelayLogic.command("screen_tap", buildJsonObject { put("command", "fds undo") }))
    }

    @Test
    fun appNamesMatchWithoutListingProtectedApps() {
        val apps = listOf("微信" to "com.tencent.mm", "微信读书" to "com.tencent.weread", "支付宝" to "com.eg.pay", "支付助手" to "com.x.y")
        fun m(n: String) = RelayLogic.matchApps(apps, n) { it == "com.eg.pay" }.map { it.first }
        assertEquals(listOf("微信"), m("微信")); assertEquals(listOf("微信", "微信读书"), m("微")); assertEquals(listOf("支付助手"), m("支付"))
        assertEquals(listOf("微信读书"), m("com.tencent.weread")); assertTrue(m(" ").isEmpty())
    }

    @Test
    fun otherNamesForToolAndArgsAreUnderstood() {
        val a = kotlinx.serialization.json.Json.parseToJsonElement("""{"name":"fds","arguments":{"command":"fds undo"}}""") as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertEquals("fds undo", app.fds.relay.RelayLogic.command("fds_call", a))
        val b = kotlinx.serialization.json.Json.parseToJsonElement("""{"name":"calc.eval","arguments":{"expr":"1"}}""") as kotlinx.serialization.json.JsonObject
        val m = app.fds.relay.RelayLogic.map("fds_call", b) { null }.mapped!!
        org.junit.Assert.assertEquals("calc.eval", m.toolId); org.junit.Assert.assertEquals("1", (m.args["expr"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    private fun obj(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
    private fun kotlinx.serialization.json.JsonObject.s(k: String) = (this[k] as kotlinx.serialization.json.JsonPrimitive).content

    /** ChatGPT 用代码拆结果：以前长文件从中间切断，解析失败，它拿到的是 {}。 */
    @Test
    fun longResultsStayValidAndSayHowToGoOn() {
        val lines = (1..900).map { "$it| val x$it = \"第 $it 行\\t\" // 说明" }
        val r = RelayLogic.deliver(buildJsonObject { put("path", "repos/a/b.kt"); put("total_lines", 900); put("content", lines.joinToString("\n")) }.toString())
        assertTrue(r.length <= 20_000 && r.length > 15_000); val o = obj(r)
        assertNull(o["content"]); assertEquals("900", o.s("total_lines")); assertEquals("repos/a/b.kt", o.s("path"))
        val got = o.s("text").lines(); assertEquals(lines.take(got.size), got)
        assertTrue(o.s("cut"), o.s("cut").contains("只给到第 ${got.size} 行") && o.s("cut").contains("from_line=${got.size + 1}"))
        // 清单也一样：少给几项，但每一项都完整
        val l = obj(RelayLogic.deliver(buildJsonObject { put("count", 3000); put("files", kotlinx.serialization.json.JsonArray((1..3000).map { kotlinx.serialization.json.JsonPrimitive("repos/a/src/file$it.kt") })) }.toString()))
        val n = (l["files"] as kotlinx.serialization.json.JsonArray).size; assertTrue(n in 300..2999); assertTrue(l.s("cut").contains("前 $n 项，共 3000 项"))
    }

    @Test
    fun shortResultsOnlyRenameTheBody() {
        val o = obj(RelayLogic.deliver("""{"path":"a","content":"1| {\"content\":1}"}""")); assertEquals(listOf("path", "text"), o.keys.toList()); assertEquals("1| {\"content\":1}", o.s("text"))
        val both = """{"text":"a","content":"b"}"""; assertEquals(both, RelayLogic.deliver(both))
        for (s in listOf("没成功：文件不存在", "{不是 JSON", "[1,2]", "{\"ok\":true}")) assertEquals(s, RelayLogic.deliver(s))
        // 一整行就超长、表情从中间断开、嵌套的大对象：都还是合法 JSON，不超长
        for (big in listOf("x".repeat(60_000), "😀".repeat(30_000), "\n".repeat(50_000), "\"".repeat(40_000))) {
            val r = RelayLogic.deliver(buildJsonObject { put("content", big) }.toString()); assertTrue(r.length in 9_000..20_000)
            val t = obj(r).s("text"); assertTrue(big.startsWith(t)); assertFalse(t.last().isHighSurrogate()); assertTrue(obj(r).s("cut").contains("前 ${t.length} 字，共 ${big.length} 字")) }
        val nested = buildJsonObject { put("ok", true); put("tree", buildJsonObject { for (i in 1..3000) put("k$i", "value $i") }) }.toString()
        val r = RelayLogic.deliver(nested); assertTrue(r.length <= 20_000); assertEquals("true", obj(r).s("ok")); assertTrue(obj(r).s("cut").contains("tree"))
    }
}
