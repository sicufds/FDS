package app.fds.core

import app.fds.core.kernel.fs.FsTx
import app.fds.core.kernel.grant.CommitPermit
import app.fds.core.kernel.grant.GrantStore
import app.fds.core.kernel.grant.Scope
import app.fds.core.kernel.grant.Subject
import app.fds.core.kernel.grant.TaskHandle
import app.fds.core.kernel.grant.Outcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FsTxTest {
    private fun tree(): File {
        val root = createTempDir("fdsroot")
        File(root, "Download/sub").mkdirs()
        File(root, "Download/a.jpg").writeText("x")
        File(root, "Download/b.jpg").writeText("x")
        File(root, "Download/c.pdf").writeText("pdf")
        File(root, "Download/sub/d.txt").writeText("t")
        return root
    }

    private fun m(json: String) = FsTx.parse(Json.parseToJsonElement(json) as JsonArray)

    private val organize = """[{"op":"mkdir","path":"Download/图片"},{"op":"move","path":"Download/a.jpg","to":"Download/图片/a.jpg"},
        {"op":"trash","path":"Download/b.jpg"},{"op":"mkdir","path":"Download/文档"},{"op":"move","path":"Download/c.pdf","to":"Download/文档/c.pdf"},
        {"op":"mkdir","path":"Download/其他"},{"op":"move","path":"Download/sub","to":"Download/其他/sub2"},{"op":"write_text","path":"Download/说明.txt","text":"整理记录"}]"""

    private fun snapshot(root: File): Map<String, String> = root.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(root).path to it.readText() }
    private fun dirs(root: File): Set<String> = root.walkTopDown().filter { it.isDirectory }.map { it.relativeTo(root).path }.toSet()

    /** §9：可信入口签发句柄 → 批准后 authorizeCommit → FsTx 走 start/check/close。 */
    private class Granted(val gs: GrantStore, val h: TaskHandle, val p: CommitPermit) {
        val gate = object : FsTx.Gate {
            override fun start() = gs.start(p)
            override fun check(resourceKey: String) = gs.check(p, resourceKey)
            override fun close(outcome: Outcome) = gs.close(p, outcome)
        }
    }
    private fun permit(man: FsTx.Manifest, gs: GrantStore = GrantStore({ 0L }, { 0L })): Granted {
        val h = gs.beginTask(Subject.LocalAgent("t"), 0L, Scope.of("file.write:*", "file.read:*"))!!
        return Granted(gs, h, gs.authorizeCommit(h, 0L, man.fingerprint, FsTx.writeKeys(man))!!)
    }

    private fun apply(man: FsTx.Manifest, root: File, bin: File, journal: File, scope: (String) -> String? = { null }): FsTx.Result {
        val g = permit(man)
        return FsTx.apply(man, g.p, g.gate, root, journal, trashDest = { f -> File(bin, "t_" + System.nanoTime() + "_" + f.name) }, scope = scope)
    }

    @Test fun validApplyAndUndoRestoresEverything() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val before = snapshot(root); val beforeDirs = dirs(root)
            val man = m(organize)
            assertTrue(FsTx.validate(man, root).toString(), FsTx.validate(man, root).isEmpty())
            val journal = File(bin, "j.jsonl")
            val r = apply(man, root, bin, journal)
            assertTrue(r.why, r.ok)
            assertTrue(File(root, "Download/图片/a.jpg").exists())
            assertFalse(File(root, "Download/b.jpg").exists())
            assertTrue(File(root, "Download/其他/sub2/d.txt").exists())
            assertEquals("整理记录", File(root, "Download/说明.txt").readText())
            val (n, problems) = FsTx.undo(root, journal)
            assertTrue(problems.toString(), problems.isEmpty())
            assertEquals(8, n)
            assertEquals(before, snapshot(root))
            assertEquals(beforeDirs, dirs(root))
            assertTrue(FsTx.fullyUndone(journal))
            val undoLines = journal.readLines().filter { it.contains("\"reverted\"") }
            assertEquals(8, undoLines.size)
            assertTrue(undoLines.all { !it.contains("\"i\":\"") })
            assertEquals("撤回后重扫出现损坏记录", emptyList<app.fds.update.JournalScan.Item>(), app.fds.update.JournalScan.unresolved(bin))
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun refusesUnapprovedOrChangedManifest() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m(organize)
            val other = m("""[{"op":"mkdir","path":"Download/zz"}]""")
            val g = permit(other)
            val r = FsTx.apply(man, g.p, g.gate, root, File(bin, "j"), trashDest = { File(bin, it.name) })
            assertFalse(r.ok); assertEquals(0, r.done)
            assertTrue(File(root, "Download/a.jpg").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun revokedTaskStopsCommit() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m(organize)
            val g = permit(man)
            g.gs.endTask(g.h)
            val r = FsTx.apply(man, g.p, g.gate, root, File(bin, "j"), trashDest = { File(bin, it.name) })
            assertFalse(r.ok); assertEquals(0, r.done)
            assertTrue(File(root, "Download/a.jpg").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun failedPrecheckVoidsReadyPermit() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m("""[{"op":"move","path":"Download/a.jpg","to":"Download/z.jpg"}]""")
            val g = permit(man)
            File(root, "Download/z.jpg").writeText("block")   // 预演后现实变了
            assertFalse(FsTx.apply(man, g.p, g.gate, root, File(bin, "j1"), trashDest = { File(bin, it.name) }).ok)
            File(root, "Download/z.jpg").delete()            // 即使障碍消失，同一许可也不能再用
            assertFalse(FsTx.apply(man, g.p, g.gate, root, File(bin, "j2"), trashDest = { File(bin, it.name) }).ok)
            assertTrue(File(root, "Download/a.jpg").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun manifestOpsCannotBeMutated() {
        val man = m(organize)
        val fp = man.fingerprint
        @Suppress("UNCHECKED_CAST")
        val raw = man.ops as MutableList<FsTx.Op>
        try { raw.clear() } catch (e: UnsupportedOperationException) { }
        assertEquals(8, man.ops.size)
        assertEquals(fp, man.fingerprint)
    }

    @Test fun permitCannotBeReusedAfterApply() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m("""[{"op":"mkdir","path":"Download/once"}]""")
            val g = permit(man)
            assertTrue(FsTx.apply(man, g.p, g.gate, root, File(bin, "j1"), trashDest = { File(bin, it.name) }).ok)
            File(root, "Download/once").delete()
            val again = FsTx.apply(man, g.p, g.gate, root, File(bin, "j2"), trashDest = { File(bin, it.name) })
            assertFalse(again.ok)
            assertFalse(File(root, "Download/once").exists())
            assertFalse(File(bin, "j2").exists())   // start 失败不写账本
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun undoKeepsPreExistingFolder() {   // C01
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            File(root, "Download/图片").mkdirs()
            val man = m("""[{"op":"mkdir","path":"Download/图片"},{"op":"move","path":"Download/a.jpg","to":"Download/图片/a.jpg"}]""")
            val j = File(bin, "j")
            assertTrue(apply(man, root, bin, j).ok)
            FsTx.undo(root, j)
            assertTrue(File(root, "Download/图片").isDirectory)
            assertTrue(File(root, "Download/a.jpg").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun writeTextIgnoresStrayTarget() {   // C02
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m("""[{"op":"write_text","path":"Download/new.txt","text":"hi","to":"Download/c.pdf"}]""")
            assertEquals("", man.ops[0].to)
            val j = File(bin, "j")
            assertTrue(apply(man, root, bin, j).ok)
            FsTx.undo(root, j)
            assertTrue(File(root, "Download/c.pdf").exists())
            assertFalse(File(root, "Download/new.txt").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun undoSkipsFilesChangedAfterwardsAndCanResume() {   // C03 + C06
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m("""[{"op":"copy","path":"Download/c.pdf","to":"Download/c2.pdf"},{"op":"move","path":"Download/a.jpg","to":"Download/a2.jpg"}]""")
            val j = File(bin, "j")
            assertTrue(apply(man, root, bin, j).ok)
            File(root, "Download/c2.pdf").writeText("用户后来改了")
            val (n, problems) = FsTx.undo(root, j)
            assertEquals(1, n)                                   // a.jpg 挪回来了
            assertEquals(1, problems.size)                       // c2.pdf 被改过，不删
            assertEquals("用户后来改了", File(root, "Download/c2.pdf").readText())
            assertTrue(File(root, "Download/a.jpg").exists())
            assertFalse(FsTx.fullyUndone(j))
            assertTrue(app.fds.update.JournalScan.items(j.readLines())?.isEmpty() == true)
            // 再撤一次：已撤的不重复，冲突的仍然不动
            val (n2, p2) = FsTx.undo(root, j)
            assertEquals(0, n2); assertEquals(1, p2.size)
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun undoKeepsACopiedFolderWithSameLengthEdits() {
        for (edit in listOf("内容", "空文件夹", "没有")) {
            val root = tree(); val bin = createTempDir("fdsbin")
            try {
                val j = File(bin, "j"); assertTrue(apply(m("""[{"op":"copy","path":"Download/sub","to":"Download/sub2"}]"""), root, bin, j).ok)
                if (edit == "内容") File(root, "Download/sub2/d.txt").writeText("u") else if (edit == "空文件夹") File(root, "Download/sub2/new").mkdirs()
                assertEquals(edit, if (edit == "没有") 1 else 0, FsTx.undo(root, j).first)
                assertEquals(edit, edit != "没有", File(root, "Download/sub2").exists())
            } finally { root.deleteRecursively(); bin.deleteRecursively() }
        }
    }

    @Test fun scopeBlocksOtherFolders() {   // A01
        val root = tree()
        try {
            File(root, "DCIM").mkdirs(); File(root, "DCIM/p.jpg").writeText("p")
            val only = { rel: String -> if (rel.substringBefore('/') == "Download") null else "不在允许范围" }
            val p = FsTx.validate(m("""[{"op":"move","path":"DCIM/p.jpg","to":"Download/p.jpg"},{"op":"move","path":"Download/a.jpg","to":"DCIM/a.jpg"}]"""), root, only)
            assertEquals(2, p.count { it.contains("不在允许范围") })
        } finally { root.deleteRecursively() }
    }

    @Test fun pendingWithoutDoneIsCheckedNotBlindlyReverted() {   // C04
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val j = File(bin, "j")
            // 模拟：写了 pending 就崩了，其实没动手
            j.writeText("""{"i":0,"op":"move","path":"Download/a.jpg","to":"Download/z.jpg","state":"pending","extra":"","post":""}""" + "\n")
            val (n, problems) = FsTx.undo(root, j)
            assertEquals(0, n); assertTrue(problems.isNotEmpty())
            assertFalse(j.readText().contains("reverted"))
            assertTrue(File(root, "Download/a.jpg").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun refusesOverwriteMissingAndForbidden() {
        val root = tree()
        try {
            val p = FsTx.validate(m("""[{"op":"move","path":"Download/a.jpg","to":"Download/b.jpg"},
                {"op":"trash","path":"Download/zzz"},{"op":"write_text","path":"Download/c.pdf","text":"x"},
                {"op":"trash","path":"Android/data/x"},{"op":"move","path":"Download/a.jpg","to":"Download/新/a.jpg"},
                {"op":"rm","path":"Download/a.jpg"},{"op":"move","path":"Download/../../etc","to":"x"}, 5]"""), root)
            assertTrue(p.any { it.contains("不覆盖") && it.contains("b.jpg") })
            assertTrue(p.any { it.contains("zzz") })
            assertTrue(p.any { it.contains("c.pdf") })
            assertTrue(p.any { it.contains("Android") })
            assertTrue(p.any { it.contains("mkdir") })
            assertTrue(p.count { it.contains("不认识") } >= 2)   // rm 和不是对象的条目都拒绝
            assertTrue(p.any { it.contains("..") })
        } finally { root.deleteRecursively() }
    }

    @Test fun movedFolderChildrenAreGoneInValidation() {   // B03 的内核一侧
        val root = tree()
        try {
            val p = FsTx.validate(m("""[{"op":"mkdir","path":"Download/X"},{"op":"move","path":"Download/sub","to":"Download/X/sub"},
                {"op":"trash","path":"Download/sub/d.txt"}]"""), root)
            assertTrue(p.any { it.contains("不存在") })
        } finally { root.deleteRecursively() }
    }

    @Test fun cardComesFromManifestAndFingerprintBindsIt() {
        val a = m(organize)
        val card = FsTx.card(a)
        assertTrue(card.contains("移入回收站") && card.contains("Download/b.jpg"))
        assertTrue(card.contains("移动 3 个"))
        assertNotEquals(a.fingerprint, m(organize.replace("b.jpg", "c.pdf")).fingerprint)
        assertEquals(64, a.fingerprint.length)
    }

    @Test fun normalizesPhonePaths() {
        assertEquals("Download/a.pdf", FsTx.norm("手机:/Download/a.pdf"))
        assertEquals("Download/a.pdf", FsTx.norm("/storage/emulated/0/Download/./a.pdf"))
        assertEquals("Download/a.pdf", FsTx.norm("/sdcard/Download/a.pdf"))
    }

    // ---- 并发 / 账本故障 / 停止 / 迟到批准（Claude 执行层回归） ----

    @Test fun concurrentApplyWithSamePermitRunsOnce() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m("""[{"op":"write_text","path":"Download/race.txt","text":"x"}]""")
            val g = permit(man)
            val oks = java.util.concurrent.atomic.AtomicInteger()
            val go = java.util.concurrent.CountDownLatch(1)
            val ts = (1..8).map { k -> Thread {
                go.await()
                try { if (FsTx.apply(man, g.p, g.gate, root, File(bin, "j$k"), trashDest = { File(bin, it.name) }).ok) oks.incrementAndGet() } catch (e: Exception) { }
            }.also { it.start() } }
            go.countDown(); ts.forEach { it.join() }
            assertEquals(1, oks.get())
            assertEquals("x", File(root, "Download/race.txt").readText())
            assertEquals(1, bin.listFiles()!!.count { it.name.startsWith("j") })   // 只有拿到 start 的那个写了账本
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun walWriteFailureClosesPermitAndChangesNothing() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            val man = m("""[{"op":"mkdir","path":"Download/walfail"}]""")
            val g = permit(man)
            val badJournal = File(bin, "isdir").also { it.mkdirs() }   // 账本写不进去
            val threw = try { FsTx.apply(man, g.p, g.gate, root, badJournal, trashDest = { File(bin, it.name) }); false } catch (e: Exception) { true }
            assertTrue(threw)
            assertFalse(File(root, "Download/walfail").exists())
            // 状态不明不重试：同一许可已关闭
            assertFalse(FsTx.apply(man, g.p, g.gate, root, File(bin, "j2"), trashDest = { File(bin, it.name) }).ok)
            assertFalse(File(root, "Download/walfail").exists())
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun stopMidApplyHaltsBeforeNextOp() {
        val root = tree(); val bin = createTempDir("fdsbin")
        try {
            var epoch = 0L
            val gs = GrantStore({ 0L }, { epoch })
            val man = m("""[{"op":"mkdir","path":"Download/s1"},{"op":"mkdir","path":"Download/s2"},{"op":"mkdir","path":"Download/s3"}]""")
            val h = gs.beginTask(Subject.LocalAgent("t"), 0L, Scope.of("file.write:*"))!!
            val p = gs.authorizeCommit(h, 0L, man.fingerprint, FsTx.writeKeys(man))!!
            var checks = 0
            val gate = object : FsTx.Gate {
                override fun start() = gs.start(p)
                override fun check(resourceKey: String): Boolean { if (++checks == 2) epoch = 1L; return gs.check(p, resourceKey) }   // 第二条前用户按停止
                override fun close(outcome: Outcome) = gs.close(p, outcome)
            }
            val r = FsTx.apply(man, p, gate, root, File(bin, "j"), trashDest = { File(bin, it.name) })
            assertFalse(r.ok); assertEquals(1, r.done)
            assertTrue(File(root, "Download/s1").exists())
            assertFalse(File(root, "Download/s2").exists())
            assertFalse(File(root, "Download/s3").exists())
            assertFalse(gs.start(p))
        } finally { root.deleteRecursively(); bin.deleteRecursively() }
    }

    @Test fun lateApprovalAfterStopOrEndIsRefused() {
        var epoch = 0L
        val gs = GrantStore({ 0L }, { epoch })
        val man = m("""[{"op":"mkdir","path":"Download/late"}]""")
        val h = gs.beginTask(Subject.LocalAgent("t"), 0L, Scope.of("file.write:*"))!!
        epoch = 1L                                         // 审批弹窗期间按了停止
        assertEquals(null, gs.authorizeCommit(h, 0L, man.fingerprint, FsTx.writeKeys(man)))
        val h2 = gs.beginTask(Subject.LocalAgent("t"), 1L, Scope.of("file.write:*"))!!
        gs.endTask(h2)                                     // 任务已结束后才点允许
        assertEquals(null, gs.authorizeCommit(h2, 1L, man.fingerprint, FsTx.writeKeys(man)))
    }
}
