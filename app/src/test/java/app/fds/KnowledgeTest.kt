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
}
