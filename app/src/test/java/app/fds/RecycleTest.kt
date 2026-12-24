package app.fds

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecycleTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun bothKindsComeBackAndNothingIsOverwritten() {
        val bin = tmp.newFolder("recycle"); val phone = tmp.newFolder("sdcard"); val mine = tmp.newFolder("userfiles")
        File(bin, "100__Download｜笔记.txt").writeText("旧笔记"); File(bin, "300__Download｜相册").apply { mkdirs() }.let { File(it, "1.jpg").writeText("图") }
        File(bin, "own").mkdirs(); File(bin, "own/200_ab12cd34__账本.xlsx").writeText("账")
        val list = Recycle.list(bin)
        assertEquals(listOf("相册", "账本.xlsx", "笔记.txt"), list.map { it.title }); assertEquals(listOf("Download", "我的文件", "Download"), list.map { it.from })
        // 文件夹整个回来；原位置有同名的不覆盖，回收站里的也还在
        assertEquals("已恢复到：Download/相册", Recycle.restore(list[0], phone, mine)); assertEquals("图", File(phone, "Download/相册/1.jpg").readText()); assertFalse(list[0].file.exists())
        File(phone, "Download/笔记.txt").writeText("新笔记")
        assertThrows(IllegalStateException::class.java) { Recycle.restore(list[2], phone, mine) }
        assertEquals("新笔记", File(phone, "Download/笔记.txt").readText()); assertTrue(list[2].file.exists())
        // 「我的文件」里同名的换个名字
        File(mine, "账本.xlsx").writeText("新账")
        assertEquals("已恢复到：我的文件/账本 (2).xlsx", Recycle.restore(list[1], phone, mine)); assertEquals("新账", File(mine, "账本.xlsx").readText()); assertEquals("账", File(mine, "账本 (2).xlsx").readText())
        assertEquals(1, Recycle.list(bin).size)
    }

    @Test fun aStrangeNameCannotEscapeTheStorage() {
        val bin = tmp.newFolder("recycle"); val phone = tmp.newFolder("sdcard"); val mine = tmp.newFolder("userfiles")
        File(bin, "100__..｜..｜坏.txt").writeText("x")
        assertThrows(IllegalStateException::class.java) { Recycle.restore(Recycle.list(bin)[0], phone, mine) }
    }
}
