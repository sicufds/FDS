package app.fds

import app.fds.relay.LocalGrantGate
import app.fds.relay.ResourceScope
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

class LocalDelegationTest {
    private var now = 1000L
    private val audience = "test-device-delegation"
    private val gate = LocalGrantGate({ now }, audience)
    private fun keys(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val parent = keys()
    private val child = keys()
    private val grandchild = keys()
    private val a = "com.example.a"
    private val b = "com.example.b"
    private fun grant(key: KeyPair, tools: Set<String> = setOf("screen.read"),
                      packages: Set<String> = setOf(a), expiry: Long = 1200L) =
        LocalGrantGate.Grant(key.public as ECPublicKey, tools, expiry,
            requireNotNull(ResourceScope.create(packages)))
    private fun root() = requireNotNull(gate.approveLocally(grant(parent, packages = setOf(a, b))))
    private fun proof(id: String, key: KeyPair, sequence: Long = 1): LocalGrantGate.Request {
        val r = LocalGrantGate.Request(id, sequence, now + 30, "screen.read", "{}".toByteArray(), byteArrayOf())
        return r.copy(signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(LocalGrantGate.signingBytes(audience, r))
            sign()
        })
    }

    @Test fun childCannotExpandAnyScopeOrExpiry() {
        val p = root()
        assertNull(gate.approveChildLocally(p, grant(child, tools = setOf("screen.tap"))))
        assertNull(gate.approveChildLocally(p, grant(child, packages = setOf("com.example.c"))))
        assertNull(gate.approveChildLocally(p, grant(child, expiry = 1201)))
        assertNull(gate.approveChildLocally("unknown", grant(child)))
        val c = requireNotNull(gate.approveChildLocally(p, grant(child, expiry = 1150)))
        assertTrue(gate.allowsScreen(c, now + 30, a))
        assertFalse(gate.allowsScreen(c, now + 30, b))
        assertNull(gate.approveChildLocally(c, grant(grandchild, packages = setOf(a,b), expiry = 1150)))
    }

    @Test fun childKeyAndSequenceAreIndependent() {
        val p = root()
        val c = requireNotNull(gate.approveChildLocally(p, grant(child)))
        assertNull(gate.verifyAndConsume(proof(c, parent)))
        assertNull(gate.verifyAndConsume(proof(p, child)))
        assertNotNull(gate.verifyAndConsume(proof(p, parent)))
        assertNotNull(gate.verifyAndConsume(proof(c, child)))
        assertNull(gate.verifyAndConsume(proof(c, child)))
    }

    @Test fun parentRevocationCascadesButLeavesOtherRoots() {
        val p = root()
        val c = requireNotNull(gate.approveChildLocally(p, grant(child)))
        val g = requireNotNull(gate.approveChildLocally(c, grant(grandchild)))
        val other = root()
        val signed = proof(g, grandchild)
        assertTrue(gate.revokeLocally(p))
        assertFalse(gate.isLive(c, "screen.read", now + 30))
        assertFalse(gate.allowsScreen(g, now + 30, a))
        assertNull(gate.verifyAndConsume(signed))
        assertNull(gate.approveChildLocally(c, grant(child)))
        assertNotNull(gate.verifyAndConsume(proof(other, parent)))
    }

    @Test fun revokingChildDoesNotRevokeParentOrSibling() {
        val p = root()
        val c = requireNotNull(gate.approveChildLocally(p, grant(child)))
        val sibling = requireNotNull(gate.approveChildLocally(p, grant(grandchild)))
        assertTrue(gate.revokeLocally(c))
        assertFalse(gate.isLive(c, "screen.read", now + 30))
        assertTrue(gate.isLive(p, "screen.read", now + 30))
        assertTrue(gate.isLive(sibling, "screen.read", now + 30))
    }

    @Test fun depthAndExpiryAreBounded() {
        var p = root()
        repeat(4) { p = requireNotNull(gate.approveChildLocally(p, grant(child))) }
        assertNull(gate.approveChildLocally(p, grant(grandchild)))
        now = 1200
        assertFalse(gate.isLive(p, "screen.read", now + 30))
        assertNull(gate.approveChildLocally(p, grant(grandchild, expiry = 1400)))
    }
}
