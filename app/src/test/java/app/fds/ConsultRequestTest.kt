package app.fds

import org.junit.Test
import org.junit.Assert.*
import kotlinx.serialization.json.*

class ConsultRequestTest {
    private val request = ConsultRequest("a","m.gguf","api","只问这句话")
    @Test fun onlyReviewedQuestion() {
        request.checkBeforeSend("a","m.gguf","api",false)
        val message = request.messages().single().jsonObject
        assertEquals(setOf("role","content"),message.keys)
        assertEquals("user",message.getValue("role").jsonPrimitive.content)
        assertEquals("只问这句话",message.getValue("content").jsonPrimitive.content)
    }
    @Test fun rejectsChangedScope() {
        assertTrue(runCatching { request.checkBeforeSend("b","m.gguf","api",false) }.isFailure)
        assertTrue(runCatching { request.checkBeforeSend("a",null,"api",false) }.isFailure)
        assertTrue(runCatching { request.checkBeforeSend("a","m.gguf","web",false) }.isFailure)
        assertTrue(runCatching { request.checkBeforeSend("a","m.gguf","api",true) }.isFailure)
    }
    @Test fun rejectsBlankAndUnreviewedOverflow() {
        for (text in listOf(" ", "a".repeat(601)))
            assertTrue(runCatching { ConsultRequest("a","m","web",text) }.isFailure)
    }
}