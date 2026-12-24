package app.fds.update

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JournalHeaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val prefix = "abcdef0123456789"
    private val full = prefix + "0".repeat(48)

    private fun scan(raw: String): JournalScan.Item {
        val file = File(folder.root, "1000_$prefix.jsonl")
        file.writeText(raw)
        val item = JournalScan.unresolved(folder.root).single()
        assertEquals("corrupt", item.state)
        assertTrue(JournalScan.anyUnknown(folder.root))
        assertEquals(item, JournalScan.unresolved(folder.root).single())
        assertEquals(raw, file.readText())
        assertFalse(File(folder.root, "repair").exists())
        return item
    }

    @Test fun missingBeginAndRevertedIndexAreReportedWithoutTrustingTheTail() {
        val raw = """
            {"i":0,"state":"pending","path":"sensitive-name"}
            {"i":0,"state":"done"}
            {"state":"committed","count":1}
            {"state":"reverted","i":"0"}
            {"state":"undone"}
        """.trimIndent() + "\n"
        val item = scan(raw)
        assertTrue(item.path.contains("第 1 行"))
        assertTrue(item.path.contains("应为 begin，实际为 pending"))
        assertTrue(item.path.contains("字符串撤回序号×1"))
        assertTrue(item.path.contains("末条 undone"))
        assertFalse(item.path.contains("sensitive-name"))
        assertNull(JournalScan.items(raw.lines()))
        try {
            assertEquals("结构或顺序无效", JournalScan.preview(folder.root, item).kind)
        } finally { JournalScan.cancelPreview() }
    }

    @Test fun matchingShortFingerprintIsStillRejected() {
        val item = scan("""{"state":"begin","fingerprint":"$prefix"}""")
        assertTrue(item.path.contains("长度为 16，要求 64"))
        assertTrue(item.path.contains("前 16 位与文件名一致"))
        assertFalse(item.path.contains(prefix))
    }

    @Test fun malformedFieldsDoNotExposeUntrustedNamesOrValues() {
        val msg = scan("""{"state":"private-state","fingerprint":"$full","sensitive-key":"secret"}""").path
        assertTrue(msg.contains("未识别状态"))
        for (secret in listOf("private-state", "sensitive-key", "secret", prefix)) assertFalse(msg.contains(secret))
        assertTrue(scan("""{"state":"begin"}""").path.contains("缺少 fingerprint"))
        assertTrue(scan("""{"fingerprint":false}""").path.contains("缺少 state"))
        assertTrue(scan("""{"state":null}""").path.contains("state 不是字符串"))
        assertTrue(scan("""{"state":"begin","fingerprint":16}""").path.contains("fingerprint 不是字符串"))
    }

    @Test fun uppercaseAndMismatchedFingerprint() {
        val msg = scan("""{"state":"begin","fingerprint":"${full.uppercase()}"}""").path
        assertTrue(msg.contains("非小写十六进制"))
        assertTrue(msg.contains("与文件名不一致"))
    }

    @Test fun lineNumbersAndLaterFailuresRemainDistinct() {
        assertTrue(scan("\n\n{}").path.startsWith("第 3 行，开始记录无效"))
        assertTrue(scan("{bad").path.contains("不是完整的 JSON 对象"))
        val msg = scan("""{"state":"begin","fingerprint":"$full"}""" + "\n{}").path
        assertTrue(msg.startsWith("第 2 行，字段"))
        assertFalse(msg.contains("开始记录无效"))
    }

    @Test fun largeInvalidFilesDoNotGenerateLongSummaries() {
        val msg = scan("{}\n".repeat(2000)).path
        assertFalse(msg.contains("仅供排查"))
        assertTrue(msg.contains("缺少 state"))
    }
}
