package app.fds

import app.fds.relay.LocalGrantGate
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

class LocalGrantGateTest {
    private var now = 1000L
    private val audience = "fds-test-device-A"
    private val gate = LocalGrantGate({ now }, audience)
    private fun keys(curve: String = "secp256r1"): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()
    private val client = keys()
    private fun approve(g: LocalGrantGate = gate): String = requireNotNull(g.approveLocally(
        LocalGrantGate.Grant(client.public as ECPublicKey, setOf("screen.read"), now + 300)))
    private fun sign(id: String, seq: Long = 1, tool: String = "screen.read",
        args: String = "{}", expiry: Long = now + 30, key: KeyPair = client,
        target: String = audience): LocalGrantGate.Request {
        val req = LocalGrantGate.Request(id, seq, expiry, tool, args.toByteArray(), byteArrayOf())
        return req.copy(signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(LocalGrantGate.signingBytes(target, req))
            sign()
        })
    }

    @Test fun validProofAndReplay() {
        val id = approve()
        val r = sign(id)
        assertArrayEquals(r.argumentBytes, gate.verifyAndConsume(r))
        assertNull(gate.verifyAndConsume(r))
        assertNotNull(gate.verifyAndConsume(sign(id, 2)))
    }

    @Test fun forgedKeyAndModifiedArgumentsCannotConsumeSequence() {
        val id = approve()
        assertNull(gate.verifyAndConsume(sign(id, key = keys())))
        val valid = sign(id)
        assertNull(gate.verifyAndConsume(valid.copy(argumentBytes = "changed".toByteArray())))
        assertNull(gate.verifyAndConsume(valid.copy(sequence = 2)))
        assertNull(gate.verifyAndConsume(valid.copy(expiresAt = now + 31)))
        assertNotNull(gate.verifyAndConsume(valid))
    }

    @Test fun wrongAudienceAndToolDenied() {
        val id = approve()
        assertNull(gate.verifyAndConsume(sign(id, target = "fds-test-device-B")))
        assertNull(gate.verifyAndConsume(sign(id, tool = "screen.tap")))
        assertNull(gate.verifyAndConsume(sign(id).copy(tool = "screen.tap")))
        assertNotNull(gate.verifyAndConsume(sign(id)))
    }

    @Test fun expiryAndFutureBounds() {
        val id = approve()
        assertNull(gate.verifyAndConsume(sign(id, expiry = now)))
        assertNull(gate.verifyAndConsume(sign(id, expiry = now + 61)))
        val r = sign(id)
        now += 301
        assertNull(gate.verifyAndConsume(r))
        assertNull(gate.verifyAndConsume(sign(id)))
    }

    @Test fun revokeRestartAndReapproveCannotRestoreOldProof() {
        val id = approve()
        val r = sign(id)
        assertTrue(gate.revokeLocally(id))
        assertNull(gate.verifyAndConsume(r))
        val newId = approve()
        assertNotEquals(id, newId)
        assertNull(gate.verifyAndConsume(r))
        assertNull(LocalGrantGate({ now }, audience).verifyAndConsume(r))
        assertNotNull(gate.verifyAndConsume(sign(newId)))
    }

    @Test fun approvalLimitsAndWrongCurve() {
        assertNull(gate.approveLocally(LocalGrantGate.Grant(client.public as ECPublicKey, emptySet(), now + 30)))
        assertNull(gate.approveLocally(LocalGrantGate.Grant(client.public as ECPublicKey, setOf("*"), now + 30)))
        assertNull(gate.approveLocally(LocalGrantGate.Grant(keys("secp384r1").public as ECPublicKey, setOf("screen.read"), now + 30)))
        assertNull(gate.approveLocally(LocalGrantGate.Grant(client.public as ECPublicKey, setOf("screen.read"), now + 86401)))
        val limited = LocalGrantGate({ now }, audience, 1)
        approve(limited)
        assertNull(limited.approveLocally(LocalGrantGate.Grant(client.public as ECPublicKey, setOf("screen.read"), now + 30)))
    }

    @Test fun executionReceivesIndependentVerifiedBytes() {
        val id = approve()
        val r = sign(id)
        val verified = requireNotNull(gate.verifyAndConsume(r))
        r.argumentBytes.fill(0)
        assertArrayEquals("{}".toByteArray(), verified)
    }
}
