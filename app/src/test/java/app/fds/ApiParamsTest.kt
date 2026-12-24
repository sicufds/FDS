package app.fds

import app.fds.core.ai.ApiParams
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiParamsTest {
    private val body = buildJsonObject {
        put("model", "deepseek-chat")
        put("messages", buildJsonArray { })
        put("stream", false)
    }

    @Test fun defaultsLeaveBodyUnchanged() {
        assertEquals(body, ApiParams.apply(body, ApiParams.P()))
    }

    @Test fun userParamsApplyButCannotTouchReservedFields() {
        val p = ApiParams.parse("my-model", "0.3", "0.9", "2048", "{\"seed\":7,\"messages\":[],\"stream\":true}")
        val out = ApiParams.apply(body, p)
        assertEquals(JsonPrimitive("my-model"), out["model"])
        assertEquals(JsonPrimitive(0.3), out["temperature"])
        assertEquals(JsonPrimitive(0.9), out["top_p"])
        assertEquals(JsonPrimitive(2048), out["max_tokens"])
        assertEquals(JsonPrimitive(7), out["seed"])
        assertEquals(body["messages"], out["messages"])
        assertEquals(JsonPrimitive(false), out["stream"])
    }

    @Test fun badInputMeansDefault() {
        val p = ApiParams.parse(" ", "9", "0", "abc", "not json")
        assertNull(p.model); assertNull(p.temperature); assertNull(p.topP); assertNull(p.maxTokens); assertNull(p.extra)
    }

    @Test fun extraIsWhitelistOnly() {
        val p = ApiParams.parse("", "", "", "", "{\"seed\":1,\"temperature\":2,\"store\":true,\"user\":\"x\",\"tools\":[]}")
        val out = ApiParams.apply(body, p)
        assertEquals(JsonPrimitive(1), out["seed"])
        assertNull(out["temperature"]); assertNull(out["store"]); assertNull(out["user"]); assertNull(out["tools"])
        val probs = ApiParams.problems("", "", "", "{\"store\":true,\"seed\":1}", false)
        assertEquals(1, probs.size)
        assert(probs[0].contains("store"))
        assertEquals(emptyList<String>(), ApiParams.problems("0.5", "1", "100", "{\"seed\":1}", false))
        assertEquals(1, ApiParams.problems("", "", "", "{\"seed\":1}", true).size)
    }

    @Test fun snapshotsAreIndependent() {
        val a = ApiParams.parse("m-a", "0.1", "", "", "")
        val b = ApiParams.parse("m-b", "0.9", "", "", "")
        assertEquals(JsonPrimitive("m-a"), ApiParams.apply(body, a)["model"])
        assertEquals(JsonPrimitive("m-b"), ApiParams.apply(body, b)["model"])
    }

    @Test fun valuesAreTypeAndRangeChecked() {
        assertEquals(1, ApiParams.problems("", "", "", "{\"n\":5}", false).size)
        assertEquals(1, ApiParams.problems("", "", "", "{\"seed\":\"x\",\"top_k\":5}", false).size)
        assertEquals(1, ApiParams.problems("", "", "", "{\"presence_penalty\":9}", false).size)
        val out = ApiParams.apply(body, ApiParams.parse("", "", "", "", "{\"seed\":1.5,\"top_k\":40,\"stop\":[\"END\"]}"))
        assertNull(out["seed"])
        assertEquals(JsonPrimitive(40), out["top_k"])
        assert(out["stop"] != null)
    }
}
