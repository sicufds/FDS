package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeTest {
    @Test fun chunksKeepParagraphsAndCapLength() {
        val c = Knowledge.chunks("第一段。\n\n第二段。\n\n" + "长".repeat(1200))
        assertEquals("第一段。\n第二段。", c[0])
        assertTrue(c.all { it.length <= 500 })
        assertEquals(4, c.size)
    }

    @Test fun picksRelevantBlocksOnly() {
        val blocks = listOf(
            "a.md" to "我们店的退货规则：七天内可以退货，需要保留包装。",
            "b.md" to "今天天气很好，适合出去走走。",
            "c.md" to "发货时间是下单后两天。"
        )
        val got = Knowledge.pick("客人问退货规则是什么", blocks)
        assertEquals(listOf("a.md"), got.map { it.first })
        assertTrue(Knowledge.pick("hello", blocks).isEmpty())
    }

    @Test fun extractsWordText() {
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bos).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            z.write("<w:document><w:body><w:p><w:r><w:t>退货规则</w:t></w:r></w:p><w:p><w:r><w:t>七天内</w:t></w:r></w:p></w:body></w:document>".toByteArray())
            z.closeEntry()
        }
        val t = Knowledge.officeText("docx", bos.toByteArray())
        assertTrue(t.contains("退货规则") && t.contains("七天内"))
        assertEquals("", Knowledge.officeText("docx", ByteArray(3)))
    }

    private class Counting(private val size: Long) : java.io.InputStream() {
        var read = 0L; var closed = false
        override fun read(): Int = if (read >= size) -1 else { read++; 'a'.code }
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (read >= size) return -1; val k = minOf(len.toLong(), size - read).toInt(); b.fill('a'.code.toByte(), off, off + k); read += k; return k }
        override fun close() { closed = true }
    }
    private fun box(run: (java.io.File, java.io.File) -> Unit) { val b = java.io.File.createTempFile("kb-", "").apply { delete(); mkdirs() }
        try { run(java.io.File(b, "in").apply { mkdirs() }, java.io.File(b, "tmp").apply { mkdirs() }) } finally { b.deleteRecursively() } }

    /** 第二轮审计 02：不同文件夹里的两份同名资料，后一份盖掉了前一份，界面还说放进了两份。 */
    @Test fun sameNamesDoNotOverwriteEachOther() = box { to, tmp ->
        fun put(name: String, text: String) = Knowledge.add(to, tmp, name) { text.byteInputStream() }
        val long = "长".repeat(100)
        val got = listOf(put("a.txt", "一"), put("a.txt", "二"), put("A.txt", "三"), put("a.txt", "一"), put("$long.md", "四"), put("${long}尾.md", "五"), put("图.png", "六"), put("../../坏:名.txt", "七"))
        assertEquals(listOf("a.txt", "a (2).txt", "A (3).txt", "a.txt"), got.take(4).map { it.name }); assertEquals(Knowledge.Got.SAME, got[3].got); assertEquals(Knowledge.Got.RENAMED, got[5].got); assertEquals(Knowledge.Got.FAILED, got[6].got)
        assertEquals(listOf("一", "二", "三"), listOf("a.txt", "a (2).txt", "A (3).txt").map { java.io.File(to, it).readText() }); assertEquals(6, to.listFiles()!!.size); assertTrue(to.listFiles()!!.all { it.extension in Knowledge.TEXT_EXT }); assertTrue(tmp.listFiles()!!.isEmpty())
        val w = KbImport.words(got, 9); for (x in listOf("已添加 6 份", "3 份与其他资料同名", "a (2).txt", "1 份内容与已有资料相同", "添加失败 1 份", "图.png", "剩余 1 份未添加")) assertTrue(w, x in w)
    }

    /** 第二轮审计 03：先整个读进内存才判断大小。 */
    @Test fun tooBigStopsEarlyAndStoppingLeavesNothing() = box { to, tmp ->
        val huge = Counting(4L shl 30); assertEquals(Knowledge.Got.FAILED, Knowledge.add(to, tmp, "大.txt") { huge }.got); assertEquals(Knowledge.MAX_FILE + 1, huge.read); assertTrue(huge.closed)
        assertEquals(Knowledge.Got.FAILED, Knowledge.add(to, tmp, "多一个.txt") { Counting(Knowledge.MAX_FILE + 1) }.got); assertEquals(Knowledge.Got.NEW, Knowledge.add(to, tmp, "刚好.txt") { Counting(Knowledge.MAX_FILE) }.got)
        val s = Counting(1L shl 20); try { Knowledge.add(to, tmp, "停.txt", { s.read > 100_000 }) { s }; org.junit.Assert.fail() } catch (_: java.util.concurrent.CancellationException) { }
        assertEquals(Knowledge.Got.FAILED, Knowledge.add(to, tmp, "断.txt") { object : java.io.InputStream() { override fun read(): Int = throw java.io.IOException() } }.got)
        assertEquals(listOf("刚好.txt"), to.list()!!.toList()); assertTrue(tmp.list()!!.isEmpty())
    }

    @Test fun readingFileByFileFindsTheSameOnes() {
        val r = java.util.Random(7); val words = "退货规则发货时间保留包装下单客人天气散步".chunked(2)
        val files = (0 until 40).map { f -> "$f.md" to (0 until 12).joinToString("\n\n") { (0 until 60).joinToString("") { words[r.nextInt(words.size)] } } }
        val q = "客人问退货规则和发货时间"; val terms = app.fds.core.ai.ToolSearch.terms(q)
        val all = files.flatMap { (n, t) -> Knowledge.chunks(t).map { n to it } }
        val want = all.map { b -> b to terms.count { it in b.second.lowercase() } }.filter { it.second >= 2 }.sortedByDescending { it.second }.take(3).map { it.first }
        val top = Knowledge.Top(q); for ((n, t) in files) top.offerFile(n, t); assertEquals(want, top.best()); assertEquals(want, Knowledge.pick(q, all)); assertEquals(3, want.size)
        assertTrue(Knowledge.Top("…？").idle)
    }

    /** 第二轮审计 04：日志说「只发任务本身」，其实还带了资料和范例。 */
    @Test fun theLogSaysWhatIsReallySent() {
        val kb = listOf("a.md" to "甲", "a.md" to "乙"); val ex = listOf(Examples.Ex(1, "问", "答")); val talk = List(4) { kotlinx.serialization.json.buildJsonObject { } }
        val none = TaskContext(); assertTrue(none.messages.isEmpty()); assertEquals("当前问题 5 字，角色设定；未附带聊天历史和往事", none.words(5, 0))
        val fresh = TaskContext(kb, ex); assertEquals(4, fresh.messages.size); fresh.words(5, 2).let { for (x in listOf("资料库 2 段（a.md）", "范例 1 段", "记得的事 2 条", "未附带聊天历史和往事")) assertTrue(it, x in it) }
        val on = TaskContext(kb, ex, listOf("- 昨天 去了海边"), talk); assertEquals(10, on.messages.size); assertEquals(talk, on.messages.takeLast(4))
        on.words(5, 0).let { assertTrue(it, "聊天历史 2 轮" in it && "往事 1 件" in it && "未附带" !in it) }
    }
}
