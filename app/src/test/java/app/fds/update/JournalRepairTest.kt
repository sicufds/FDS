package app.fds.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File

/** GPT DESIGN-aed45a3 第 1 项：损坏账本保留原件并由用户接管。 */
class JournalRepairTest {
    @Before fun jvmDirSync() { JournalScan.dirSync = { } }   // JVM 没有 android.system.Os
    private fun dir() = createTempDir("fdsrepair")
    private fun corrupt(d: File, name: String = "1_x.jsonl") = File(d, name).also { it.writeText("{broken") }
    private fun expectFail(block: () -> Unit) { try { block(); fail("应当拒绝") } catch (e: IllegalStateException) { } }

    @Test fun acceptKeepsOriginalAndUnblocks() {
        val d = dir()
        try {
            val f = corrupt(d); val before = f.readBytes()
            val item = JournalScan.unresolved(d).single()
            assertEquals("corrupt", item.state)
            val t = JournalScan.preview(d, item)
            JournalScan.acceptCorrupt(t)
            assertTrue(f.readBytes().contentEquals(before))          // 原件不动
            assertTrue(JournalScan.unresolved(d).isEmpty())
            assertTrue(JournalScan.isAcceptedCorrupt(d, f))
            expectFail { JournalScan.acceptCorrupt(t) }               // 票据只能用一次
        } finally { d.deleteRecursively() }
    }

    @Test fun staleTicketAndChangedContentRejected() {
        val d = dir()
        try {
            val f = corrupt(d)
            val item = JournalScan.unresolved(d).single()
            val old = JournalScan.preview(d, item)
            val cur = JournalScan.preview(d, item)
            expectFail { JournalScan.acceptCorrupt(old) }             // 旧票据
            f.writeText("{broken but different")
            expectFail { JournalScan.acceptCorrupt(cur) }             // 内容变了
            assertEquals("corrupt", JournalScan.unresolved(d).single().state)
        } finally { d.deleteRecursively() }
    }

    @Test fun changedAfterAcceptOrTamperedProofBlocksAgain() {
        val d = dir()
        try {
            val f = corrupt(d)
            JournalScan.acceptCorrupt(JournalScan.preview(d, JournalScan.unresolved(d).single()))
            f.writeText("{other")
            assertEquals(1, JournalScan.unresolved(d).size)
            f.writeText("{broken")
            assertTrue(JournalScan.unresolved(d).isEmpty())
            val cred = File(File(d, "repair"), "1_x.jsonl.accept.json")
            cred.writeText(cred.readText().replace("accepted_unknown", "ok"))
            assertEquals(1, JournalScan.unresolved(d).size)          // 凭证被改
            cred.delete()
            assertEquals(1, JournalScan.unresolved(d).size)          // 只有归档没有凭证
        } finally { d.deleteRecursively() }
    }

    @Test fun missingArchiveBlocks() {
        val d = dir()
        try {
            corrupt(d)
            JournalScan.acceptCorrupt(JournalScan.preview(d, JournalScan.unresolved(d).single()))
            File(File(d, "repair"), "1_x.jsonl.orig").delete()
            assertEquals(1, JournalScan.unresolved(d).size)
        } finally { d.deleteRecursively() }
    }

    @Test fun otherJournalStillBlocksAndLegalUnknownHasNoRepairEntry() {
        val d = dir()
        try {
            corrupt(d, "1_a.jsonl")
            val fp = "a".repeat(64)
            File(d, "2_b.jsonl").writeText("{\"state\":\"begin\",\"fingerprint\":\"$fp\"}\n" +
                "{\"i\":0,\"op\":\"mkdir\",\"path\":\"A/x\",\"to\":\"\",\"state\":\"pending\"}\n")
            val items = JournalScan.unresolved(d)
            val c = items.single { it.state == "corrupt" }
            val legal = items.single { it.state != "corrupt" }
            expectFail { JournalScan.preview(d, legal) }
            JournalScan.acceptCorrupt(JournalScan.preview(d, c))
            assertEquals("pending", JournalScan.unresolved(d).single().state)
        } finally { d.deleteRecursively() }
    }

    @Test fun dirSyncFailureKeepsBlockedAndRetryIsIdempotent() {
        val d = dir()
        try {
            val f = corrupt(d)
            val cred = File(File(d, "repair"), "1_x.jsonl.accept.json")
            JournalScan.dirSync = { if (cred.exists()) throw java.io.IOException("fsync") }
            try { JournalScan.acceptCorrupt(JournalScan.preview(d, JournalScan.unresolved(d).single())); fail() } catch (e: java.io.IOException) { }
            assertTrue(cred.exists())                                     // 凭证已发布但未同步
            assertEquals(1, JournalScan.unresolved(d).size)              // 仍阻断
            JournalScan.dirSync = { }
            JournalScan.acceptCorrupt(JournalScan.preview(d, JournalScan.unresolved(d).single()))
            assertTrue(JournalScan.unresolved(d).isEmpty())
            assertTrue(f.readText() == "{broken")
        } finally { d.deleteRecursively() }
    }

    @Test fun orphanProofWithoutOriginalBlocks() {
        val d = dir()
        try {
            val f = corrupt(d)
            JournalScan.acceptCorrupt(JournalScan.preview(d, JournalScan.unresolved(d).single()))
            f.delete()
            assertEquals(1, JournalScan.unresolved(d).size)
        } finally { d.deleteRecursively() }
    }

    private val id = "a".repeat(64)
    private fun legacy() = listOf(
        """{"state":"begin","fingerprint":"$id"}""",
        """{"i":0,"op":"mkdir","path":"Download/test","to":"","state":"pending","extra":"","post":""}""",
        """{"i":0,"op":"mkdir","path":"Download/test","to":"","state":"done","extra":"","post":"d"}""",
        """{"state":"committed","count":1}""",
        """{"state":"reverted","i":"0"}""",
        """{"state":"undone"}"""
    ).joinToString("\n", postfix = "\n")

    @Test fun exactHistoricalUndoIsReadOnlyAndNeverExecutable() {
        val d = dir()
        try {
            val f = File(d, "1796948504490_aaaaaaaaaaaaaaaa.jsonl").apply { writeText(legacy()) }
            val before = f.readBytes()
            repeat(2) { assertTrue(JournalScan.unresolved(d).isEmpty()) }
            assertTrue(JournalScan.items(f.readLines()) == null)
            assertFalse(JournalScan.isAcceptedCorrupt(d, f))
            assertTrue(before.contentEquals(f.readBytes()))
            assertEquals(1, d.listFiles()!!.size)
        } finally { d.deleteRecursively() }
    }

    @Test fun malformedOrPartialLegacyNeverClearsBlock() {
        val d = dir()
        try {
            val f = File(d, "bad.jsonl")
            val r = """{"state":"reverted","i":"0"}"""
            val l = legacy()
            // The prefix ending at committed is a complete, valid transaction.
            f.writeText(l.substringBefore(r))
            assertFalse(JournalScan.anyUnknown(d))
            for (bad in listOf(
                l.replace("""{"state":"committed","count":1}""" + "\n", ""), l.substringBefore("""{"state":"undone"}"""),
                l.replace(r, "$r\n$r"), l.replace(r, r.replace("\"0\"", "\"00\"")),
                l.replace(r, r.replace("\"0\"", "\"1\"")), l.replace(r, r.dropLast(1) + ",\"bad\":1}"),
                l.replace("\"count\":1", "\"count\":0"), l.replace("\"done\"", "\"unknown\""),
                l.replace("\"done\"", "\"failed\""), l.replace("\"i\":0", "\"i\":\"0\""),
                l.replace("Download/test", "../bad"), l.replace("\"op\":\"mkdir\"", "\"op\":\"other\""),
                l + "{partial", l.replace(id, "bad")
            )) {
                f.writeText(bad)
                assertEquals(bad, listOf("corrupt"), JournalScan.unresolved(d).map { it.state })
                assertEquals(bad, f.readText())
            }
        } finally { d.deleteRecursively() }
    }

    @Test fun legacyCannotBypassExistingRepairEvidence() {
        val d = dir()
        try {
            val f = File(d, "old.jsonl").apply { writeText(legacy()) }
            val rd = File(d, "repair").also { it.mkdir() }
            for (ext in listOf(".orig", ".unsynced", ".accept.json")) {
                val proof = File(rd, f.name + ext).apply { writeText("broken") }
                assertTrue(JournalScan.anyUnknown(d))
                assertTrue(proof.delete())
            }
            File(rd, f.name + ".orig").writeBytes(f.readBytes())
            JournalScan.acceptCorrupt(JournalScan.preview(d, JournalScan.unresolved(d).single()))
            assertTrue(JournalScan.isAcceptedCorrupt(d, f))
            assertFalse(JournalScan.anyUnknown(d))
            File(rd, f.name + ".unsynced").writeText("1")
            assertTrue(JournalScan.anyUnknown(d))
        } finally { d.deleteRecursively() }
    }

    @Test fun diagnosticDoesNotLeakTextAndPreviewRejectsReplacement() {
        val d = dir()
        try {
            val f = File(d, "bad.jsonl").apply { writeText(legacy() + "{private") }
            val old = JournalScan.unresolved(d).single()
            assertTrue(old.path.contains("第 5 行"))
            assertFalse(old.path.contains("private"))
            f.writeText("{private")
            expectFail { JournalScan.preview(d, old) }
            val fresh = JournalScan.unresolved(d).single()
            assertTrue(fresh.path.contains("第 1 行"))
            assertFalse(fresh.path.contains("private"))
            assertEquals("结构或顺序无效", JournalScan.preview(d, fresh).kind)
        } finally { d.deleteRecursively() }
    }
}
