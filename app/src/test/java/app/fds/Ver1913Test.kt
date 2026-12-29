package app.fds

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1913Test {
    @Test
    fun stepsBecomePlainReports() {
        val w = AutoReport.line("code.write", buildJsonObject { put("path", "files/demo/main.py") })!!
        assertEquals("正在编写 main.py", w.second)
        assertTrue(AutoReport.line("web.search", buildJsonObject { put("query", "汇率") })!!.second.contains("汇率"))
        assertNull(AutoReport.line("screen.tap", buildJsonObject { }))
        // 写两个不同文件是两类，运行是另一类
        val a = AutoReport.line("code.write", buildJsonObject { put("path", "a.py") })!!.first
        val b = AutoReport.line("code.edit", buildJsonObject { put("path", "b.py") })!!.first
        assertTrue(a != b)
        assertEquals("run", AutoReport.line("code.exec", buildJsonObject { put("main", JsonPrimitive("a.py")) })!!.first)
    }
}
