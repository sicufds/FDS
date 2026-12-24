package app.fds

import app.fds.relay.RelayV3
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RelayV3Test {
    // 下面两个期望值是用 Relay 的 v3.mjs（Node 22 WebCrypto）算出来的，保证两边一致
    private val spki = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUKSzWfG_ffNQ4w79Z9JsUEsXalVem8aR_YG6189lZc7GUuiQ3Hw2aOuI6Xgs8uZ-cHfY91_1ZwM6oNf3J_cfnQ"

    @Test fun deviceIdAndHelloMatchRelay() {
        assertEquals("Y7a05fOYydpE-e87yrnLMCxEdaC3Z_Er", RelayV3.deviceId(Base64.getUrlDecoder().decode(spki)))
        assertEquals("RkRTLVJFTEFZLXYzCklECmh0dHBzOi8vbwpO",
            Base64.getUrlEncoder().withoutPadding().encodeToString(RelayV3.helloInput("ID", "https://o", "N")))
    }

    @Test fun phoneUrlOnlyForPlainHttpsOrigin() {
        val id = "Y7a05fOYydpE-e87yrnLMCxEdaC3Z_Er"
        assertEquals("wss://relay.example/phone-v3/$id", RelayV3.phoneUrl("https://relay.example", id))
        assertNull(RelayV3.phoneUrl("http://relay.example", id))
        assertNull(RelayV3.phoneUrl("https://relay.example/x", id))
        assertNull(RelayV3.phoneUrl("https://u@relay.example", id))
        assertNull(RelayV3.phoneUrl("https://relay.example", "short"))
    }

    @Test fun onlySignChallengesForThisDeviceAndOrigin() {
        val id = "Y7a05fOYydpE-e87yrnLMCxEdaC3Z_Er"
        val n = "a".repeat(43)
        val ok = JSONObject().put("type", "challenge").put("device", id).put("origin", "https://r").put("nonce", n)
        assertTrue(RelayV3.challengeOk(ok, id, "https://r"))
        assertFalse(RelayV3.challengeOk(JSONObject(ok.toString()).put("origin", "https://evil"), id, "https://r"))
        assertFalse(RelayV3.challengeOk(JSONObject(ok.toString()).put("device", "x".repeat(32)), id, "https://r"))
        assertFalse(RelayV3.challengeOk(JSONObject(ok.toString()).put("nonce", "short"), id, "https://r"))
    }

    @Test fun repliesCarryRequestIdAndGen() {
        val r = RelayV3.reply("r1", 3, JSONObject().put("ok", true).put("type", "spoof"))
        assertEquals("reply", r.getString("type")); assertEquals("r1", r.getString("requestId")); assertEquals(3, r.getInt("gen"))
        assertEquals(3, RelayV3.result("c1", 3, app.fds.relay.RelayReply(true, "x")).getInt("gen"))
        val pic = RelayV3.result("c1", 3, app.fds.relay.RelayReply(true, "x", "QUJD", "image/png"))
        assertEquals("QUJD", pic.getString("image")); assertEquals("image/png", pic.getString("mime"))
        assertFalse("failed calls never carry a picture", RelayV3.result("c1", 3, app.fds.relay.RelayReply(false, "x", "QUJD", "image/png")).has("image"))
        assertFalse("only plain pictures", RelayV3.result("c1", 3, app.fds.relay.RelayReply(true, "x", "QUJD", "image/svg+xml")).has("image"))
    }
}
