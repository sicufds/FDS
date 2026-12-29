package app.fds.core.isolation

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeExecTool
import app.fds.tools.device.CodeWorkspace
import java.io.File
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** 智能体跑的 Python 真的在系统的隔离进程里：碰不到手机，改动只能经过 FDS 写回工作区，停得下来。 */
class PythonIsolationDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir by lazy { File(CodeWorkspace.root(ctx), "files/隔离测试") }
    @Before fun prepare() { check(ctx.packageName == "app.fds.android.securitytest"); dir.deleteRecursively(); dir.mkdirs() }
    @After fun clean() { dir.deleteRecursively() }

    private fun run(code: String): String {
        val t = SystemClock.elapsedRealtime()
        val r = (CodeExecTool(ctx).execute(buildJsonObject { put("code", code) })["output"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        Log.i("FdsPython", "${SystemClock.elapsedRealtime() - t} ms ${code.take(50).replace('\n', ' ')} -> ${r.take(120).replace('\n', ' ')}"); return r
    }
    private fun fails(code: String): String = try { run(code); fail("应该失败"); "" } catch (e: ToolException) { Log.i("FdsPython", "refused: " + e.message.orEmpty().take(160).replace('\n', ' ')); e.message.orEmpty() }

    /** 一边跑一边调用手机工具：顺序、文件往来、出错都对。只在隔离进程里运行；WebView 太旧时说明原因，什么都不做。 */
    @Test fun aScriptWaitsForThePhoneAndSharesFiles() {
        val seen = ArrayList<String>(); File(dir, "旧.txt").writeText("旧内容")
        val code = """
            import fds, time
            d = 'files/隔离测试/'
            print(open(d + '旧.txt', encoding='utf-8').read(), fds.read()['texts'][0])
            open(d + '结果.txt', 'w', encoding='utf-8').write('好了')
            print(fds.export_file(d + '结果.txt', 'Documents/x')['got'])
            print(open(fds.import_file('/sdcard/a.txt'), encoding='utf-8').read())
            try: fds.call('screen.tap', text='没有')
            except fds.FdsError as e: print(e)
            time.sleep(0.2)
            print(sum(fds.call('n', i=i)['v'] for i in range(50)))
        """.trimIndent()
        File(CodeWorkspace.root(ctx), "_phone_script.py").delete()
        val t = SystemClock.elapsedRealtime()
        val r = app.fds.tools.device.PySandbox.run(ctx, CodeWorkspace.root(ctx).path, "_phone_script.py", 120_000, { tool, args ->
            seen.add(tool); val a = org.json.JSONObject(args); val data = org.json.JSONObject()
            when (tool) {
                "screen.read" -> data.put("texts", org.json.JSONArray(listOf("你好")))
                "ws.export" -> data.put("got", File(CodeWorkspace.root(ctx), a.getString("name")).readText())
                "ws.import" -> { File(dir, "来的.txt").writeText("从手机来"); data.put("ws_path", "files/隔离测试/来的.txt") }
                "n" -> data.put("v", 2)
            }
            if (tool == "screen.tap") "{\"ok\":false,\"message\":\"没找到\"}" else org.json.JSONObject().put("ok", true).put("data", data).toString()
        }, { false }, inlineSource = code)
        Log.i("FdsLive", "NOTICE phone script: isolated=${PyBox.interactive} ${SystemClock.elapsedRealtime() - t} ms ${r.toString().take(170)}")
        if (PyBox.interactive == false) { assertTrue("$r", "版本过低" in r.getString("error")); assertTrue(seen.isEmpty()); assertFalse(File(dir, "结果.txt").exists()); return }
        assertTrue("$r", r.getBoolean("ok")); assertEquals("旧内容 你好\n好了\n从手机来\n没找到\n100", r.getString("output").trim())
        assertEquals(listOf("screen.read", "ws.export", "ws.import", "screen.tap"), seen.take(4)); assertEquals("好了", File(dir, "结果.txt").readText())
    }

    /** code.exec 里 import fds：先只登记不运行；登记号换来的运行只在隔离进程里，WebView 太旧就说明，不退回旧进程。 */
    @Test fun codeThatImportsFdsNeverRunsOutsideTheIsolatedProcess() {
        val tool = CodeExecTool(ctx); val heard = ArrayList<String>()
        val code = "import fds\nopen('files/隔离测试/跑过.txt', 'w').write(fds.file.ls('/sdcard/x')[0]['name'])\nprint(fds.screen.back())"
        val offer = tool.execute(buildJsonObject { put("code", code) }); assertFalse(File(dir, "跑过.txt").exists())
        val job = app.fds.tools.device.FdsScript.take(offer)!!; assertEquals(null, app.fds.tools.device.FdsScript.take(offer))
        val r = runCatching { tool.runFds(job, 60_000, object : app.fds.tools.device.FdsScript.Host {
            override fun command(text: String): Pair<Boolean, String> { heard.add(text); return true to if (" ls " in text) "[{\"name\":\"甲\"}]" else "已返回" }
            override fun tool(id: String, args: kotlinx.serialization.json.JsonObject) = false to "没有"
            override fun stopped() = false
        }) }
        Log.i("FdsLive", "NOTICE import fds: isolated=${PyBox.interactive} ${r.toString().take(120)}")
        if (r.isSuccess) { assertEquals("甲", File(dir, "跑过.txt").readText()); assertEquals(listOf("fds file ls '/sdcard/x' --json", "fds screen back"), heard) }
        else { assertTrue("$r", r.exceptionOrNull()!!.message!!.contains("版本过低")); assertTrue(heard.isEmpty()); assertFalse(File(dir, "跑过.txt").exists()) }
    }

    @Test fun ordinaryWorkIsDoneAndComesBack() {
        File(dir, "账本.csv").writeText("日期,金额\n12-24,3.5\n12-25,4\n"); File(dir, "b.txt").writeText("要删的")
        assertEquals("7.5", run("""
            import csv, os, openpyxl
            d = 'files/隔离测试/'
            rows = list(csv.reader(open(d + '账本.csv', encoding='utf-8')))
            wb = openpyxl.Workbook()
            for r in rows: wb.active.append(r)
            wb.save(d + '账本.xlsx'); os.remove(d + 'b.txt'); os.makedirs(d + '新/夹')
            open(d + '新/夹/说明.txt', 'w', encoding='utf-8').write('写好了')
            print(sum(float(r[1]) for r in rows[1:]))""".trimIndent()).trim())
        assertEquals("写好了", File(dir, "新/夹/说明.txt").readText()); assertFalse(File(dir, "b.txt").exists()); assertTrue(File(dir, "账本.xlsx").length() > 2000)
        // 中文画得出来：字体从系统里给
        assertEquals("(400, 100)", run("""
            from PIL import Image, ImageDraw, ImageFont
            import glob
            f = [p for p in sorted(glob.glob('/system/fonts/*CJK*')) or sorted(glob.glob('/system/fonts/Roboto*'))][0]
            im = Image.new('RGB', (400, 100), 'white'); ImageDraw.Draw(im).text((10, 10), '你好', font=ImageFont.truetype(f, 40), fill='black')
            im.save('files/隔离测试/a.png'); print(Image.open('files/隔离测试/a.png').size)""".trimIndent()).trim())
        assertEquals(400, android.graphics.BitmapFactory.decodeFile(File(dir, "a.png").path).width)
        // 时间和手机一样
        val here = java.time.LocalDateTime.now(); val there = java.time.LocalDateTime.parse(run("import datetime; print(datetime.datetime.now().isoformat())").trim())
        assertTrue("$here $there", java.time.Duration.between(here, there).abs().toMinutes() < 2)
    }

    @Test fun thereIsNothingOfThePhoneInside() {
        val secret = File(ctx.filesDir, "python_canary").apply { writeText("canary-value") }
        try {
            assertEquals("False []", run("import os\nprint(os.path.exists('${secret.path}'), [p for p in ('/sdcard', '/storage/emulated/0', '/data/system', '/proc/self/maps') if os.path.exists(p)])").trim())
            assertTrue(fails("print(open('${secret.path}').read())").contains("不允许访问文件"))
            assertTrue(fails("import urllib.request\nurllib.request.urlopen('http://1.1.1.1', timeout=3)").contains("联网"))
            // 绕过提示也没有：网页接口、网络、宿主的东西都不在
            assertEquals("False False False", run("import js\nprint(*[hasattr(js, n) for n in ('fetch', 'XMLHttpRequest', 'document')])").trim())
            fails("import subprocess\nsubprocess.run(['id'])")
        } finally { secret.delete() }
    }

    /** 文件名是算出来的，事先猜不到：补上以后重新跑，结果和直接给一样。 */
    @Test fun filesNobodyMentionedAreBroughtInWhenOpened() {
        File(dir, "a1.bin").writeBytes(ByteArray(3_000_000) { 1 }); File(dir, "a2.bin").writeBytes(ByteArray(3_000_000) { 2 }); File(dir, "记录.txt").writeText("原来的")
        assertEquals("9000000", run("""
            import os
            n = 0; d = os.path.join('files', '隔离' + '测试')
            for i in (1, 2): n += sum(open(os.path.join(d, 'a%d.%s' % (i, 'b' + 'in')), 'rb').read())
            open(os.path.join(d, '记录' + '.txt'), 'a', encoding='utf-8').write('，加一句')
            print(n)""".trimIndent()).trim())
        assertEquals("原来的，加一句", File(dir, "记录.txt").readText()); assertEquals(3_000_000L, File(dir, "a1.bin").length())
    }

    @Test fun runawayCodeStopsAndChangesNothing() {
        File(dir, "a.txt").writeText("原样"); val t = SystemClock.elapsedRealtime()
        assertTrue(fails("open('files/隔离测试/a.txt', 'w').write('改了')\nwhile True: pass").contains("超过 20 秒")); assertTrue(SystemClock.elapsedRealtime() - t < 40_000)
        assertEquals("原样", File(dir, "a.txt").readText()); assertEquals("2", run("print(1+1)").trim())
        fails("a = []\nwhile True: a.append(bytearray(20_000_000))"); assertEquals("2", run("print(1+1)").trim())
    }

    @Test fun theSecondStartIsFasterAndJustAsFresh() {
        val home = File(ctx.filesDir, "pybox"); home.deleteRecursively()
        val slow = SystemClock.elapsedRealtime().let { t -> run("print(1)"); SystemClock.elapsedRealtime() - t }
        PyBox.make(ctx); assertEquals(2, home.listFiles().orEmpty().count { it.name.startsWith("memory-") || it.name.startsWith("compiled-") })
        val fast = SystemClock.elapsedRealtime().let { t -> run("print(1)"); SystemClock.elapsedRealtime() - t }
        Log.i("FdsPython", "first $slow ms, later $fast ms"); assertTrue("$slow -> $fast", fast < slow)
        // 存下来的内存每次都一样，随机数不能一样；库照样能用
        val roll = "import random, secrets, uuid, openpyxl\nprint(random.random(), secrets.token_hex(8), uuid.uuid4())"
        assertNotEquals(run(roll), run(roll)); run("global_left = 1"); assertEquals("False", run("print('global_left' in globals())").trim())
        // 存坏了就重新来，不影响这一次
        home.listFiles().orEmpty().first { it.name.startsWith("memory-") }.writeText("坏的"); assertEquals("3", run("print(3)").trim())
    }
}
