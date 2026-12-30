package app.fds.core.isolation

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PyTreeTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun put(root: File, p: String, t: String) = File(root, p).apply { parentFile!!.mkdirs(); writeText(t) }
    private fun refused(why: String, run: () -> Unit) { val e = assertThrows(PyTree.Refused::class.java) { run() }; assertTrue(e.message, e.message!!.contains(why)) }
    private fun files(root: File) = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path + "=" + it.readText() }.sorted().toList()
    private fun change(json: String) = PyTree.parse(json).first

    @Test fun onlyWhatTheCodeNeedsIsHandedOver() {
        val root = tmp.newFolder("ws")
        put(root, "main.py", "x"); put(root, "helper.py", "x"); put(root, "files/账本.csv", "1".repeat(100)); put(root, "files/照片/a.jpg", "2".repeat(100)); put(root, "files/照片/b.jpg", "2".repeat(100))
        put(root, "files/别的.bin", "3".repeat(3_000_000)); put(root, "repos/x/big.py", "x"); put(root, "repos/x/.git/config", "secret")
        val t = PyTree.scan(root)
        assertFalse(t.files.keys.any { ".git" in it }); assertTrue("files/照片" in t.dirs)
        val got = PyTree.choose(t, "main.py", "open('files/账本.csv'); [open(f'files/照片/{n}') for n in x]", 1_000)
        assertEquals(setOf("main.py", "helper.py", "files/账本.csv", "files/照片/a.jpg", "files/照片/b.jpg"), got)
        // 在仓库里运行时，带的是这个仓库的代码
        assertTrue("repos/x/big.py" in PyTree.choose(t, "repos/x/big.py", "")); assertFalse("repos/x/big.py" in PyTree.choose(t, "main.py", ""))
        // 漏掉的补上，同类的一起带；放不下就说放不下
        assertEquals(setOf("files/照片/a.jpg", "files/照片/b.jpg", "main.py"), PyTree.more(t, setOf("main.py"), listOf("files/照片/a.jpg"))); assertNull(PyTree.more(t, emptySet(), listOf("files/别的.bin"), budget = 1000))
        put(root, "repos/x/a/深/c.txt", "y"); PyTree.scan(root).let { u -> assertTrue("repos/x/a/深/c.txt" in PyTree.more(u, emptySet(), listOf("repos/x/big.py"), wide = true)!!); assertFalse("main.py" in PyTree.more(u, emptySet(), listOf("repos/x/big.py"), wide = true)!!) }
        assertTrue(PyTree.scan(root, 3).cut)
    }

    /** 2026-12-24 真机上遇到的：files 里有大安装包，代码又按清单打开仓库里的很多文件。 */
    @Test fun bigFilesNextToTheOnesNeededDoNotCrowdOutTheRest() {
        val root = tmp.newFolder("ws"); put(root, "main.py", "x"); put(root, "files/清单.txt", "x"); for (i in 1..3) put(root, "files/包$i.apk", "1".repeat(300))
        val want = (1..12).map { "repos/x/d$it/f.kt" }; for (p in want) put(root, p, "2".repeat(20))
        val t = PyTree.scan(root); var give = PyTree.choose(t, "main.py", "for l in open('files/清单.txt'): open('repos/x/' + l)", 1_000)
        assertTrue("files/清单.txt" in give)
        // 照 PyBox 的做法：每次只知道第一个没给的
        val asked = linkedSetOf("main.py"); var runs = 1
        while (true) { val miss = want.firstOrNull { it !in give } ?: break; asked.add(miss); give = PyTree.more(t, give, asked, wide = runs > 1, budget = 1_000)!!; runs++ }
        assertTrue("$runs", runs <= 3); assertTrue("main.py" in give && "files/清单.txt" in give)
    }

    @Test fun linksAreNotFollowed() {
        val root = tmp.newFolder("ws"); val out = put(tmp.newFolder("out"), "秘密.txt", "秘密")
        java.nio.file.Files.createSymbolicLink(File(root, "a").toPath(), out.parentFile!!.toPath()); java.nio.file.Files.createSymbolicLink(File(root, "b.txt").toPath(), out.toPath())
        val t = PyTree.scan(root); assertTrue(t.files.isEmpty() && t.dirs.isEmpty())
        refused("链接") { PyTree.apply(t, change("""{"size":1,"list":[{"k":"write","p":"a/新.txt","at":0,"n":1}]}"""), byteArrayOf(65)) { null } }
        refused("链接") { PyTree.apply(t, change("""{"size":1,"list":[{"k":"write","p":"b.txt","at":0,"n":1}]}"""), byteArrayOf(65)) { null } }
        assertEquals("秘密", out.readText())
    }

    @Test fun changesComeBackAfterEverythingIsBackedUp() {
        val root = tmp.newFolder("ws"); put(root, "改.txt", "旧"); put(root, "删.txt", "删"); put(root, "大.bin", "大"); put(root, "没动.txt", "同"); put(root, "空/x.txt", "x")
        val t = PyTree.scan(root); val data = "新内容同".toByteArray(); val saved = ArrayList<String>()
        val c = change("""{"size":12,"list":[{"k":"dir","p":"新夹"},{"k":"write","p":"改.txt","at":0,"n":3},{"k":"write","p":"新夹/新.txt","at":3,"n":6},{"k":"write","p":"没动.txt","at":9,"n":3},
            {"k":"move","p":"新夹/大.bin","from":"大.bin"},{"k":"gone","p":"大.bin"},{"k":"gone","p":"删.txt"},{"k":"gone","p":"空/x.txt"},{"k":"nodir","p":"空"}]}""")
        // 有一个备份不了，就什么都不动
        val was = files(root); refused("已阻止修改：删.txt。太大") { PyTree.apply(t, c, data) { if (it == "删.txt") "太大" else null } }; assertEquals(was, files(root))
        PyTree.apply(t, c, data) { saved.add(it); null }
        assertEquals(listOf("改.txt=新", "新夹/大.bin=大", "新夹/新.txt=内容", "没动.txt=同").sorted(), files(root)); assertFalse(File(root, "空").exists())
        // 内容没变的不算改动
        assertEquals(setOf("改.txt", "新夹/新.txt", "大.bin", "新夹/大.bin", "删.txt", "空/x.txt"), saved.toSet())
    }

    @Test fun swappingNamesKeepsBothFiles() {
        val root = tmp.newFolder("ws"); put(root, "a", "1"); put(root, "b", "2")
        PyTree.apply(PyTree.scan(root), change("""{"size":0,"list":[{"k":"move","p":"b","from":"a"},{"k":"move","p":"a","from":"b"}]}"""), ByteArray(0)) { null }
        assertEquals(listOf("a=2", "b=1"), files(root))
    }

    @Test fun someoneElsesWorkIsNotOverwritten() {
        val root = tmp.newFolder("ws"); put(root, "a.txt", "1"); val t = PyTree.scan(root); val w = { p: String -> change("""{"size":1,"list":[{"k":"write","p":"$p","at":0,"n":1}]}""") }
        put(root, "a.txt", "别人写的"); put(root, "b.txt", "别人新建的")
        refused("被其他操作修改") { PyTree.apply(t, w("a.txt"), byteArrayOf(65)) { null } }; refused("被其他操作创建") { PyTree.apply(t, w("b.txt"), byteArrayOf(65)) { null } }
        assertEquals(listOf("a.txt=别人写的", "b.txt=别人新建的"), files(root))
    }

    @Test fun aLyingSandboxCannotEscape() {
        for (p in listOf("../x", "/etc/x", "a/../../x", "a//b", ".", "a/.git/config", "a\\nb", "a\\\\b")) refused("无效") { PyTree.parse("""{"size":1,"list":[{"k":"write","p":"$p","at":0,"n":1}]}""") }
        refused("不一致") { PyTree.parse("""{"size":1,"list":[{"k":"write","p":"a","at":0,"n":9}]}""") }; refused("超过") { PyTree.parse("""{"size":99999999999,"list":[]}""") }
        val t = PyTree.scan(tmp.newFolder("ws")); refused("不一致") { PyTree.apply(t, change("""{"size":0,"list":[{"k":"move","p":"a","from":"别处"}]}"""), ByteArray(0)) { null } }
    }

    /** 1.9.347：一个装满文件的文件夹不能把仓库里的代码挤出清单。 */
    @Test fun aHugeFolderDoesNotHideTheRest() {
        val r = java.nio.file.Files.createTempDirectory("tree").toFile()
        try {
            val big = java.io.File(r, "files/res").apply { mkdirs() }; for (i in 0 until 60) java.io.File(big, "a%02d.bin".format(i)).writeText("x")
            val deep = java.io.File(r, "repos/FDS/app/src/main/java").apply { mkdirs() }; java.io.File(deep, "A.kt").writeText("x")
            val t = PyTree.scan(r, max = 40, fair = 10)
            assertTrue("repos/FDS/app/src/main/java/A.kt" in t.files); assertTrue(t.cut)
            val all = PyTree.scan(r, max = 1000, fair = 10); assertEquals(61, all.files.size); assertTrue(!all.cut)
        } finally { r.deleteRecursively() }
    }

    /** 1.9.349：很多小文件夹加起来有上万个文件，一样不能挤掉仓库里的代码。 */
    @Test fun manySmallFoldersDoNotHideTheRestEither() {
        val r = java.nio.file.Files.createTempDirectory("tree").toFile()
        try {
            for (b in 0 until 40) { val d = java.io.File(r, "files/game/pack/b%02d".format(b)).apply { mkdirs() }; for (i in 0 until 20) java.io.File(d, "a%02d.bin".format(i)).writeText("x") }
            val want = (0 until 30).map { "repos/FDS/app/src/main/java/m$it/A.kt" }; for (p in want) java.io.File(r, p).apply { parentFile!!.mkdirs(); writeText("x") }
            val t = PyTree.scan(r, max = 200); assertTrue(t.cut); assertTrue(t.files.keys.containsAll(want)); assertTrue(t.files.size + t.dirs.size <= 200)
            val all = PyTree.scan(r); assertEquals(830, all.files.size); assertTrue(!all.cut); assertEquals(all.dirs.size, all.dirs.toSet().size)
        } finally { r.deleteRecursively() }
    }
}
