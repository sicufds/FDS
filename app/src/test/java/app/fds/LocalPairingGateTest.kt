package app.fds

import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalPairingGate
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

class LocalPairingGateTest {
    private var now = 1000L
    private val audience = "test-device-A"
    private val grants = LocalGrantGate({ now }, audience)
    private val pairing = LocalPairingGate({ now }, audience, grants)
    private fun keys(curve: String = "secp256r1"): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()
    private val client = keys()
    private fun begin() = requireNotNull(pairing.begin(client.public.encoded, setOf("screen.read"), 300))
    private fun sign(c: LocalPairingGate.Challenge, key: KeyPair = client, target: String = audience): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(LocalPairingGate.signingBytes(target, c))
            sign()
        }

    // Simulates the successful OS callback only in tests.
    private fun approveForTest(c: LocalPairingGate.Challenge, fingerprint: String,
                               parent: String? = null): String? {
        val ticket = pairing.prepareReviewLocally(c, fingerprint, parent) ?: return null
        return pairing.completeAfterSystemAuthenticationLocally(ticket)
    }

    @Test fun reviewBindsExactDisplayedFieldsAndCannotBeReused() {
        val c = begin()
        assertTrue(pairing.prove(c.id, sign(c)))
        assertNull(pairing.prepareReviewLocally(c.copy(tools = setOf("screen.tap")), c.clientFingerprint))
        assertTrue(grants.listLocally().isEmpty())
        val valid = begin()
        assertTrue(pairing.prove(valid.id, sign(valid)))
        val t = requireNotNull(pairing.prepareReviewLocally(valid, valid.clientFingerprint))
        assertTrue(grants.listLocally().isEmpty())
        assertNull(pairing.completeAfterSystemAuthenticationLocally(LocalPairingGate.ReviewTicket()))
        assertNotNull(pairing.completeAfterSystemAuthenticationLocally(t))
        assertNull(pairing.completeAfterSystemAuthenticationLocally(t))
        assertEquals(1, grants.listLocally().size)
    }

    @Test fun cancelledExpiredOrStoppedReviewCannotIssueGrant() {
        fun review(): LocalPairingGate.ReviewTicket {
            val c = begin()
            assertTrue(pairing.prove(c.id, sign(c)))
            return requireNotNull(pairing.prepareReviewLocally(c, c.clientFingerprint))
        }
        val cancelled = review()
        pairing.cancelReviewLocally(cancelled)
        assertNull(pairing.completeAfterSystemAuthenticationLocally(cancelled))
        val expired = review()
        now += 60
        assertNull(pairing.completeAfterSystemAuthenticationLocally(expired))
        val stopped = review()
        pairing.cancelAllLocally()
        assertNull(pairing.completeAfterSystemAuthenticationLocally(stopped))
        val closed = review()
        pairing.closeLocally()
        assertNull(pairing.completeAfterSystemAuthenticationLocally(closed))
        assertTrue(grants.listLocally().isEmpty())
    }

    @Test fun noGrantWithoutProofAndLocalApproval() {
        val c = begin()
        assertNull(approveForTest(c, c.clientFingerprint))
        assertFalse(pairing.prove(c.id, sign(c)))
        val valid = begin()
        assertTrue(pairing.prove(valid.id, sign(valid)))
        assertFalse(pairing.prove(valid.id, sign(valid)))
        val id = requireNotNull(approveForTest(valid, valid.clientFingerprint))
        assertNull(approveForTest(valid, valid.clientFingerprint))
        val r = LocalGrantGate.Request(id, 1, now + 30, "screen.read", byteArrayOf(1), byteArrayOf())
        val proof = Signature.getInstance("SHA256withECDSA").run {
            initSign(client.private)
            update(LocalGrantGate.signingBytes(audience, r))
            sign()
        }
        assertArrayEquals(r.argumentBytes, grants.verifyAndConsume(r.copy(signature = proof)))
    }

    @Test fun wrongKeyAudienceToolsAndChallengeFail() {
        val c = begin()
        assertFalse(pairing.prove(c.id, sign(c, key = keys())))
        assertFalse(pairing.prove(c.id, sign(c, target = "other-device")))
        assertFalse(pairing.prove(c.id, sign(c.copy(tools = setOf("screen.tap")))))
        assertFalse(pairing.prove(c.id, sign(c.copy(grantExpiresAt = c.grantExpiresAt + 1))))
        assertFalse(pairing.prove(c.id, sign(begin())))
        assertTrue(pairing.prove(c.id, sign(c)))
    }

    @Test fun substitutedFingerprintConsumesChallenge() {
        val c = begin()
        assertTrue(pairing.prove(c.id, sign(c)))
        assertNull(approveForTest(c, "wrong-fingerprint"))
        assertNull(approveForTest(c, c.clientFingerprint))
    }

    @Test fun expiryDenialAndProcessRestart() {
        val c = begin()
        assertTrue(pairing.prove(c.id, sign(c)))
        now += 121
        assertNull(approveForTest(c, c.clientFingerprint))
        val d = begin()
        assertTrue(pairing.denyLocally(d.id))
        assertFalse(pairing.prove(d.id, sign(d)))
        val e = begin()
        val restarted = LocalPairingGate({ now }, audience, grants)
        assertFalse(restarted.prove(e.id, sign(e)))
    }

    @Test fun signedResourceScopeCannotBeExpandedAndRevocationClosesIt() {
        val pkg = "com.example.allowed"
        val other = "com.example.other"
        val c = requireNotNull(pairing.begin(client.public.encoded, setOf("screen.read"), 300, setOf(pkg)))
        val expanded = requireNotNull(app.fds.relay.ResourceScope.create(setOf(pkg, other)))
        assertFalse(pairing.prove(c.id, sign(c.copy(resources = expanded))))
        assertTrue(pairing.prove(c.id, sign(c)))
        val id = requireNotNull(approveForTest(c, c.clientFingerprint))
        assertTrue(grants.allowsScreen(id, now + 30, pkg))
        assertFalse(grants.allowsScreen(id, now + 30, other))
        assertTrue(grants.revokeLocally(id))
        assertFalse(grants.allowsScreen(id, now + 30, pkg))
    }

    @Test fun childPairingBindsParentAndCannotBecomeRoot() {
        val root = begin()
        assertTrue(pairing.prove(root.id, sign(root)))
        val parent = requireNotNull(approveForTest(root, root.clientFingerprint))
        fun child() = requireNotNull(pairing.begin(client.public.encoded, setOf("screen.read"), 60,
            parentGrantId = parent))
        val c = child()
        assertFalse(pairing.prove(c.id, sign(c.copy(parentGrantId = null))))
        assertTrue(pairing.prove(c.id, sign(c)))
        assertNull(approveForTest(c, c.clientFingerprint))
        val second = child()
        assertTrue(pairing.prove(second.id, sign(second)))
        val id = requireNotNull(approveForTest(second, second.clientFingerprint, parent))
        assertTrue(grants.isLive(id, "screen.read", now + 30))
        val pending = child()
        assertTrue(pairing.prove(pending.id, sign(pending)))
        assertTrue(grants.revokeLocally(parent))
        assertFalse(grants.isLive(id, "screen.read", now + 30))
        assertNull(approveForTest(pending, pending.clientFingerprint, parent))
    }

    @Test fun inputAndCapacityLimits() {
        assertNull(pairing.begin(byteArrayOf(1), setOf("screen.read"), 300))
        assertNull(pairing.begin(keys("secp384r1").public.encoded, setOf("screen.read"), 300))
        assertNull(pairing.begin(client.public.encoded, setOf("*"), 300))
        assertNull(pairing.begin(client.public.encoded, emptySet(), 300))
        assertNull(pairing.begin(client.public.encoded, setOf("screen.read"), 86401))
        repeat(16) { begin() }
        assertNull(pairing.begin(client.public.encoded, setOf("screen.read"), 300))
        now += 121
        assertNotNull(pairing.begin(client.public.encoded, setOf("screen.read"), 300))
    }
}
