package app.fds.core.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSearchTest {
    private val tools = listOf(
        Triple("fs.restore", "回收站恢复", "把回收站里的东西恢复到原位置"),
        Triple("fs.delete", "删除文件", "把文件移进回收站"),
        Triple("screen.tap", "点击", "点屏幕上的文字"),
        Triple("gh.push", "推送到 GitHub", "把工作区的改动 push 到仓库")
    )

    @Test fun findsRestoreFromPlainWords() = assertEquals("fs.restore", ToolSearch.rank("恢复删掉的文件", tools, 3).first())
    @Test fun englishWords() = assertEquals("gh.push", ToolSearch.rank("push github", tools, 3).first())
    @Test fun nothingMatchesGivesEmpty() = assertTrue(ToolSearch.rank("天气", tools, 3).isEmpty())
}
