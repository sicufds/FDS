package app.fds

import app.fds.relay.LocalOAuthGate
import app.fds.relay.LocalOAuthForm
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class LocalOAuthGateTest {
    private var now = 1000L
    private val resource = "https://relay.example/mcp-v2/device-a"
    private val redirect = "https://client.example/callback"
    private val verifier = "a".repeat(64)
    private val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    private val gate = LocalOAuthGate(resource, mapOf("client-a" to redirect, "client-b" to redirect)) { now }
    private fun request(client: String = "client-a") = LocalOAuthGate.Request(client, redirect,
        resource, LocalOAuthGate.PROBE_SCOPE, challenge, "S256", "state-for-test-1234")
    // Simulates OS success in tests; no actual authentication is bypassed by UI.
    private fun approveForTest(review: LocalOAuthGate.Review): LocalOAuthGate.Authorization? {
        val ticket = gate.prepareReviewLocally(review) ?: return null
        return gate.completeAfterSystemAuthenticationLocally(ticket)
    }
    private fun authorize(client: String = "client-a") = requireNotNull(approveForTest(
        requireNotNull(gate.begin(request(client)))))
    private fun exchange(code: String, client: String = "client-a", v: String = verifier) =
        gate.exchange(code, client, redirect, resource, v)

    @Test fun deliveryRequiresOriginalCapabilityAndMatchingReview() {
        val a = requireNotNull(gate.beginForDelivery(request()))
        val b = requireNotNull(gate.beginForDelivery(request("client-b")))
        val review = gate.reviewsLocally().single { it.request.clientId == "client-a" }
        assertNull(gate.takeAuthorization(a))
        val t = requireNotNull(gate.prepareReviewLocally(review))
        assertFalse(gate.approveForDeliveryLocally(LocalOAuthGate.ReviewTicket()))
        assertTrue(gate.approveForDeliveryLocally(t))
        assertFalse(gate.approveForDeliveryLocally(t))
        assertNull(gate.takeAuthorization(LocalOAuthGate.DeliveryTicket()))
        assertNull(gate.takeAuthorization(b))
        assertEquals(1, gate.reviewsLocally().size)
        val auth = requireNotNull(gate.takeAuthorization(a))
        assertNull(gate.takeAuthorization(a))
        assertEquals(redirect, auth.redirectUri)
        assertEquals(review.request.state, auth.state)
        assertNotNull(exchange(auth.code))
    }

    @Test fun undeliveredApprovalDiesOnRevocationExpiryAndClose() {
        fun ready(): LocalOAuthGate.DeliveryTicket {
            val delivery = requireNotNull(gate.beginForDelivery(request()))
            val review = gate.reviewsLocally().single()
            val ticket = requireNotNull(gate.prepareReviewLocally(review))
            assertTrue(gate.approveForDeliveryLocally(ticket))
            return delivery
        }
        val expired = ready()
        now += 60_000
        assertNull(gate.takeAuthorization(expired))
        val cancelled = ready()
        gate.cancelPendingLocally()
        assertNull(gate.takeAuthorization(cancelled))
        val revoked = ready()
        assertTrue(gate.revokeClientLocally("client-a"))
        assertNull(gate.takeAuthorization(revoked))
        val other = requireNotNull(gate.beginForDelivery(request("client-b")))
        assertTrue(gate.approveForDeliveryLocally(requireNotNull(
            gate.prepareReviewLocally(gate.reviewsLocally().single()))))
        gate.close()
        assertNull(gate.takeAuthorization(other))
    }

    @Test fun onlyMatchingSingleUseReviewCompletes() {
        val a = requireNotNull(gate.begin(request()))
        val b = requireNotNull(gate.begin(request("client-b")))
        val ticket = requireNotNull(gate.prepareReviewLocally(a))
        assertNull(gate.prepareReviewLocally(b))
        assertNull(gate.completeAfterSystemAuthenticationLocally(LocalOAuthGate.ReviewTicket()))
        assertNotNull(gate.completeAfterSystemAuthenticationLocally(ticket))
        assertNull(gate.completeAfterSystemAuthenticationLocally(ticket))
        assertNotNull(approveForTest(b))
    }

    @Test fun cancellationExpiryAndRevocationInvalidateReviews() {
        fun review() = requireNotNull(gate.prepareReviewLocally(requireNotNull(gate.begin(request()))))
        val cancelled = review()
        gate.cancelReviewLocally(cancelled)
        assertNull(gate.completeAfterSystemAuthenticationLocally(cancelled))
        val expired = review()
        now += 60_000
        assertNull(gate.completeAfterSystemAuthenticationLocally(expired))
        val all = review()
        gate.cancelPendingLocally()
        assertNull(gate.completeAfterSystemAuthenticationLocally(all))
        val revoked = review()
        assertTrue(gate.revokeClientLocally("client-a"))
        assertNull(gate.completeAfterSystemAuthenticationLocally(revoked))
        val other = requireNotNull(gate.prepareReviewLocally(requireNotNull(gate.begin(request("client-b")))))
        gate.close()
        assertNull(gate.completeAfterSystemAuthenticationLocally(other))
    }

    @Test fun strictFormRejectsAmbiguousAndMalformedFields() {
        val auth = "response_type=code&client_id=client-a&redirect_uri=https%3A%2F%2Fclient.example%2Fcallback" +
            "&resource=https%3A%2F%2Frelay.example%2Fmcp-v2%2Fdevice-a&scope=fds%3Aprobe" +
            "&code_challenge=$challenge&code_challenge_method=S256&state=state-for-test-1234"
        fun begin(value: String) = LocalOAuthForm.begin(gate, value.toByteArray(Charsets.UTF_8))
        assertNull(begin(auth + "&client_id=client-b"))
        assertNull(begin(auth.replace("state=state-for-test-1234", "client%5Fid=client-b")))
        assertNull(begin(auth.replace("state=state-for-test-1234", "state=%C0%AF")))
        assertNull(begin(auth.replace("state=state-for-test-1234", "state=%00")))
        assertNull(begin(auth.replace("state=state-for-test-1234", "state=%GG")))
        assertNull(begin(auth.replace("state=state-for-test-1234", "state=%")))
        assertNull(begin(auth.replace("response_type=code", "response_type=token")))
        assertNull(begin(auth.replace("scope=fds%3Aprobe", "scope=fds%253Aprobe")))
        assertNull(begin(auth + "a".repeat(17000)))
        val review = requireNotNull(begin(auth))
        val code = requireNotNull(approveForTest(review)).code
        val form = "grant_type=authorization_code&code=$code&client_id=client-a" +
            "&redirect_uri=https%3A%2F%2Fclient.example%2Fcallback" +
            "&resource=https%3A%2F%2Frelay.example%2Fmcp-v2%2Fdevice-a&code_verifier=$verifier"
        assertNull(LocalOAuthForm.exchange(gate, (form + "&code=$code").toByteArray()))
        assertNotNull(LocalOAuthForm.exchange(gate, form.toByteArray()))
        assertNull(LocalOAuthForm.exchange(gate, form.toByteArray()))
    }

    @Test fun exactClientRedirectResourceScopeAndPkceRequired() {
        val r = request()
        assertNull(gate.begin(r.copy(clientId = "unknown")))
        assertNull(gate.begin(r.copy(redirectUri = "$redirect/")))
        assertNull(gate.begin(r.copy(resource = resource + "x")))
        assertNull(gate.begin(r.copy(scope = "fds:invoke")))
        assertNull(gate.begin(r.copy(method = "plain")))
        assertNull(gate.begin(r.copy(codeChallenge = "short")))
        assertNull(gate.begin(r.copy(state = "")))
        assertNotNull(gate.begin(r))
    }

    @Test fun onlyExactLocallyReviewedRequestProducesCode() {
        val review = requireNotNull(gate.begin(request()))
        assertNull(approveForTest(review.copy(request = review.request.copy(clientId = "client-b"))))
        assertNull(approveForTest(review))
        val valid = requireNotNull(gate.begin(request()))
        val auth = requireNotNull(approveForTest(valid))
        assertEquals(redirect, auth.redirectUri)
        assertEquals(valid.request.state, auth.state)
        assertNull(approveForTest(valid))
    }

    @Test fun codeIsSingleUseAndWrongBindingsBurnCode() {
        val wrongVerifier = authorize().code
        assertNull(exchange(wrongVerifier, v = "b".repeat(64)))
        assertNull(exchange(wrongVerifier))
        val wrongClient = authorize().code
        assertNull(exchange(wrongClient, "client-b"))
        assertNull(exchange(wrongClient))
        assertNull(gate.exchange(authorize().code, "client-a", "$redirect/", resource, verifier))
        assertNull(gate.exchange(authorize().code, "client-a", redirect, resource + "x", verifier))
        val code = authorize().code
        val token = requireNotNull(exchange(code))
        assertEquals(60L, token.expiresIn)
        assertEquals(LocalOAuthGate.PROBE_SCOPE, token.scope)
        assertNull(exchange(code))
        assertTrue(gate.permitsProbe(token.accessToken, resource))
        assertFalse(gate.permitsProbe(token.accessToken, resource + "x"))
    }

    @Test fun expiryAndClockRollbackFailClosed() {
        val code = authorize().code
        now += 60_000
        assertNull(exchange(code))
        val token = requireNotNull(exchange(authorize().code)).accessToken
        now += 60_000
        assertFalse(gate.permitsProbe(token, resource))
        val active = requireNotNull(exchange(authorize().code)).accessToken
        now--
        assertFalse(gate.permitsProbe(active, resource))
        now += 1000
        assertNull(gate.begin(request()))
    }

    @Test fun revokeClientInvalidatesAllStagesWithoutRevokingOthers() {
        val pending = requireNotNull(gate.begin(request()))
        val code = authorize().code
        val a = requireNotNull(exchange(authorize().code)).accessToken
        val b = requireNotNull(exchange(authorize("client-b").code, "client-b")).accessToken
        assertTrue(gate.revokeClientLocally("client-a"))
        assertNull(approveForTest(pending))
        assertNull(exchange(code))
        assertFalse(gate.permitsProbe(a, resource))
        assertNull(gate.begin(request()))
        assertTrue(gate.permitsProbe(b, resource))
        gate.close()
        assertFalse(gate.permitsProbe(b, resource))
        assertNull(gate.begin(request("client-b")))
    }

    @Test fun concurrentRedemptionSucceedsOnce() {
        val code = authorize().code
        val start = CountDownLatch(1)
        val count = AtomicInteger()
        val threads = List(12) {
            Thread { start.await(); if (exchange(code) != null) count.incrementAndGet() }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, count.get())
    }

    @Test fun defaultStringRepresentationsDoNotLeakCredentials() {
        val review = requireNotNull(gate.begin(request()))
        assertFalse(review.toString().contains(review.id))
        assertFalse(review.request.toString().contains(challenge))
        val auth = requireNotNull(approveForTest(review))
        assertFalse(auth.toString().contains(auth.code))
        assertFalse(auth.toString().contains(auth.state))
        val token = requireNotNull(exchange(auth.code))
        assertFalse(token.toString().contains(token.accessToken))
    }

    @Test fun capacityAndInvalidRegistrationAreRejected() {
        repeat(16) { assertNotNull(gate.begin(request())) }
        assertNull(gate.begin(request()))
        assertTrue(runCatching { LocalOAuthGate("http://relay.example", mapOf("a" to redirect)) { now } }.isFailure)
        assertTrue(runCatching { LocalOAuthGate(resource, mapOf("a" to "$redirect#fragment")) { now } }.isFailure)
        assertTrue(runCatching { LocalOAuthGate(resource, mapOf("a" to "https://user@client.example/cb")) { now } }.isFailure)
    }
}
