package app.fds

import app.fds.tools.files.DataFiles
import org.junit.Assert.assertEquals
import org.junit.Test

class Ver1820Test {
    @Test
    fun folderTargetsGetFileName() {
        // 上次的 bug：to 写成文件夹名（没有 /），五个文件写成同一个文件
        assertEquals("Documents/十字军/缝补版/a.png", DataFiles.destName("Documents/十字军/缝补版", "a.png"))
        assertEquals("Documents/x/a.png", DataFiles.destName("Documents/x/", "a.png"))
        assertEquals("Documents/x/b.png", DataFiles.destName("Documents/x/b.png", "a.png"))
        assertEquals("Documents/v1.2/a.png", DataFiles.destName("Documents/v1.2", "a.png", isDir = true))
    }
}
