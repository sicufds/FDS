package app.fds.audit

import app.fds.StorageUsage
import app.fds.tools.files.PhonePaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 1.9.163 审计：今天修过的 bug 各补一条回归测试，防止再出现。 */
class AuditRegressionTest {
    private fun tmp(): File = Files.createTempDirectory("fds-audit").toFile()

    /** 查找失败不能把修改重定向到相似目录，即使两个目录都授权。 */
    @Test fun missingPathNeverBacktracksAcrossLookalikeFolders() {
        val root = tmp().canonicalFile
        File(root, "MyDocuments/fds").mkdirs()
        File(root, " MyDocuments/中州剧情").mkdirs()
        val hit = PhonePaths.resolve(root, "MyDocuments/中州剧情", "folders", setOf("MyDocuments", " MyDocuments"))
        assertFalse(hit.exists())
        assertEquals("MyDocuments", hit.parentFile!!.name)
    }

    @Test fun recycleTrimDeletesOldestFirst() {
        val d = tmp()
        File(d, "1000__old").writeBytes(ByteArray(600))
        File(d, "2000__mid").writeBytes(ByteArray(600))
        File(d, "3000__new").writeBytes(ByteArray(600))
        StorageUsage.trimToCap(d, 1300)
        assertTrue(!File(d, "1000__old").exists())
        assertTrue(File(d, "2000__mid").exists() && File(d, "3000__new").exists())
    }
}
