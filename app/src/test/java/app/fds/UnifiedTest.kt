package app.fds

import app.fds.core.ai.Unified
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnifiedTest {
    private fun j(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun r(id: String, s: String) = Unified.route(id, j(s))!!

    @Test fun readRoutesByPlace() {
        assertEquals("code.read", r("file.read", """{"path":"app/main.py","from_line":3}""").first)
        assertEquals("ws.zip", r("file.read", """{"path":"files/a.rwmod"}""").first)
        assertEquals("list", (r("file.read", """{"path":"files/a.zip"}""").second["action"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("read", (r("file.read", """{"path":"files/a.zip","entry":"x.txt"}""").second["action"] as kotlinx.serialization.json.JsonPrimitive).content)
        for (path in listOf("files/a.zip", "repos/demo/a.apk", "files/a.npk", "手机:Download/a.zip", "安装包:com.a.b/assets/res.npk")) {
            val (tool, args) = r("file.read", """{"path":"$path","entry":"a.bin","offset":257,"limit":513}""")
            assertEquals(if (path.startsWith("安装包:")) "device.apk_asset" else "file.inspect", tool)
            assertEquals("257", args["offset"].toString())
            assertEquals("513", args["limit"].toString())
        }
        assertEquals("file.inspect", r("file.read", """{"path":"files/a.zip","entry":"x.bin"}""").first)
        assertEquals("file.inspect", r("file.read", """{"path":"files/a.xlsx"}""").first)
        val p = r("file.read", """{"path":"手机:Download/a.txt"}""")
        assertEquals("doc.read", p.first)
        assertEquals("/storage/emulated/0/Download/a.txt", p.second["path"]!!.jsonPrimitive.content)
        assertEquals("file.inspect", r("file.read", """{"path":"/sdcard/x.apk"}""").first)
        for (x in listOf("手机:Download/a.npk", "/sdcard/a.7z", "/sdcard/a.db", "files/a.tgz", "files/a.npk", "/sdcard/x.fdsmod")) assertEquals(x, "file.inspect", r("file.read", """{"path":"$x"}""").first)
        assertEquals("doc.read", r("file.read", """{"path":"/sdcard/a.dat"}""").first); assertEquals("file.inspect", r("file.read", """{"path":"/sdcard/a.dat","bytes":"0,64"}""").first); assertEquals("file.inspect", r("file.read", """{"path":"/sdcard/data","bytes":"0,64"}""").first)
        r("file.read", """{"path":"安装包:com.a.b/assets/res.npk","entry":"3"}""").let { (t, a) -> assertEquals("device.apk_asset", t); assertEquals("\"com.a.b\" \"assets/res.npk\" \"3\"", "${a["package"]} ${a["path"]} ${a["entry"]}") }; assertEquals("device.apk_resources", r("file.read", """{"path":"安装包:com.a.b"}""").first)
        assertEquals("inbox.read", r("file.read", """{"path":"收集箱:截图.png"}""").first)
        assertEquals("inbox.list", r("file.read", """{"path":"收集箱:"}""").first)
        assertEquals("files.read", r("file.read", """{"path":"我的文件:清单"}""").first)
        assertNull(r("file.read", """{"path":"app/main.py"}""").second["offset"])
    }

    @Test fun writeEditListOp() {
        assertEquals("code.write", r("file.write", """{"path":"files/r.md","content":"x"}""").first)
        assertEquals("fs.write", r("file.write", """{"path":"/sdcard/r.md","content":"x"}""").first)
        val e = r("file.edit", """{"path":"手机:a.txt","edits":[{"old":"a","new":"b"}]}""")
        assertEquals("fs.edit", e.first); assertEquals("b", e.second["replace"]!!.jsonPrimitive.content)
        assertEquals("code.ls", r("file.list", "{}").first)
        assertEquals("code.grep", r("file.list", """{"grep":"def "}""").first)
        assertEquals("fs.search", r("file.list", """{"path":"手机:Download","query":"mod"}""").first)
        assertEquals("ws.import", r("file.op", """{"action":"import","path":"手机:Download/a.csv"}""").first)
        val x = r("file.op", """{"action":"export","path":"files/out.xlsx"}""")
        assertEquals("ws.export", x.first); assertEquals("out.xlsx", x.second["name"]!!.jsonPrimitive.content)
        assertEquals("code.rm", r("file.op", """{"action":"delete","path":"tmp.py"}""").first)
        assertEquals("memory.recall", r("memory", """{"action":"recall","query":"生日"}""").first)
        assertNull(Unified.route("web.search", j("{}")))
    }

    @Test(expected = ToolException::class) fun inboxIsReadOnly() { r("file.write", """{"path":"收集箱:a","content":"x"}""") }

    @Test(expected = ToolException::class) fun badAction() { r("file.op", """{"action":"nuke"}""") }
}
