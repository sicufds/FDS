package app.fds.audit

import app.fds.Recycle
import app.fds.TaskOutputs
import app.fds.WorkExam
import app.fds.net.PhoneSave
import app.fds.plugin.Frame
import app.fds.plugin.VisionSet
import app.fds.tools.dev.GitHub
import app.fds.tools.files.DataFiles
import app.fds.tools.files.Inbox
import app.fds.tools.files.RecycleNames
import app.fds.tools.files.SpecCards
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.9.351：1.9.348 复审里「文件会丢、会被盖掉」的几条，每条都照复审给的边界值再走一遍。 */
class SafeWriteBackTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun sized(f: File, n: Long) { f.parentFile!!.mkdirs(); RandomAccessFile(f, "rw").use { it.setLength(n) } }

    @Test fun bigFilesStillCountAsLocalChanges() {
        val r = tmp.newFolder("repo"); sized(File(r, "new.bin"), 2_000_000); assertEquals(listOf("new.bin"), GitHub.changes(r, emptyMap()).added)
        sized(File(r, "new.bin"), 2_000_001); val c = GitHub.changes(r, emptyMap()); assertTrue(c.all.isEmpty()); assertEquals(listOf("new.bin"), c.local)
        File(r, "new.bin").delete(); val old = File(r, "old.bin").apply { writeText("旧") }; val sha = GitHub.blobSha(old); assertEquals(GitHub.blobSha(old.readBytes()), sha)
        assertTrue(GitHub.changes(r, mapOf("old.bin" to sha)).local.isEmpty())
        sized(old, 40_000_001); val d = GitHub.changes(r, mapOf("old.bin" to sha)); assertEquals(listOf("old.bin"), d.local); assertTrue("提交不了的不能混进去", d.all.isEmpty())
        assertTrue("没改过的大文件不算改动", GitHub.changes(r, mapOf("old.bin" to GitHub.blobSha(old))).local.isEmpty())
    }

    /** 先推 A，别人改过的 B 还没拉下来：再提交 B 时仍然要停下。 */
    @Test fun someoneElsesChangeIsRememberedPerFile() {
        val m = GitHub.Meta("o/r", "main", "c1", mapOf("A" to "a2", "B" to "b1", "win.bat" to "crlf"), mapOf("win.bat" to "lf")); val now = mapOf("A" to "a2", "B" to "b2", "win.bat" to "lf", "N" to "n1")
        fun ch(changed: List<String> = emptyList(), added: List<String> = emptyList(), deleted: List<String> = emptyList()) = GitHub.clashes(m, GitHub.Changes(changed, added, deleted), now)
        assertTrue(ch(listOf("A")).isEmpty()); assertEquals(listOf("B"), ch(listOf("A", "B"))); assertEquals(listOf("B"), ch(deleted = listOf("B")))
        assertEquals("远端已有的同名文件", listOf("N"), ch(added = listOf("N"))); assertTrue("换行被转换过的不算别人改的", ch(listOf("win.bat")).isEmpty())
        assertTrue(GitHub.clashes(m, GitHub.Changes(emptyList(), emptyList(), listOf("A")), now - "A").isEmpty())
    }

    @Test fun twoHandlesOnOneDatasetKeepEverything() {
        val d = File(tmp.root, "set"); val a = VisionSet.open(d, listOf("x")); val b = VisionSet.open(d, listOf("x")); val f = Frame(10, 10, IntArray(100))
        val box = JsonArray(emptyList()); a.add(f, box) { byteArrayOf(1) }; b.add(f, box) { byteArrayOf(2) }; a.add(f, box) { byteArrayOf(3) }
        assertEquals(listOf(1, 2, 3), listOf(1, 2, 3).map { a.raw(it).single().toInt() }); assertEquals(3, VisionSet.open(d, listOf("x")).count); assertEquals(3, a.last)
    }

    /** 10 张里只有被留去检查的那几张有框：要换回来一些，不能拿一堆空图去练。 */
    @Test fun trainingAlwaysHasSomethingToLearn() {
        val s = VisionSet.open(File(tmp.root, "t"), listOf("x"))
        fun held(vararg boxed: Int) = s.held((1..10).map { it to if (it in boxed) 1 else 0 })
        assertEquals(listOf(9, 10), held(1)); assertFalse(9 in held(9)); assertEquals(2, held(9).size)
        val both = held(9, 10); assertEquals(2, both.size); assertEquals("一张拿去练，一张留着检查", 1, both.count { it in setOf(9, 10) })
    }

    @Test fun savingNothingIsNotSuccess() {
        val f = tmp.newFile("a.txt").apply { writeText("1234") }; val out = java.io.ByteArrayOutputStream(); PhoneSave.copy(f, out); assertEquals("1234", out.toString()); assertThrows(IOException::class.java) { PhoneSave.copy(f, null) }
    }

    @Test fun everyFileMadeIsOnTheCard() {
        fun o(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
        val none = o("{}")
        assertEquals(listOf("Download/foo.zip"), TaskOutputs.targets("fs.zip", none, o("""{"ok":true,"data":{"zip":"Download/foo.zip"}}""")).map { it.path })
        assertEquals(listOf("Download/a.txt", "Download/b.txt"), TaskOutputs.targets("ws.export", o("""{"names":["a.txt","b.txt","c.txt"],"to":"Download/"}"""),
            o("""{"ok":true,"data":{"saved":2,"files":[{"phone_path":"Download/a.txt","verified":true},{"phone_path":"Download/b.txt","verified":true},{"name":"c.txt","verified":false}]}}""")).map { it.path })
        assertEquals(listOf("Download/a_edit.png"), TaskOutputs.targets("image.edit", none, o("""{"ok":true,"data":{"path":"Download/a_edit.png"}}""")).map { it.path })
    }

    @Test fun removedFilesGoBackWhereTheyWere() {
        val data = tmp.newFolder("files"); val bin = File(data, "recycle/own").apply { mkdirs() }.parentFile!!; val phone = tmp.newFolder("sdcard"); val mine = File(data, "userfiles").apply { mkdirs() }
        File(bin, "100__" + Recycle.mark("code_ws/files/inbox/1230_图.png")).writeText("收"); File(bin, "own/200_ab__" + Recycle.mark("code_ws/files/报告/a.md")).writeText("工")
        File(bin, "300__data｜user｜0｜app.fds.android｜files｜code_ws｜files｜inbox｜旧.txt").writeText("旧"); File(bin, "own/400_ab__只有名字.txt").writeText("名")
        val l = Recycle.list(bin); assertEquals(listOf("我的文件", "收集箱", "工作区/files/报告", "收集箱"), l.map { it.from })
        for (x in l) Recycle.restore(x, phone, mine)
        assertEquals("收", File(data, "code_ws/files/inbox/1230_图.png").readText()); assertEquals("工", File(data, "code_ws/files/报告/a.md").readText()); assertEquals("旧", File(data, "code_ws/files/inbox/旧.txt").readText()); assertEquals("名", File(mine, "只有名字.txt").readText())
        assertTrue(phone.list()!!.isEmpty())
        File(bin, "500__" + Recycle.mark("recycle/x")).writeText("x"); File(bin, "600__" + Recycle.mark("code_ws/../databases/x")).writeText("x")
        for (x in Recycle.list(bin)) assertThrows(IllegalStateException::class.java) { Recycle.restore(x, phone, mine) }
        assertEquals("Download/a", RecycleNames.original("1__Download｜a"))
    }

    @Test fun smallThings() {
        assertEquals(listOf("files/new/report.pdf"), DataFiles.candidates("files/new/report.pdf"))
        val d = tmp.newFolder("in"); val a = File(d, "1231-2300_旧.txt").apply { writeText("x"); setLastModified(1_000_000) }; val b = File(d, "0101-0100_新.txt").apply { writeText("x"); setLastModified(2_000_000) }
        assertEquals(listOf(b, a), Inbox.order(listOf(a, b)))
        assertEquals("", SpecCards.upload("字", 3, 0).note); assertTrue(SpecCards.upload("字", 40, 2).note.let { "前 30 页" in it && "2 页" in it }); assertTrue("120000" in SpecCards.upload("字".repeat(120_001), 0, 0).note)
        assertEquals("files/exam-7/_check_calc.py", WorkExam.local("files/exam/_check_calc.py", "7"))
    }
}
