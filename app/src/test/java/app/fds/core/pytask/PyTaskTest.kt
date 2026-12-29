package app.fds.core.pytask

import app.fds.core.isolation.PyBox.TaskHost.No
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PyTaskTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { File(tmp.root, "pytask") }
    private val ws by lazy { File(tmp.root, "ws").canonicalFile.also { it.mkdirs() } }

    private fun input(alias: String, f: File) = PyInput(alias, "files/" + f.name, f.path, f.length(), f.lastModified(), false)
    private fun task(id: String = "py1", inputs: List<PyInput> = emptyList(), outputs: List<String> = emptyList(), quota: Long = 1 shl 20, request: String = "") =
        PyTask(id, "ext:a", "试", request, "h", inputs, outputs, 1000, quota, ws.path, 0, 1000)
    private fun begin(s: PyTaskStore, t: PyTask) { s.add(t, "print(1)"); s.update(t.id, 0) { it.copy(state = PyState.RUNNING, attempt = 1, startedAt = 2000) } }
    private fun PyBroker.go(kind: String, vararg v: Pair<String, Any?>) = JSONObject(ask(JSONObject().put("kind", kind).also { o -> v.forEach { (k, x) -> o.put(k, x ?: JSONObject.NULL) } }.toString()))
    private fun code(f: () -> Unit) = assertThrows(No::class.java) { f() }.code

    @Test fun lateResultsNeverReplaceAnEndedTask() {
        val s = PyTaskStore(dir); begin(s, task())
        assertNull(s.update("py1", 0) { it.copy(state = PyState.SUCCEEDED) }); assertNotNull(s.update("py1", 1) { it.copy(state = PyState.CANCELLED) })
        assertNull(s.update("py1", 1) { it.copy(state = PyState.SUCCEEDED) }); assertEquals(PyState.CANCELLED, s.get("py1")!!.state)
    }

    @Test fun aRestartReportsTheTruth() {
        val s = PyTaskStore(dir); begin(s, task(request = "r1")); s.add(task("py2"), "x"); s.update("py2", 0) { it.copy(state = PyState.SUCCEEDED, endedAt = 5) }
        val again = PyTaskStore(dir)
        assertEquals(PyState.INTERRUPTED, again.get("py1")!!.state); assertFalse(again.get("py1")!!.resumable); assertEquals(PyState.SUCCEEDED, again.get("py2")!!.state)
        assertEquals("py1", again.byRequest("ext:a", "r1")!!.id); assertNull(again.byRequest("ext:b", "r1")); assertNull(again.byRequest("ext:a", ""))
        assertTrue(again.remove("py1") > 0); assertNull(again.get("py1")); assertFalse(File(dir, "py1").exists())
    }

    @Test fun logPagesNeverSplitACharacterOrRepeat() {
        val l = PyLog(File(tmp.root, "log"), 4000); val text = "进度 ab 🙂 完成\n".repeat(60); l.add(text); var at = 0L; val sb = StringBuilder()
        while (true) { val p = l.page(at, 37); sb.append(p.text); at = p.next; if (p.eof) break }
        assertEquals(text, sb.toString()); repeat(20) { l.add(text) }; val p = l.page(0, 100); assertTrue(p.lost); assertTrue(p.from > 0); assertFalse('\uFFFD' in p.text); assertEquals(l.end(), l.page(l.end(), 10).next)
    }

    @Test fun onlyWhatWasRegisteredCanBeRead() {
        val f = File(ws, "a.bin").also { it.writeBytes(ByteArray(3000) { i -> i.toByte() }) }; val s = PyTaskStore(dir); val t = task(inputs = listOf(input("a", f)), outputs = listOf("o.txt")); begin(s, t); var stop: String? = null
        PyBroker(s, s.get("py1")!!, { false }, { stop }).use { b ->
            val h = b.go("open", "alias" to "a"); assertEquals(3000, h.getInt("size")); assertEquals(5, b.read(h.getInt("handle"), 5, 10)[0].toInt())
            assertEquals("permission_denied", code { b.go("open", "alias" to "b") }); assertEquals("permission_denied", code { b.go("output", "name" to "../x") })
            for ((at, n) in listOf(-1L to 1, 2999L to 2, Long.MAX_VALUE to 1)) assertEquals("invalid", code { b.read(0, at, n) }); assertEquals("invalid", code { b.read(7, 0, 1) })
            assertEquals("unsupported_format", code { b.go("entries", "alias" to "a") })
            stop = "权限已收回"; assertEquals("permission_denied", code { b.read(0, 0, 1) }); stop = null
            f.appendText("x"); assertEquals("source_changed", code { b.read(0, 0, 1) })
        }
    }

    @Test fun entriesAreFoundByNumberOrByName() {
        val f = File(ws, "a.zip"); ZipOutputStream(f.outputStream()).use { z -> for (n in listOf("00019560", "目录/2", "1")) { z.putNextEntry(ZipEntry(n)); z.write("内容$n".toByteArray()); z.closeEntry() } }
        val s = PyTaskStore(dir); begin(s, task(inputs = listOf(input("p", f))))
        PyBroker(s, s.get("py1")!!, { true }).use { b ->
            val l = b.go("entries", "alias" to "p", "offset" to 0); assertEquals(3, l.getJSONArray("entries").length()); assertTrue(l.getBoolean("cancel")); assertFalse(l.has("next"))
            fun read(id: Int?, name: String?): String { val h = b.go("entry", "alias" to "p", "by_id" to id, "by_name" to name); return String(b.read(h.getInt("handle"), 0, h.getInt("size"))) }
            assertEquals("内容00019560", read(0, null)); assertEquals("内容00019560", read(null, "00019560")); assertEquals("内容1", read(null, "1")); assertEquals("内容目录/2", read(1, null))
            assertEquals("not_found", code { read(3, null) }); assertEquals("not_found", code { read(null, "2") })
        }
    }

    @Test fun outputsAppearOnlyWhenTheTaskSucceeds() {
        val s = PyTaskStore(dir); begin(s, task(outputs = listOf("报告.txt", "b"), quota = 10))
        PyBroker(s, s.get("py1")!!, { false }).use { b ->
            b.go("output", "name" to "报告.txt"); b.write("报告.txt", 0, "abc".toByteArray()); assertEquals("invalid", code { b.write("报告.txt", 0, ByteArray(1)) }); assertEquals("quota_exceeded", code { b.write("报告.txt", 3, ByteArray(8)) }); assertEquals("conflict", code { b.go("output", "name" to "报告.txt") })
            assertFalse(File(ws, "files").exists()); val o = b.commit().single()
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", o.sha256); assertEquals("files/python/py1/报告.txt", o.path); assertEquals("abc", File(ws, o.path).readText()); assertEquals(1, File(ws, "files/python/py1").list()!!.size)
        }
    }

    @Test fun aCheckpointContinuesWithoutRepeating() {
        val s = PyTaskStore(dir); begin(s, task(outputs = listOf("o")))
        PyBroker(s, s.get("py1")!!, { false }).use { b -> assertNull(b.checkpoint); b.go("output", "name" to "o"); b.write("o", 0, "12345".toByteArray()); b.go("checkpoint", "value" to "{\"i\":5}"); b.write("o", 5, "多写的".toByteArray()) }
        val again = PyTaskStore(dir); assertTrue(again.get("py1")!!.resumable); again.again("py1"); again.update("py1", 1) { it.copy(attempt = 2, state = PyState.RUNNING) }
        PyBroker(again, again.get("py1")!!, { false }).use { b -> assertEquals("{\"i\":5}", b.checkpoint); assertEquals(5, b.go("output", "name" to "o").getInt("at")); b.write("o", 5, "67".toByteArray()); assertEquals("1234567", File(ws, b.commit().single().path).readText()) }
        File(dir, "py1/out/0.part").writeText("99999"); assertEquals("checkpoint_invalid", code { PyBroker(again, again.get("py1")!!, { false }).close() })
    }

    @Test fun theRecordSurvivesARoundTrip() {
        val f = File(ws, "a").also { it.writeText("1") }; val t = task(inputs = listOf(input("a", f)), outputs = listOf("o")).copy(total = 3.0, fault = PyFault("c", "m", "w"), files = listOf(PyOutput("o", "p", 1, "s")))
        assertEquals(t.json().toString(), PyTask.of(JSONObject(t.json().toString())).json().toString()); assertEquals(1, JSONArray(listOf(1)).length())
    }
}
