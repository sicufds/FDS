package app.fds

import app.fds.tools.files.FsGuard
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.9.192 回归：文件夹叫「 MyDocuments」（前面有空格）时，AI 写 MyDocuments/语料 找不到。 */
class LoosePathTest {
    private fun root(): File = Files.createTempDirectory("fds").toFile()

    @Test fun leadingSpaceFolderIsFound() {
        val r = root()
        File(r, " MyDocuments/语料").mkdirs()
        File(r, "MyDocuments/fds").mkdirs()   // 同名但不含「语料」的另一个文件夹
        // 精确的 MyDocuments 存在但里面没有「语料」：要回头去试「 MyDocuments」
        assertEquals(" MyDocuments/语料", FsGuard.looseFix(r, "MyDocuments/语料"))
        assertEquals(" MyDocuments/语料", FsGuard.looseFix(r, " mydocuments /语料"))
    }

    @Test fun onlyMatchesWhenUnique() {
        val r = root()
        File(r, "Docs ").mkdirs(); File(r, " Docs").mkdirs()
        assertNull(FsGuard.looseFix(r, "Docs/x"))
    }

    @Test fun caseAndSpaceInsensitive() {
        val r = root()
        File(r, " Notes").mkdirs(); File(r, " Notes/a.txt").writeText("x")
        assertEquals(" Notes/a.txt", FsGuard.looseFix(r, "notes/A.TXT"))
    }

    /** 新建文件时上级用宽松匹配找已有文件夹（resolve 里逐级往上调用 looseFix）。 */
    @Test fun parentOfNewFileMatchesExistingFolder() {
        val r = root()
        File(r, " MyDocuments/语料").mkdirs()
        assertEquals(" MyDocuments/语料", FsGuard.looseFix(r, "MyDocuments/语料"))
    }

    @Test fun rejectsParent() {
        assertNull(FsGuard.looseFix(root(), "../etc"))
    }
}
