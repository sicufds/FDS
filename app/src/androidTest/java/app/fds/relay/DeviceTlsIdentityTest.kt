package app.fds.relay

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Dedicated test device only. Refuses to touch an existing probe identity.
 * Tests provisioning and fail-closed opening; provider handshake still needs
 * a real Android peer integration test.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTlsIdentityTest {
    @Test fun explicitProvisioningNeverRestoresOrReplacesIdentityImplicitly() {
        val alias = "fds_probe_tls_server_v1"
        fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse("test refuses to touch an existing identity", store().containsAlias(alias))
        val peer = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val grants = LocalGrantGate({ 1000L }, "test")
        val id = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
            peer.public as ECPublicKey, setOf("fds.probe"), 1300L)))
        try {
            assertNull(DeviceTlsIdentity.existingFingerprintLocally())
            assertNull(DeviceTlsIdentity.openServerLocally(grants, id, "a".repeat(64)))
            assertFalse(store().containsAlias(alias))
            val pin = DeviceTlsIdentity.provisionLocally()
            assertEquals(64, pin.length)
            assertEquals(pin, DeviceTlsIdentity.existingFingerprintLocally())
            assertEquals(pin, DeviceTlsIdentity.provisionLocally())
            val entry = store().getEntry(alias, null) as KeyStore.PrivateKeyEntry
            assertNull(entry.privateKey.encoded)
            val wrong = if (pin == "a".repeat(64)) "b".repeat(64) else "a".repeat(64)
            assertNull(DeviceTlsIdentity.openServerLocally(grants, id, wrong))
            val channel = requireNotNull(DeviceTlsIdentity.openServerLocally(grants, id, pin))
            channel.use {
                assertTrue(it.engine.needClientAuth)
                assertFalse(it.engine.useClientMode)
                assertArrayEquals(arrayOf("TLSv1.3"), it.engine.enabledProtocols)
                assertTrue(grants.revokeLocally(id))
                assertFalse(it.permitsProbe())
            }
            assertNull(DeviceTlsIdentity.openServerLocally(grants, id, pin))
        } finally {
            // Removes only the synthetic probe identity created in this test.
            store().deleteEntry(alias)
        }
    }
}
