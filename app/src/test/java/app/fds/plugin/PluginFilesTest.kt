package app.fds.plugin

import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 压缩、解压、选文件、分享：不需要手机就能核对的部分。选择器和权限弹窗在设备测试里。 */
class PluginFilesTest {
    private val home = Files.createTempDirectory("fds-files").toFile(); private val steps = ArrayList<String>(); private var allow = true; private var stop = false; private var chosen: (File) -> List<File> = { emptyList() }
    private lateinit var f: PluginFiles
    init { f = PluginFiles(object : PluginFiles.Host { override val stopped get() = stop; override fun cache() = home; override fun real(path: String) = path; override fun pick(mime: String, many: Boolean, into: File) = chosen(into).also { steps.add("pick $mime $many") }
        override fun step(tool: String, args: JsonObject): JsonObject { steps.add("$tool $args"); if (!allow) throw IllegalStateException("你没有允许"); if (tool != "fs.share") f.go((args["paths"] as? JsonArray).orEmpty().map { File(it.jsonPrimitive.content) }, args["to"]?.let { File(it.jsonPrimitive.content) }); return JsonObject(emptyMap()) } }) }
    @After fun clean() { home.deleteRecursively() }
    private fun act(op: String, build: JsonObjectBuilder.() -> Unit) = f.act(op, buildJsonObject(build))!!
    private fun no(op: String, build: JsonObjectBuilder.() -> Unit) = try { act(op, build); "没有报错" } catch (e: Exception) { e.message.orEmpty() }
    private fun file(n: String, t: String) = File(home, n).apply { parentFile!!.mkdirs(); writeText(t) }
    private fun JsonElement.s(k: String) = jsonObject.getValue(k).jsonPrimitive.content
    private fun zip(n: String, l: List<Pair<String, String>>, c: Charset = Charsets.UTF_8) = File(home, n).also { z -> ZipOutputStream(z.outputStream(), c).use { o -> for ((a, b) in l) { o.putNextEntry(ZipEntry(a)); o.write(b.toByteArray()); o.closeEntry() } } }

    @Test fun aPlanGoesOutAndComesBack() {
        val m = file("in/模型.onnx", "模型内容"); file("in/图/a.png", "甲"); file("in/图/深/b.png", "乙"); val to = "$home/out/方案.zip"
        fun pack() = act("filePack") { put("to", to); putJsonArray("items") { addJsonObject { put("path", m.path) }; addJsonObject { put("path", "$home/in/图/") }; addJsonObject { put("name", "设置.json"); put("text", "{\"速度\":5}") } } }
        val r = pack(); assertEquals("4", r.s("count")); assertEquals(to, r.s("path")); assertTrue(steps[0].startsWith("fs.pack {\"paths\":[\"${m.path}\"") && "设置.json" in steps[0]); assertTrue("同名的不覆盖", pack().s("path").endsWith("方案 (1).zip")); assertTrue(File(home, "out").list()!!.none { it.endsWith(".part") })
        repeat(2) { n -> val u = act("fileUnpack") { put("path", to); put("to", "$home/back") }; val at = u.s("path"); assertEquals("$home/back/方案" + if (n == 0) "" else " (1)", at)
            assertEquals(setOf("模型.onnx", "图/a.png", "图/深/b.png", "设置.json"), u.jsonObject.getValue("files").jsonArray.map { it.jsonArray[0].jsonPrimitive.content }.toSet()); assertEquals("乙", File(at, "图/深/b.png").readText()); assertEquals("{\"速度\":5}", act("fileText") { put("path", "$at/设置.json") }.jsonPrimitive.content) }
        allow = false; assertEquals("你没有允许", no("fileUnpack") { put("path", to); put("to", "$home/x") }); assertFalse(File(home, "x").exists())
    }

    @Test fun badZipsLeaveNothingBehind() {
        fun open(z: File) = no("fileUnpack") { put("path", z.path); put("to", "$home/back") }
        for (n in listOf("../跑出去.txt", "/绝对.txt", "a/../../b", "C:\\x.txt", "a\\..\\..\\b", "坏\n名")) assertTrue(n, open(zip("bad.zip", listOf("好.txt" to "1", n to "2"))).contains("不安全"))
        assertTrue(open(zip("two.zip", listOf("a.txt" to "1", "A.TXT" to "2"))).contains("重名")); assertTrue(open(file("not.zip", "不是压缩包")).contains("无法打开")); assertTrue(open(zip("none.zip", listOf("空/" to ""))).contains("空的"))
        assertTrue(File(home, "back").list().orEmpty().isEmpty()); assertFalse(File(home, "跑出去.txt").exists())
        val z = zip("ok.zip", listOf("a.txt" to "1")); stop = true; assertEquals("已停止", open(z)); assertTrue(File(home, "back").list().orEmpty().isEmpty()); stop = false
        // 中文 Windows 打的包，名字是 GBK
        val u = act("fileUnpack") { put("path", zip("win.zip", listOf("新建文件夹/方案说明.txt" to "你好"), Charset.forName("GBK")).path); put("to", "$home/back") }; assertEquals("你好", File(u.s("path"), "新建文件夹/方案说明.txt").readText())
        // 坏在内容里：头是好的，中间改掉
        val hurt = zip("hurt.zip", listOf("a.txt" to "一二三四五六七八九十".repeat(200))); val b = hurt.readBytes(); for (i in 45 until b.size / 2) b[i] = 0x55; hurt.writeBytes(b); assertTrue(open(hurt), open(hurt) != "没有报错"); assertEquals(1, File(home, "back").list()!!.size)
    }

    @Test fun whatTheUserPicksNeedsNoFurtherQuestion() {
        chosen = { d -> listOf(File(d, "0").apply { mkdir() }.let { File(it, "方案.zip") }.also { zip("t.zip", listOf("a.txt" to "1")).copyTo(it) }) }
        val p = act("filePick") { put("type", "zip") }.jsonArray.single(); assertEquals("方案.zip", p.s("name")); val path = p.s("path"); assertTrue(path, path.startsWith("picked:") && home.path !in path); assertTrue(f.mine(path)!!.isFile)
        val u = act("fileUnpack") { put("path", path); put("to", "$home/back") }; assertEquals("$home/back/方案", u.s("path")); assertTrue("只问解到哪里", "paths" !in steps.last() && "方案.zip" in steps.last())
        assertEquals("$home/存/方案.zip", act("fileKeep") { put("path", path); put("to", "$home/存") }.jsonPrimitive.content); assertEquals("2", act("filePack") { put("to", "$home/b"); putJsonArray("items") { addJsonObject { put("path", path) }; addJsonObject { put("name", "n.txt"); put("text", "") } } }.s("count"))
        assertTrue(no("filePick") { put("type", "model") }.contains(".onnx")); assertTrue(no("filePick") { put("type", "视频") }.contains("image")); chosen = { emptyList() }; assertEquals("[]", act("filePick") { putJsonArray("type") { add(".JSON") } }.toString()); assertEquals("pick */* false", steps.last())
        assertTrue(no("fileShare") { putJsonArray("paths") { add(path) } }.contains("save")); assertNull(f.mine("/sdcard/a")); assertTrue(no("fileText") { put("path", "picked:99/x") }.contains("重新选择")); f.close(); assertTrue(no("fileText") { put("path", path) }.contains("重新选择")); assertFalse(File(home, "picked").exists())
    }

    @Test fun sharingAndMistakes() {
        act("fileShare") { putJsonArray("paths") { add("/sdcard/a.zip") } }; act("fileShare") { putJsonArray("paths") { add("/sdcard/a"); add("/sdcard/b") } }; assertEquals(listOf("""fs.share {"path":"/sdcard/a.zip"}""", """fs.share {"paths":["/sdcard/a","/sdcard/b"]}"""), steps.takeLast(2))
        fun pack(vararg n: String) = no("filePack") { put("to", "$home/a.zip"); putJsonArray("items") { n.forEach { addJsonObject { put("name", it); put("text", "1") } } } }
        assertTrue(pack("a", "A").contains("同名项")); assertTrue(pack("../a").contains("不能当文件名")); assertTrue(pack().contains("1 到 200")); assertTrue(no("filePack") { put("to", "$home/a.zip"); putJsonArray("items") { addJsonObject { put("text", "1") } } }.contains("name")); assertFalse(File(home, "a.zip").exists())
        assertEquals("文件_a_.txt", PluginPick.clean("文件/a?.txt")); assertEquals("文件", PluginPick.clean("..")); assertEquals("htaccess", PluginPick.clean(".htaccess")); assertTrue(PluginPick.clean("长".repeat(300) + ".onnx").let { it.endsWith(".onnx") && it.toByteArray().size < 170 })
        val m = PluginManifest("x", "a", "b", 1, setOf(PluginPermission.FILES), emptySet()); for (t in listOf("fs.pack", "fs.unpack", "fs.keep", "fs.text_read")) { assertNull(m.refuse(t, JsonObject(emptyMap()))); assertNotNull(m.copy(permissions = emptySet()).refuse(t, JsonObject(emptyMap()))) }
    }
}
