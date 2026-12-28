package app.fds

import app.fds.tools.files.DocText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocTextTest {
    @Test fun docxParagraphs() {
        val xml = "<w:p><w:r><w:t>你好</w:t></w:r></w:p><w:p><w:r><w:t xml:space=\"preserve\">A &amp; B</w:t></w:r></w:p>"
        assertEquals("你好\nA & B", DocText.docxText(xml))
    }

    @Test fun sharedAndSheet() {
        val shared = DocText.sharedStrings("<sst><si><t>姓名</t></si><si><t>金额</t></si></sst>")
        assertEquals(listOf("姓名", "金额"), shared)
        val sheet = "<sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"C1\" t=\"s\"><v>1</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>张三</t></is></c><c r=\"B2\" s=\"1\"/><c r=\"C2\"><v>12.5</v></c></row></sheetData>"
        assertEquals("姓名\t\t金额\n张三\t\t12.5", DocText.sheetText(sheet, shared))
    }

    @Test fun pptxSlide() {
        assertEquals("标题\n要点", DocText.pptxSlideText("<a:p><a:r><a:t>标题</a:t></a:r></a:p><a:p><a:r><a:t>要点</a:t></a:r></a:p>"))
    }

    @Test fun snippetsFindAndLimit() {
        val text = "aaa Hello world ".repeat(20)
        val s = DocText.snippets(text, "hello", 5, 3)
        assertEquals(3, s.size)
        assertTrue(s[0].second.contains("Hello"))
        assertEquals(0, DocText.snippets(text, "", 5, 3).size)
    }

    @Test fun oldChineseFilesAreReadable() {
        val s = "姓名,金额\n张三,12.5\n"
        assertEquals(s, DocText.decode(s.toByteArray(java.nio.charset.Charset.forName("GBK"))))
        assertEquals(s, DocText.decode(s.toByteArray()))
        assertEquals(s, DocText.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + s.toByteArray()))
        // 开头一段正好切在一个字中间
        assertEquals("姓", DocText.decode("姓名".toByteArray().copyOf(5)))
        // 只坏了一个字节，不能整份当成 GBK
        val hurt = "这是一份很长的说明文字".toByteArray() + byteArrayOf(0xFF.toByte()) + "后面还有".toByteArray()
        assertTrue(DocText.decode(hurt).startsWith("这是一份很长的说明文字"))
        assertEquals("", DocText.decode(ByteArray(0)))
    }

    @Test fun emptySharedStringKeepsItsPlace() {
        assertEquals(listOf("a", "", "b"), DocText.sharedStrings("<sst><si><t>a</t></si><si/><si><t>b</t></si></sst>"))
    }

    @Test fun sheetsAndSlidesFollowTheOrderTheUserSees() {
        val files = mapOf(
            "xl/workbook.xml" to "<workbook><sheets><sheet name=\"总表\" sheetId=\"3\" r:id=\"rId2\"/><sheet name=\"A&amp;B\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "<Relationships><Relationship Id=\"rId1\" Type=\"t\" Target=\"worksheets/sheet1.xml\"/><Relationship Target=\"/xl/worksheets/sheet3.xml\" Id=\"rId2\"/></Relationships>",
            "xl/worksheets/sheet1.xml" to "", "xl/worksheets/sheet3.xml" to "",
            "ppt/presentation.xml" to "<p:sldIdLst><p:sldId id=\"257\" r:id=\"rId9\"/><p:sldId id=\"256\" r:id=\"rId8\"/></p:sldIdLst>",
            "ppt/_rels/presentation.xml.rels" to "<Relationship Id=\"rId8\" Target=\"slides/slide1.xml\"/><Relationship Id=\"rId9\" Target=\"slides/slide2.xml\"/>",
            "ppt/slides/slide1.xml" to "", "ppt/slides/slide2.xml" to "")
        assertEquals(listOf("总表" to "xl/worksheets/sheet3.xml", "A&B" to "xl/worksheets/sheet1.xml"), DocText.sheets(files.keys) { files[it] })
        assertEquals(listOf("ppt/slides/slide2.xml", "ppt/slides/slide1.xml"), DocText.slides(files.keys) { files[it] })
        // 没有顺序信息时按编号，10 排在 2 后面
        val plain = listOf("xl/worksheets/sheet10.xml", "xl/worksheets/sheet2.xml")
        assertEquals(plain.reversed(), DocText.sheets(plain) { null }.map { it.second })
    }

    @Test fun photoDirections() {
        assertEquals(90 to false, Upright.turn(6)); assertEquals(270 to false, Upright.turn(8)); assertEquals(180 to false, Upright.turn(3))
        assertEquals(0 to false, Upright.turn(1)); assertEquals(0 to false, Upright.turn(0))
    }
}
