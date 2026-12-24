package app.fds.update

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HeaderlessReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = folder.root
    private fun sample(n: Int = 11) = buildString {
        repeat(n) { i ->
            for (s in listOf("pending","done"))
                append("""{"i":$i,"op":"move","path":"Download/a$i","to":"Download/b$i","state":"$s","extra":"private","post":"hidden"}""").append('\n')
        }
        append("""{"state":"undone"}""").append('\n')
    }
    private fun preview() = JournalScan.preview(dir, JournalScan.unresolved(dir).single())

    @Test fun elevenPairsGiveCluesOnlyAndCancelLeavesBytesAlone() {
        val raw = sample()
        val f = folder.newFile("1_old.jsonl").apply { writeText(raw) }
        val item = JournalScan.unresolved(dir).single()
        assertTrue(item.path.contains("pending×11"))
        assertFalse(item.path.contains("Download"))
        val t = preview()
        val msg = t.confirmationBody()
        assertTrue(msg.contains("11 组"))
        assertTrue(msg.contains("Download/a10"))
        assertTrue(msg.contains("Download/b10"))
        assertFalse(msg.contains("private"))
        assertFalse(msg.contains("hidden"))
        assertTrue(msg.contains(item.snapshot.take(12)))
        assertTrue(JournalScan.anyUnknown(dir))
        JournalScan.cancelPreview(t)
        assertTrue(runCatching { JournalScan.acceptCorrupt(t) }.isFailure)
        assertTrue(JournalScan.anyUnknown(dir))
        assertEquals(raw, f.readText())
        assertFalse(File(dir,"repair").exists())
    }

    @Test fun mismatchedOutOfOrderOrAmbiguousRowsCannotProduceList() {
        val raw = sample(2)
        for (bad in listOf(raw.replaceFirst("a0","other"),raw.replaceFirst("b0","other"),
            raw.replaceFirst("move","copy"), raw.replaceFirst("done","failed"),
            raw.replace("\"i\":1","\"i\":0"), raw.replace("\"i\":0","\"i\":0,\"i\":0"),
            raw.replace("undone","committed"),raw + "{broken",sample(51)))
            assertNull(HeaderlessReview.describe(bad))
    }

    @Test fun unsafeOrMisleadingPathsAreNotDisplayed() {
        for (bad in listOf("../a","Android/a","/absolute",".secret/a","a\\nb","a\\u202eb","a\\u0000b"))
            assertNull(HeaderlessReview.describe(sample(1).replace("Download/a0",bad)))
    }

    @Test fun canPresentUnindexedPairedRecordsWithoutGeneratingAnIndexGrant() {
        val raw = sample(1).replace("\"i\":0,","")
        assertNotNull(HeaderlessReview.describe(raw))
        assertNull(JournalScan.items(raw.lines()))
    }

    @Test fun changedBytesInvalidateTheDisplayedReview() {
        val f = folder.newFile("2_old.jsonl").apply { writeText(sample()) }
        val t = preview()
        f.writeText(sample().replace("a0","c0"))
        assertTrue(runCatching { JournalScan.acceptCorrupt(t) }.isFailure)
        assertTrue(JournalScan.anyUnknown(dir))
        assertFalse(File(dir,"repair").exists())
    }

    @Test fun staleCancellationCannotReleaseANewerTicket() {
        val f = folder.newFile("3_old.jsonl").apply { writeText(sample()) }
        val old = preview()
        val current = preview()
        JournalScan.cancelPreview(old)
        val sync = JournalScan.dirSync
        try {
            JournalScan.dirSync = { }
            JournalScan.acceptCorrupt(current)
            assertTrue(JournalScan.isAcceptedCorrupt(dir, f))
            assertEquals(sample(), f.readText())
            assertFalse(JournalScan.anyUnknown(dir))
            assertTrue(runCatching { JournalScan.acceptCorrupt(current) }.isFailure)
        } finally { JournalScan.dirSync = sync }
    }
}
