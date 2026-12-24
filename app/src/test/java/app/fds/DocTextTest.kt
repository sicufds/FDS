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
}
