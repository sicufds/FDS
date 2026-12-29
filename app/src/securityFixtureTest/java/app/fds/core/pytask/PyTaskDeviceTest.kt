package app.fds.core.pytask

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageRuntime
import app.fds.core.isolation.PyBox
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Python 后台任务真的在隔离进程里跑：只碰得到登记过的文件，停得下来，结果不会报假。 */
class PyTaskDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir by lazy { File(CodeWorkspace.root(ctx), "files/任务测试") }
    private val made = ArrayList<String>()
    @Before fun prepare() { check(ctx.packageName == "app.fds.android.securitytest"); assumeTrue("要 WebView 137 以上", PyBox.maybe && able); dir.deleteRecursively(); dir.mkdirs() }
    @After fun clean() { dir.deleteRecursively(); made.forEach { PyTasks.stop(ctx, it); try { PyTasks.remove(ctx, it) } catch (_: Exception) { }; File(CodeWorkspace.root(ctx), "files/python/$it").deleteRecursively() } }

    private fun call(tool: String, a: JSONObject, who: String = PyTasks.USER): JsonObject = CageRuntime.calledBy(who, this) {
        PyTaskTools.all(ctx).first { it.descriptor.id == "python.$tool" }.execute(Json.parseToJsonElement(a.toString()).jsonObject) }
    private fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.content.orEmpty()
    private fun start(code: String, inputs: Map<String, String> = emptyMap(), outputs: List<String> = emptyList(), wall: Long = 120_000, wait: Long = 0, request: String = ""): String {
        val r = call("task_start", JSONObject().put("code", code.trimIndent()).put("inputs", JSONArray(inputs.map { (k, v) -> JSONObject().put("alias", k).put("source", v) })).put("outputs", JSONArray(outputs)).put("wall_ms", wall).put("wait_ms", wait).put("request_id", request))
        return s(r, "task_id").also { made.add(it) } }
    private fun id(t: String) = JSONObject().put("task_id", t)
    private fun wait(t: String, most: Long = 150_000): PyTask { val end = SystemClock.elapsedRealtime() + most; while (true) { val x = PyTasks.store(ctx).get(t)!!; if (x.state.over) return x.also { Log.i("FdsPython", "NOTICE task ${x.state} ${x.ranMs(0)} ms read=${x.read} ${x.fault?.message.orEmpty().take(200)} log=${PyTasks.store(ctx).log(t).page(0, 400).text}") }; check(SystemClock.elapsedRealtime() < end) { "没有结束：" + x.state }; Thread.sleep(50) } }

    private val sample = """
        import fds, hashlib
        h = hashlib.sha256()
        with fds.open_input('sample') as f:
            for chunk in iter(lambda: f.read(1048576), b''):
                h.update(chunk)
        fds.result({'sha256': h.hexdigest()})"""

    @Test fun theSampleGivesTheExpectedHash() {
        File(dir, "sample.bin").writeText("abc"); val t = start(sample, mapOf("sample" to "files/任务测试/sample.bin"), request = "s1"); assertEquals(PyState.SUCCEEDED, wait(t).state)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", call("result", id(t))["result"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
        assertEquals("重复提交不重复运行", t, start(sample, mapOf("sample" to "files/任务测试/sample.bin"), request = "s1")); assertEquals(1, PyTasks.store(ctx).get(t)!!.attempt)
        assertThrows(ToolException::class.java) { start("print(1)", request = "s1") }
        for (tool in listOf("task_status", "task_logs", "result", "task_stop", "task_delete")) assertThrows(tool, ToolException::class.java) { call(tool, id(t), "ext:other") }
        assertEquals(0, call("task_list", JSONObject(), "ext:other")["tasks"]!!.jsonArray.size)
    }

    @Test fun aTaskReachesNothingElse() {
        val secret = File(ctx.filesDir, "canary.txt").apply { writeText("秘密") }; val shared = File(CodeWorkspace.root(ctx), "files/任务测试/别的.txt").apply { writeText("没登记") }
        val t = start("""
            import fds, os, socket
            def test(name, f):
                try: f(); print(name, '通过了')
                except Exception as e: print(name, type(e).__name__)
            test('私有', lambda: open('${secret.path}').read()); test('工作区', lambda: open('${shared.path}').read()); test('没登记', lambda: fds.open_input('x'))
            test('没登记的输出', lambda: fds.open_output('x')); test('联网', lambda: socket.create_connection(('1.1.1.1', 53), 3)); test('进程', lambda: os.system('ls'))
            print(hasattr(fds, 'call'), hasattr(fds, 'tap'))""")
        assertEquals(PyState.SUCCEEDED, wait(t).state); val log = PyTasks.store(ctx).log(t).page(0, 5000).text; assertFalse(log, "通过了" in log); assertTrue(log, log.trimEnd().endsWith("False False")); secret.delete()
    }

    @Test fun endlessCodeStopsWhenAskedAndTheNextTaskRuns() {
        val t = start("while True: pass"); while (PyTasks.store(ctx).get(t)!!.state < PyState.RUNNING) Thread.sleep(50); Thread.sleep(1500)
        val from = SystemClock.elapsedRealtime(); val r = call("task_stop", id(t)); assertEquals("true", s(r, "exit_confirmed")); assertEquals("cancelled", s(r, "state")); Log.i("FdsPython", "NOTICE stopped in ${SystemClock.elapsedRealtime() - from} ms"); call("task_stop", id(t))
        val polite = start("import fds\nwhile not fds.cancelled(): pass\nprint('收尾')"); while (PyTasks.store(ctx).get(polite)!!.state < PyState.RUNNING) Thread.sleep(50); Thread.sleep(500); call("task_stop", id(polite))
        assertEquals(PyState.CANCELLED, wait(polite).state); assertTrue("收尾" in PyTasks.store(ctx).log(polite).page(0, 100).text)
        val slow = start("while True: pass", wall = 2000); assertEquals(PyState.TIMED_OUT, wait(slow).state)
        val first = start("import time\ntime.sleep(2)"); val queued = start("print(1)"); assertEquals("cancelled", s(call("task_stop", id(queued)), "state")); assertEquals(PyState.SUCCEEDED, wait(first).state); assertEquals(0, PyTasks.store(ctx).get(queued)!!.attempt)
    }

    @Test fun runawayMemoryFailsAndFdsSurvives() {
        val x = wait(start("a = []\nwhile True: a.append(bytearray(20_000_000))")); assertEquals("out_of_memory", x.fault!!.code); assertTrue(x.ranMs(0) < 60_000); assertEquals(PyState.SUCCEEDED, wait(start("print(1)")).state)
        try { val big = "a = bytearray(700_000_000)\nprint(len(a))"; assertEquals("out_of_memory", wait(start(big)).fault!!.code); PyBox.setMemory(ctx, 1024); val y = wait(start(big)); assertEquals(y.fault?.message, PyState.SUCCEEDED, y.state) } finally { PyBox.setMemory(ctx, 512) }
    }

    @Test fun outputsLandInTheWorkspaceAndErrorsShowTheLine() {
        val t = start("import fds\nwith fds.open_output('报告.csv') as f:\n    f.write('名称,数量\\n甲,1\\n'.encode())\nfds.progress(1, 1, '完成')", outputs = listOf("报告.csv", "没写.txt")); val x = wait(t); assertEquals(PyState.SUCCEEDED, x.state)
        assertEquals("名称,数量\n甲,1\n", File(CodeWorkspace.root(ctx), x.files.single().path).readText()); assertTrue("没写.txt" in call("result", id(t)).toString())
        val e = start("import fds\nf = fds.open_output('a')\nf.write(b'x')\n1/0", outputs = listOf("a")); val y = wait(e); assertEquals("main.py 第 4 行", y.fault!!.where); assertFalse(File(CodeWorkspace.root(ctx), "files/python/$e").exists())
    }

    @Test fun aCheckpointResumesToTheSameResult() {
        val code = """
            import fds
            c = fds.load_checkpoint() or {'i': 0}
            out = fds.open_output('n.txt')
            for i in range(c['i'], 6):
                out.write(f'{i}\n'.encode())
                fds.checkpoint({'i': i + 1})
                if i == 2 and fds.load_checkpoint() is None: raise RuntimeError('中断')
            fds.result(i)"""
        val t = start(code, outputs = listOf("n.txt")); assertEquals(PyState.FAILED, wait(t).state); call("task_resume", id(t)); val x = wait(t)
        assertEquals(PyState.SUCCEEDED, x.state); assertEquals(2, x.attempt); assertEquals("0\n1\n2\n3\n4\n5\n", File(CodeWorkspace.root(ctx), x.files.single().path).readText())
    }

    @Test fun everyLibraryWorks() {
        val x = wait(start("""
            import fds, io
            import numpy as np
            import lz4.frame, msgpack
            from google.protobuf import struct_pb2
            from construct import Int16ul
            from PIL import Image
            from compression import zstd
            assert np.linalg.inv(np.eye(2) * 2).tolist() == [[0.5, 0], [0, 0.5]] and np.fft.fft(np.ones(4)).real[0] == 4
            assert lz4.frame.decompress(lz4.frame.compress(b'abc' * 99)) == b'abc' * 99 and zstd.decompress(zstd.compress(b'x')) == b'x'
            assert msgpack.unpackb(msgpack.packb({'中': 1})) == {'中': 1} and Int16ul.parse(b'\x05\x00') == 5
            s = struct_pb2.Struct(); s['a'] = 1; assert len(s.SerializeToString()) > 3
            o = io.BytesIO(); Image.fromarray(np.zeros((8, 8, 3), 'uint8')).save(o, 'PNG'); assert Image.open(o).size == (8, 8)
            fds.result('好')""")); assertEquals(x.fault?.message, PyState.SUCCEEDED, x.state)
    }

    @Test fun largeFilesAreStreamed() {
        val f = File(dir, "big.bin"); val b = ByteArray(1 shl 20).also { java.util.Random(7).nextBytes(it) }; val d = MessageDigest.getInstance("SHA-256"); f.outputStream().use { o -> repeat(200) { i -> b[0] = i.toByte(); o.write(b); d.update(b) } }
        val t = start(sample, mapOf("sample" to "files/任务测试/big.bin"), wall = 300_000); val x = wait(t, 330_000); assertEquals(PyState.SUCCEEDED, x.state); assertEquals(200L shl 20, x.read); assertTrue(d.digest().joinToString("") { "%02x".format(it) } in call("result", id(t)).toString()); f.delete()
        val huge = File(dir, "huge.bin"); RandomAccessFile(huge, "rw").use { r -> r.setLength(5L shl 30); for (p in listOf(0L, (1L shl 31) - 1, 1L shl 31, (1L shl 32) - 1, (1L shl 32) + 5, (5L shl 30) - 1)) { r.seek(p); r.write((p % 250 + 1).toInt()) } }
        val h = wait(start("import fds\nf = fds.open_input('a')\nfor p in (0, 2**31-1, 2**31, 2**32-1, 2**32+5, 5*2**30-1):\n    f.seek(p); assert f.read(1)[0] == p % 250 + 1, p\nassert f.read() == b''", mapOf("a" to "files/任务测试/huge.bin")))
        assertEquals(h.fault?.message, PyState.SUCCEEDED, h.state); assertNotEquals(0L, h.read)
    }

    private companion object {
        /** 有没有 JSPI 要真的启动一次才知道。 */
        val able: Boolean by lazy { val c = InstrumentationRegistry.getInstrumentation().targetContext; val (t, _) = PyTasks.start(c, PyTasks.Spec(PyTasks.USER, "", "", "print(1)", emptyList(), emptyList(), 60_000, 1 shl 20))
            while (!PyTasks.store(c).get(t.id)!!.state.over) Thread.sleep(50); PyTasks.store(c).get(t.id)!!.let { it.fault?.code != "sandbox_unavailable" }.also { PyTasks.remove(c, t.id) } }
    }
}
