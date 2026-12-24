package app.fds

import app.fds.relay.LocalOAuthGate
import app.fds.relay.LocalOAuthHttpAdapter
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalOAuthHttpAdapterTest {
    private var now = 1000L
    private val resource = "https://relay.example/mcp-v2/test"
    private val redirect = "https://client.example/callback"
    private val verifier = "a".repeat(64)
    private val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    private val gate = LocalOAuthGate(resource, mapOf("test-client" to redirect)) { now }
    private val http = LocalOAuthHttpAdapter(gate)
    private val formType = listOf("application/x-www-form-urlencoded")
    private val state = "test-state+&=%#-1234567"
    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun form(vararg fields: Pair<String, String>) = fields.joinToString("&") {
        encode(it.first) + "=" + encode(it.second)
    }.toByteArray(Charsets.US_ASCII)
    private fun query() = form("response_type" to "code", "client_id" to "test-client",
        "redirect_uri" to redirect, "resource" to resource, "scope" to "fds:probe",
        "code_challenge" to challenge, "code_challenge_method" to "S256", "state" to state)
    private fun begin() = requireNotNull(http.beginAuthorization("GET", query(), false))
    private fun approve() {
        val review = gate.reviewsLocally().single()
        assertTrue(gate.approveForDeliveryLocally(requireNotNull(gate.prepareReviewLocally(review))))
    }
    private fun code(): String {
        val p = begin()
        approve()
        val r = requireNotNull(http.completeAuthorization(p))
        return URI(r.headers.getValue("Location")).rawQuery.substringAfter("code=").substringBefore("&")
    }
    private fun tokenForm(code: String) = form("grant_type" to "authorization_code",
        "code" to code, "client_id" to "test-client", "redirect_uri" to redirect,
        "resource" to resource, "code_verifier" to verifier)

    @Test fun authorizationNeedsReviewAndReturnsExactEncodedCallbackOnce() {
        assertNull(http.beginAuthorization("POST", query(), false))
        assertNull(http.beginAuthorization("GET", query(), true))
        val p = begin()
        assertNull(http.completeAuthorization(p))
        assertNull(LocalOAuthHttpAdapter(gate).completeAuthorization(p))
        approve()
        val r = requireNotNull(http.completeAuthorization(p))
        assertEquals(303, r.status)
        assertEquals("no-store", r.headers["Cache-Control"])
        assertEquals("no-referrer", r.headers["Referrer-Policy"])
        val uri = URI(r.headers.getValue("Location"))
        assertEquals("client.example", uri.host)
        assertEquals("/callback", uri.path)
        assertNull(uri.fragment)
        val params = uri.rawQuery.split("&").associate {
            val (k, v) = it.split("=", limit = 2)
            k to URLDecoder.decode(v, "UTF-8")
        }
        assertEquals(setOf("code", "state"), params.keys)
        assertEquals(state, params["state"])
        assertFalse(r.toString().contains(params.getValue("code")))
        assertNull(http.completeAuthorization(p))
    }

    @Test fun cancelledOrExpiredRequestCannotDeliver() {
        val p = begin()
        approve()
        assertTrue(http.cancelAuthorization(p))
        assertNull(http.completeAuthorization(p))
        val second = begin()
        approve()
        now += 60_000
        assertNull(http.completeAuthorization(second))
    }

    @Test fun tokenRequiresPostSingleContentTypeAndNoQuery() {
        val c = code()
        val f = tokenForm(c)
        assertEquals(405, http.token("GET", formType, false, f).status)
        assertEquals(400, http.token("POST", formType, true, f).status)
        assertEquals(415, http.token("POST", formType + formType, false, f).status)
        assertEquals(415, http.token("POST", listOf("application/json"), false, f).status)
        val r = http.token("POST", formType, false, f)
        assertEquals(200, r.status)
        assertEquals("no-store", r.headers["Cache-Control"])
        val json = JSONObject(r.body)
        assertEquals("Bearer", json.getString("token_type"))
        assertEquals(60, json.getInt("expires_in"))
        assertEquals("fds:probe", json.getString("scope"))
        val t = json.getString("access_token")
        assertFalse(r.toString().contains(t))
        assertEquals(400, http.token("POST", formType, false, f).status)
    }

    @Test fun onlyFixedProbeIsAvailableAndRevocationClosesIt() {
        val r = http.token("POST", formType, false, tokenForm(code()))
        val t = JSONObject(r.body).getString("access_token")
        val bearer = listOf("Bearer $t")
        assertEquals(401, http.probe("GET", emptyList(), resource, false, false).status)
        assertEquals(401, http.probe("GET", bearer + bearer, resource, false, false).status)
        assertEquals(401, http.probe("GET", bearer, resource + "/other", false, false).status)
        assertEquals(405, http.probe("POST", bearer, resource, false, false).status)
        assertEquals(400, http.probe("GET", bearer, resource, true, false).status)
        assertEquals(400, http.probe("GET", bearer, resource, false, true).status)
        val success = http.probe("GET", bearer, resource, false, false)
        assertEquals(200, success.status)
        assertEquals("fds:probe", JSONObject(success.body).getString("scope"))
        assertTrue(gate.revokeClientLocally("test-client"))
        assertEquals(401, http.probe("GET", bearer, resource, false, false).status)
    }
}
