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

class PythonDigestScopeTest {
    private val audience = "purpose-test"
    private val gate = LocalGrantGate({ 1000L }, audience)
    private val broker = LocalSnapshotBroker(gate)
    private val a = requireNotNull(broker.importLocally(byteArrayOf(1,2)))
    private val b = requireNotNull(broker.importLocally(byteArrayOf(3,4)))
    private val read = LocalSnapshotBroker.TOOL
    private val digest = LocalSnapshotBroker.PYTHON_DIGEST_TOOL
    private fun keys() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val root = keys()
    private val child = keys()
    private fun grant(key: KeyPair, tools: Set<String>, reads: Set<String>, digests: Set<String>) =
        LocalGrantGate.Grant(key.public as ECPublicKey, tools, 1300,
            requireNotNull(ResourceScope.create(emptySet(), reads, digests)))
    private fun sign(key: KeyPair, bytes: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(bytes)
        sign()
    }
    private fun proof(id: String, key: KeyPair, tool: String, target: String, seq: Long): LocalGrantGate.Request {
        val p = LocalGrantGate.Request(id, seq, 1030, tool,
            LocalSnapshotBroker.arguments(target, 0, 1), byteArrayOf())
        return p.copy(signature = sign(key, LocalGrantGate.signingBytes(audience, p)))
    }

    @Test fun purposeScopesAreIndependentEvenWithBothToolsGranted() {
        val id = requireNotNull(gate.approveLocally(grant(root, setOf(read,digest), setOf(a), setOf(b))))
        val plain = proof(id, root, read, a, 1)
        assertNull(broker.readForPythonDigest(plain))
        assertFalse(broker.pythonDigestDeliveryAllowed(plain))
        assertArrayEquals(byteArrayOf(1), broker.read(plain))
        val compute = proof(id, root, digest, b, 2)
        assertNull(broker.read(compute))
        assertFalse(broker.deliveryAllowed(compute))
        assertArrayEquals(byteArrayOf(3), broker.readForPythonDigest(compute))
        assertNull(broker.readForPythonDigest(compute))
        assertNull(broker.readForPythonDigest(proof(id, root, digest, a, 3)))
        assertNull(broker.read(proof(id, root, read, b, 4)))
        val changed = proof(id, root, read, a, 5).copy(tool = digest)
        assertNull(broker.readForPythonDigest(changed))
    }

    @Test fun delegationCannotSwapOrExpandResourcePurposes() {
        val id = requireNotNull(gate.approveLocally(grant(root, setOf(read,digest), setOf(a), setOf(b))))
        assertNull(gate.approveChildLocally(id, grant(child, setOf(read,digest), setOf(b), setOf(a))))
        assertNull(gate.approveChildLocally(id, grant(child, setOf(digest), emptySet(), setOf(a,b))))
        val sub = requireNotNull(gate.approveChildLocally(id, grant(child, setOf(digest), emptySet(), setOf(b))))
        val p = proof(sub, child, digest, b, 1)
        assertTrue(broker.pythonDigestDeliveryAllowed(p))
        assertArrayEquals(byteArrayOf(3), broker.readForPythonDigest(p))
        assertTrue(gate.revokeLocally(id))
        assertFalse(broker.pythonDigestDeliveryAllowed(p))
        assertNull(broker.readForPythonDigest(proof(sub, child, digest, b, 2)))
    }

    @Test fun resourcePurposesMustHaveCorrespondingToolAndSignedReview() {
        assertNull(gate.approveLocally(grant(root, setOf(read), emptySet(), setOf(b))))
        assertNull(gate.approveLocally(grant(root, setOf(digest), setOf(a), emptySet())))
        val pairing = LocalPairingGate({ 1000L }, audience, gate)
        assertNull(pairing.begin(root.public.encoded, setOf(read), 300, pythonDigestIds = setOf(b)))
        val c = requireNotNull(pairing.begin(root.public.encoded, setOf(read,digest), 300,
            snapshotIds = setOf(a), pythonDigestIds = setOf(b)))
        val changed = c.copy(resources = requireNotNull(ResourceScope.create(emptySet(), setOf(b), setOf(a))))
        assertFalse(pairing.prove(c.id, sign(root, LocalPairingGate.signingBytes(audience, changed))))
        val fresh = requireNotNull(pairing.begin(root.public.encoded, setOf(read,digest), 300,
            snapshotIds = setOf(a), pythonDigestIds = setOf(b)))
        assertTrue(pairing.prove(fresh.id, sign(root, LocalPairingGate.signingBytes(audience, fresh))))
        val ticket = requireNotNull(pairing.prepareReviewLocally(fresh, fresh.clientFingerprint))
        val id = requireNotNull(pairing.completeAfterSystemAuthenticationLocally(ticket))
        assertTrue(gate.allowsSnapshot(id, 1030, a))
        assertFalse(gate.allowsSnapshot(id, 1030, b))
        assertTrue(gate.allowsPythonDigest(id, 1030, b))
        assertFalse(gate.allowsPythonDigest(id, 1030, a))
    }
}
