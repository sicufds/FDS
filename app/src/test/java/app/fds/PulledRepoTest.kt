package app.fds

import app.fds.core.ai.Unified
import app.fds.core.command.CommandError
import app.fds.core.command.FdsCommand
import app.fds.tools.dev.GitHub
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.device.WebFetchTool
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** 用 ChatGPT 做扩展时发现：gh.pull 成功了，列表却是空的，读错路径又叫它去看列表。 */
class PulledRepoTest {
    private fun box(test: (File) -> Unit) { val r = Files.createTempDirectory("ws").toFile().canonicalFile; try { test(r) } finally { r.deleteRecursively() } }
    private fun File.make(vararg names: String) = names.forEach { File(this, it).apply { parentFile!!.mkdirs(); writeText("x") } }
    private fun rel(r: File, l: List<File>) = l.map { it.relativeTo(r).path }

    @Test fun aPulledRepoCanBeListed() = box { r ->
        r.make("main.py", "files/a.csv", "repos/ext/README.md", "repos/ext/src/a.kt", "repos/other/b.txt"); File(r, "repos/.meta_x_ext.json").writeText("{}")
        assertEquals(listOf("ext", "other"), CodeWorkspace.repos(r))
        val l = CodeWorkspace.listing(r, "repos/ext", ""); assertEquals(listOf("repos/ext/README.md", "repos/ext/src/a.kt"), rel(r, l.files)); assertEquals(2, l.total); assertTrue(l.dirs.isEmpty())
        assertEquals(listOf("repos/ext/src/a.kt"), rel(r, CodeWorkspace.listing(r, "repos", "A.KT").files))
        assertEquals(3, CodeWorkspace.listing(r, "repos", "").total)
    }

    @Test fun aBigRepoShowsOneLevelInsteadOfTheFirstFewHundred() = box { r ->
        for (i in 1..30) r.make("repos/big/app/f$i.kt"); r.make("repos/big/zoo/z.kt", "repos/big/README.md")
        val l = CodeWorkspace.listing(r, "repos/big", "", 20)
        assertEquals(listOf("repos/big/README.md"), rel(r, l.files)); assertEquals(32, l.total); assertEquals(listOf("app" to 30, "zoo" to 1), l.dirs.map { it.first.name to it.second })
        assertEquals(20, CodeWorkspace.listing(r, "repos/big/app", "f", 20).files.size)
    }

    @Test fun aWrongPathIsAnsweredWithTheRightOne() = box { r ->
        r.make("repos/ext/README.md", "repos/ext/src/a.kt")
        fun why(p: String) = CodeWorkspace.missing(r, p)
        assertTrue(why("ext/README.md"), "repos/ext/README.md" in why("ext/README.md")); assertTrue(why("src/a.kt"), "repos/ext/src/a.kt" in why("src/a.kt"))
        assertTrue(why("repos/ext"), "是文件夹" in why("repos/ext") && "README.md、src/" in why("repos/ext"))
        assertTrue(why("repos/ext/src/b.kt"), "repos/ext/src/ 里有：a.kt" in why("repos/ext/src/b.kt")); assertTrue(why("nope.txt"), "repos/ext" in why("nope.txt"))
    }

    @Test fun namesOutsideTheWorkspaceAreNeverListed() = box { top ->
        top.make("private-name.txt", "ws/repos/ext/a.kt"); val r = File(top, "ws")
        for (p in listOf("../x", "repos/../../x", "..", "repos/ext/../../../private-name.txt", "repos\\..\\..\\x")) CodeWorkspace.missing(r, p).let { assertFalse(it, "private-name" in it); assertTrue(it, "不能有" in it) }
    }

    @Test fun pullingNothingIsNotASuccess() {
        val names = listOf("README.md", "app/src/a.kt", "docs/x.md")
        assertNull(GitHub.noMatch(names, listOf("/app/src"))); assertNull(GitHub.noMatch(names, listOf("nope", "docs")))
        val m = GitHub.noMatch(names, listOf("src")); assertTrue(m, m!!.startsWith("未拉取任何文件") && "README.md、app/、docs/" in m)
    }

    @Test fun aFailedPageSaysWhichKindOfFailure() {
        assertTrue("gh.pull" in WebFetchTool.status(404, "github.com")); assertFalse("gh.pull" in WebFetchTool.status(404, "example.com"))
        val said = listOf(java.net.UnknownHostException(), java.net.SocketTimeoutException(), javax.net.ssl.SSLHandshakeException("x"), java.io.IOException()).map { WebFetchTool.failure(it, "github.com") }
        assertEquals(4, said.distinct().size); assertTrue(said.all { "github.com" in it && "gh.pull" in it }); assertFalse("gh.pull" in WebFetchTool.failure(java.io.IOException(), "notgithub.com"))
    }

    @Test fun extraSlashStillMeansTheWorkspace() {
        assertEquals(Unified.Loc(Unified.Where.WS, "repos/ext/a.kt"), Unified.locate("/repos/ext/a.kt")); assertEquals(Unified.Loc(Unified.Where.WS, "repos"), Unified.locate("/repos"))
        assertEquals(Unified.Where.PHONE, Unified.locate("手机:/repos/a").where); assertEquals(Unified.Where.PHONE, Unified.locate("/reposit/a").where); assertEquals(Unified.Where.PHONE, Unified.locate("/Download/a").where)
        for (p in listOf("repos/ext", "/repos/ext/a.kt")) assertTrue(assertThrows(CommandError::class.java) { FdsCommand.path(p) }.message!!.contains("file.list"))
        assertEquals("/sdcard/repos/a", FdsCommand.path("/sdcard/repos/a"))
    }
}
