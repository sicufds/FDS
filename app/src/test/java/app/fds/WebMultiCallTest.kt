package app.fds

import app.fds.webai.WebBrainBackend
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class WebMultiCallTest {
    private val names = setOf("file_write", "code_exec")

    @Test fun severalCallsInOneTurn() {
        val t = "先把三个文件写好：\n```\n" +
            "<tool_call>{\"name\":\"file.write\",\"arguments\":{\"path\":\"files/a.txt\",\"content\":\"a\"}}</tool_call>\n" +
            "<tool_call>{\"name\":\"file.write\",\"arguments\":{\"path\":\"files/b.txt\",\"content\":\"b\"}}</tool_call>\n" +
            "<tool_call>{\"name\":\"code.exec\",\"arguments\":{\"code\":\"for i in range(2):\\n    print(i)\"}}</tool_call>\n```"
        val calls = WebBrainBackend.parseTagged(t, names)
        assertEquals(listOf("file_write", "file_write", "code_exec"), calls.map { it.first })
        // 代码里的缩进原样保留
        assertEquals("for i in range(2):\n    print(i)", (calls[2].second["code"] as JsonPrimitive).content)
    }

    @Test fun atMostFive() {
        val one = "<tool_call>{\"name\":\"file.write\",\"arguments\":{}}</tool_call>"
        assertEquals(5, WebBrainBackend.parseTagged(one.repeat(8), names).size)
    }
}
