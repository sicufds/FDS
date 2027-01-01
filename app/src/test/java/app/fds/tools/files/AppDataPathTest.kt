package app.fds.tools.files

import app.fds.core.cage.CageTarget
import app.fds.core.cage.Kind
import app.fds.core.cage.ToolEffects
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class AppDataPathTest {
    private fun j(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun go(tool: String, s: String) = AppDataPath.reroute(tool, j(s))
    private fun bad(tool: String, s: String) = assertThrows(ToolException::class.java) { go(tool, s) }.message!!

    @Test fun findsTheAppInAPath() {
        for (p in listOf("Android/data/com.a.b/files/存档 1.dat", "/sdcard/Android/data/com.a.b//files/存档 1.dat", "/storage/emulated/0/android/DATA/com.a.b/./files/存档 1.dat")) AppDataPath.of(p)!!.let { assertEquals(p, "Android/data/com.a.b/files/存档 1.dat", it.full); assertEquals("files/存档 1.dat", it.inside) }
        for (p in listOf("Download/a", "/sdcard/我的Android/data/x", "files/Android/data/com.a.b", "/", "")) assertNull(p, AppDataPath.of(p))
        for (p in listOf("Android", "/sdcard/Android/data", "Android/system/com.a.b", "Android/data/../../x", "Android/data/com.a.b/../com.c.d/x", "Android/data/com a", "Android/data/\$(id).b/x")) assertThrows(p, ToolException::class.java) { AppDataPath.of(p) }
    }

    @Test fun packsInsideAnInstalledAppUseTheSameToolAsFileRead() {
        go("archive.inspect", """{"path":"安装包:com.a.b/assets/x.npk","entry":"id:3","limit":2}""")!!.let { (t, a) -> assertEquals("device.apk_asset", t); assertEquals(j("""{"package":"com.a.b","path":"assets/x.npk","entry":"id:3","limit":2}"""), a) }
        go("archive.extract", """{"path":"安装包：com.a.b/assets/x.npk","ids":[1,2],"out":"files/x"}""")!!.let { (t, a) -> assertEquals("device.apk_asset", t); assertEquals(j("""{"package":"com.a.b","path":"assets/x.npk","ids":[1,2],"out":"files/x","save":true}"""), a) }
        assertTrue("archive.extract" in bad("archive.rebuild", """{"path":"安装包:com.a.b/assets/x.npk"}""")); assertTrue("apk_resources" in bad("archive.inspect", """{"path":"安装包:com.a.b"}"""))
        assertNull(go("archive.inspect", """{"path":"files/x.npk"}"""))
    }

    @Test fun everydayToolsLeadToTheRightOne() {
        assertNull(go("fs.list", """{"path":"Download"}""")); assertNull(go("fs.copy", """{"from":"a","to":"b"}""")); assertNull(go("calc.eval", """{"expr":"1"}"""))
        go("fs.list", """{"path":"/sdcard/Android/data/com.a.b","offset":200}""")!!.let { (t, a) -> assertEquals("appdata.read", t); assertEquals(j("""{"action":"list","package":"com.a.b","area":"data","path":"","offset":200}"""), a) }
        go("file.inspect", """{"path":"/storage/emulated/0/Android/obb/com.a.b/main.npk","entry":"3"}""")!!.let { (t, a) -> assertEquals("appdata.read", t); assertEquals(j("""{"action":"read","package":"com.a.b","area":"obb","path":"main.npk","entry":"3"}"""), a) }
        go("fs.write", """{"path":"/sdcard/Android/data/com.a.b/x.txt","content":"你好"}""")!!.let { (t, a) -> assertEquals("appdata.write", t); assertEquals(j("""{"action":"put","package":"com.a.b","area":"data","path":"x.txt","content":"你好"}"""), a) }
        go("ws.export", """{"name":"改好.dat","to":"/sdcard/Android/data/com.a.b/x.dat"}""")!!.let { (t, a) -> assertEquals("appdata.write", t); assertEquals(j("""{"action":"put","package":"com.a.b","area":"data","path":"x.dat","from":"files/改好.dat"}"""), a) }
        assertEquals("appdata.delete", go("fs.delete", """{"path":"/sdcard/Android/data/com.a.b/x"}""")!!.first)
        assertTrue("两个应用" in bad("fs.move", """{"from":"Android/data/com.a.b/x","to":"Android/data/com.c.d/x"}""")); assertTrue("import" in bad("fs.copy", """{"from":"Download/a","to":"Android/data/com.a.b/x"}""")); assertTrue("fs.share" in bad("fs.share", """{"path":"Android/data/com.a.b/x"}"""))
    }

    /** 同意一个应用的文件夹，只算这一个应用；写法不同也归到同一处。 */
    @Test fun eachAppIsAskedOnItsOwn() { for (id in AppDataPath.IDS) { val e = ToolEffects.of(id) { "" }!!
        val t = CageTarget.of(id, e, j("""{"package":"com.a.b","path":"files/x.dat"}"""), null, null); assertEquals(setOf("Android/data/com.a.b"), t.known[Kind.FOLDER]); assertEquals(setOf("com.a.b"), t.known[Kind.APP]); assertTrue(t.unknown.isEmpty())
        assertTrue(Kind.FOLDER in CageTarget.of(id, e, j("""{"path":"x"}"""), null, null).unknown); assertTrue(id in app.fds.relay.Remember.ONCE + app.fds.relay.Remember.APP) } }
}
