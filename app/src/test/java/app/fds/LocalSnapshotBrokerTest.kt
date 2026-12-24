package app.fds

import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalPairingGate
import app.fds.relay.LocalSnapshotBroker
import app.fds.relay.ResourceScope
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

class LocalSnapshotBrokerTest {
    private var now = 1000L
    private val audience = "snapshot-test"
    private val grants = LocalGrantGate({ now }, audience)
    private val broker = LocalSnapshotBroker(grants)
    private fun keys() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val owner = keys()
    private val child = keys()
    private fun grant(key: KeyPair, ids: Set<String>, expiry: Long = 1300L) =
        LocalGrantGate.Grant(key.public as ECPublicKey, setOf("snapshot.read"), expiry,
            requireNotNull(ResourceScope.create(emptySet(), ids)))
    private fun sign(key: KeyPair, bytes: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(bytes)
        sign()
    }
    private fun proof(grantId: String, key: KeyPair, seq: Long, id: String,
                      offset: Int = 0, count: Int = 1): LocalGrantGate.Request {
        val r = LocalGrantGate.Request(grantId, seq, now + 30, "snapshot.read",
            LocalSnapshotBroker.arguments(id, offset, count), byteArrayOf())
        return r.copy(signature = sign(key, LocalGrantGate.signingBytes(audience, r)))
    }

    @Test fun exactResourceAndSignedRangeOnly() {
        val original = byteArrayOf(11, 22, 33, 44)
        val a = requireNotNull(broker.importLocally(original))
        val b = requireNotNull(broker.importLocally(byteArrayOf(99)))
        val g = requireNotNull(grants.approveLocally(grant(owner, setOf(a))))
        original.fill(0)
        val allowed = proof(g, owner, 1, a, 1, 2)
        val bytes = requireNotNull(broker.read(allowed))
        assertArrayEquals(byteArrayOf(22, 33), bytes)
        bytes.fill(0)
        assertNull(broker.read(allowed))
        assertNull(broker.read(proof(g, owner, 2, b)))
        assertNull(broker.read(proof(g, child, 3, a)))
        val tampered = proof(g, owner, 3, a)
        tampered.argumentBytes[71] = 2
        assertNull(broker.read(tampered))
        assertArrayEquals(byteArrayOf(11), broker.read(proof(g, owner, 3, a)))
        assertNull(broker.read(proof(g, owner, 4, a, 4)))
        assertNull(broker.read(proof(g, owner, 5, a, Int.MAX_VALUE)))
        assertNull(broker.read(proof(g, owner, 6, a, 2, 3)))
    }

    @Test fun delegationNarrowsAndRevocationCascades() {
        val a = requireNotNull(broker.importLocally(byteArrayOf(1)))
        val b = requireNotNull(broker.importLocally(byteArrayOf(2)))
        val c = requireNotNull(broker.importLocally(byteArrayOf(3)))
        val p = requireNotNull(grants.approveLocally(grant(owner, setOf(a,b))))
        assertNull(grants.approveChildLocally(p, grant(child, setOf(c))))
        val sub = requireNotNull(grants.approveChildLocally(p, grant(child, setOf(b))))
        assertNull(broker.read(proof(sub, child, 1, a)))
        assertArrayEquals(byteArrayOf(2), broker.read(proof(sub, child, 2, b)))
        assertTrue(grants.revokeLocally(p))
        assertNull(broker.read(proof(sub, child, 3, b)))
    }

    @Test fun removalExpiryAndDomainClosureFailClosed() {
        val a = requireNotNull(broker.importLocally(byteArrayOf(1)))
        val b = requireNotNull(broker.importLocally(byteArrayOf(2)))
        val g = requireNotNull(grants.approveLocally(grant(owner, setOf(a,b), now + 60)))
        assertTrue(broker.removeLocally(a))
        assertNull(broker.read(proof(g, owner, 1, a)))
        assertArrayEquals(byteArrayOf(2), broker.read(proof(g, owner, 2, b)))
        now += 60
        assertNull(broker.read(proof(g, owner, 3, b)))
        broker.close()
        assertTrue(broker.inventoryLocally().isEmpty())
        assertNull(broker.importLocally(byteArrayOf(9)))
        assertNull(broker.read(proof(g, owner, 4, b)))
    }

    @Test fun boundedInventoryAndInputs() {
        assertNull(broker.importLocally(ByteArray(0)))
        assertNull(broker.importLocally(ByteArray(262145)))
        repeat(4) { assertNotNull(broker.importLocally(ByteArray(262144))) }
        assertNull(broker.importLocally(byteArrayOf(1)))
        assertTrue(broker.removeLocally(broker.inventoryLocally().keys.first()))
        repeat(13) { assertNotNull(broker.importLocally(byteArrayOf(1))) }
        assertEquals(16, broker.inventoryLocally().size)
        assertNull(broker.importLocally(byteArrayOf(1)))
        assertNull(ResourceScope.create(emptySet(), setOf("../secret")))
        assertNull(ResourceScope.create(emptySet(), setOf("*")))
        assertNull(ResourceScope.create(emptySet(), (0..16).map { "%064x".format(it) }.toSet()))
    }

    @Test fun pairingSignatureBindsExactSnapshotScope() {
        val a = requireNotNull(broker.importLocally(byteArrayOf(1)))
        val b = requireNotNull(broker.importLocally(byteArrayOf(2)))
        val pairing = LocalPairingGate({ now }, audience, grants)
        assertNull(pairing.begin(owner.public.encoded, setOf("screen.read"), 300,
            snapshotIds = setOf(a)))
        val challenge = requireNotNull(pairing.begin(owner.public.encoded, setOf("snapshot.read"),
            300, snapshotIds = setOf(a)))
        val expanded = challenge.copy(resources = requireNotNull(ResourceScope.create(emptySet(), setOf(a,b))))
        val forged = sign(owner, LocalPairingGate.signingBytes(audience, expanded))
        assertFalse(pairing.prove(challenge.id, forged))
        val fresh = requireNotNull(pairing.begin(owner.public.encoded, setOf("snapshot.read"),
            300, snapshotIds = setOf(a)))
        assertTrue(pairing.prove(fresh.id, sign(owner, LocalPairingGate.signingBytes(audience, fresh))))
        val wrongReview = fresh.copy(resources = expanded.resources)
        assertNull(pairing.prepareReviewLocally(wrongReview, fresh.clientFingerprint))
        val next = requireNotNull(pairing.begin(owner.public.encoded, setOf("snapshot.read"),
            300, snapshotIds = setOf(a)))
        assertTrue(pairing.prove(next.id, sign(owner, LocalPairingGate.signingBytes(audience, next))))
        val ticket = requireNotNull(pairing.prepareReviewLocally(next, next.clientFingerprint))
        val g = requireNotNull(pairing.completeAfterSystemAuthenticationLocally(ticket))
        assertArrayEquals(byteArrayOf(1), broker.read(proof(g, owner, 1, a)))
        assertNull(broker.read(proof(g, owner, 2, b)))
    }
}
