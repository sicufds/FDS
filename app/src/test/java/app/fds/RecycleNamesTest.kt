package app.fds

import app.fds.tools.files.RecycleNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.9.194 回归：AI 写原路径或文件名从回收站恢复，以前一律「回收站里没有这一项」。 */
class RecycleNamesTest {
    private val items = listOf("100__ MyDocuments｜语料｜微调包", "200__Download｜a.txt", "300__Download｜a.txt", "400__DCIM｜a.txt")

    @Test fun byInternalName() = assertEquals("200__Download｜a.txt", RecycleNames.pick(items, "200__Download｜a.txt"))
    @Test fun byOriginalPathTakesNewest() = assertEquals("300__Download｜a.txt", RecycleNames.pick(items, "手机:/Download/a.txt"))
    @Test fun spaceInFolderName() = assertEquals("100__ MyDocuments｜语料｜微调包", RecycleNames.pick(items, "MyDocuments/语料/微调包"))
    @Test fun uniqueBaseName() = assertEquals("100__ MyDocuments｜语料｜微调包", RecycleNames.pick(items, "微调包"))
    @Test fun ambiguousBaseNameIsNotGuessed() = assertNull(RecycleNames.pick(items, "a.txt"))
    @Test fun originalPath() = assertEquals(" MyDocuments/语料/微调包", RecycleNames.original(items[0]))
}
