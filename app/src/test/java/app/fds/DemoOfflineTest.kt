package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class DemoOfflineTest {
    @Test fun everyDemoFileHasAFolder() {
        val byCat = DemoTry.FILES.groupBy { DemoTry.category(it) }.mapValues { it.value.size }
        assertEquals(mapOf("图片" to 4, "文档" to 5, "重复" to 2, "表格" to 2, "其他" to 3), byCat)
    }

    @Test fun shortNameDropsExplanation() {
        assertEquals("陪伴模式", shortName("陪伴模式（打开后「我的」里多一个入口）"))
    }
}
