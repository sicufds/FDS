package app.fds.relay

import android.content.Intent
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Clean test device only. Direct owner calls below are test fixtures;
 * no biometric or credential prompt is bypassed by production UI.
 */
@RunWith(AndroidJUnit4::class)
class LocalSecurityActivityTest {
    @Before fun resetBefore() { LocalSecuritySessions.stopLocally() }
    @After fun resetAfter() { LocalSecuritySessions.stopLocally() }

    @Test fun oldSnapshotImportCannotEnterFreshDomain() {
        fun start() = requireNotNull(LocalSecuritySessions.startEmptyLocally(
            requireNotNull(LocalSecuritySessions.beginLocally())))
        val first = start()
        val ticket = requireNotNull(first.state.snapshotImport.begin())
        val preview = requireNotNull(first.state.snapshotImport.stage(ticket, byteArrayOf(7,8,9)))
        assertTrue(first.state.snapshots.inventoryLocally().isEmpty())
        LocalSecuritySessions.stopLocally()
        val second = start()
        assertNull(first.state.snapshotImport.confirm(ticket, preview))
        assertNull(first.state.snapshotImport.stage(ticket, byteArrayOf(1)))
        assertNull(second.state.snapshotImport.confirm(ticket, preview))
        assertTrue(second.state.snapshots.inventoryLocally().isEmpty())
        assertTrue(second.state.grants.listLocally().isEmpty())
        val fresh = requireNotNull(second.state.snapshotImport.begin())
        val reviewed = requireNotNull(second.state.snapshotImport.stage(fresh, byteArrayOf(1)))
        assertNotNull(second.state.snapshotImport.confirm(fresh, reviewed))
        assertTrue(second.state.grants.listLocally().isEmpty())
    }

    @Test fun snapshotInventoryIsLocalAndClosingDomainDestroysSnapshots() {
        fun start() = requireNotNull(LocalSecuritySessions.startEmptyLocally(
            requireNotNull(LocalSecuritySessions.beginLocally())))
        val first = start()
        val a = requireNotNull(first.state.snapshots.importLocally(byteArrayOf(1,2,3)))
        val b = requireNotNull(first.state.snapshots.importLocally(byteArrayOf(4,5)))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun allViews(view: android.view.View): List<android.view.View> =
            listOf(view) + if (view is android.view.ViewGroup)
                (0 until view.childCount).flatMap { allViews(view.getChildAt(it)) } else emptyList()
        ActivityScenario.launch<LocalSecurityActivity>(Intent(ctx, LocalSecurityActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val views = allViews(activity.window.decorView)
                val text = views.filterIsInstance<android.widget.TextView>()
                    .joinToString("\n") { it.text.toString() }
                assertTrue(text.contains(a))
                assertTrue(text.contains(b))
                assertTrue(first.state.grants.listLocally().isEmpty())
                views.filterIsInstance<android.widget.Button>()
                    .first { it.text.toString() == "移除此快照" }.performClick()
                assertEquals(1, first.state.snapshots.inventoryLocally().size)
            }
        }
        LocalSecuritySessions.stopLocally()
        assertTrue(first.state.snapshots.inventoryLocally().isEmpty())
        assertNull(first.state.snapshots.importLocally(byteArrayOf(9)))
        val second = start()
        assertTrue(second.state.snapshots.inventoryLocally().isEmpty())
        assertTrue(second.state.grants.listLocally().isEmpty())
    }

    @Test fun stoppedOrCancelledTicketsCannotStartDomain() {
        val old = requireNotNull(LocalSecuritySessions.beginLocally())
        assertNull(LocalSecuritySessions.beginLocally())
        LocalSecuritySessions.stopLocally()
        assertNull(LocalSecuritySessions.startEmptyLocally(old))
        val next = requireNotNull(LocalSecuritySessions.beginLocally())
        LocalSecuritySessions.cancelLocally(next)
        assertNull(LocalSecuritySessions.startEmptyLocally(next))
        assertNull(LocalSecuritySessions.current())
    }

    @Test fun freshDomainRetainsIdentityButNeverRestoresOldGrants() {
        fun start() = requireNotNull(LocalSecuritySessions.startEmptyLocally(
            requireNotNull(LocalSecuritySessions.beginLocally())))
        val first = start()
        assertEquals(64, first.fingerprint.length)
        assertTrue(first.state.grants.listLocally().isEmpty())
        val key = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val expiry = System.currentTimeMillis() / 1000 + 300
        val grant = LocalGrantGate.Grant(key.public as ECPublicKey, setOf("screen.read"), expiry)
        assertNotNull(first.state.grants.approveLocally(grant))
        LocalSecuritySessions.stopLocally()
        assertNull(first.state.grants.approveLocally(grant))
        val second = start()
        assertEquals(first.fingerprint, second.fingerprint)
        assertNotSame(first.state, second.state)
        assertTrue(second.state.grants.listLocally().isEmpty())
        assertTrue(second.state.pairing.provedLocally().isEmpty())
    }

    @Test fun provedPairingIsDisplayedButOpeningAndRejectingNeverGrant() {
        val session = requireNotNull(LocalSecuritySessions.startEmptyLocally(
            requireNotNull(LocalSecuritySessions.beginLocally())))
        val key = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val pairing = session.state.pairing
        val challenge = requireNotNull(pairing.begin(key.public.encoded, setOf("screen.read"),
            120, setOf("com.example.allowed")))
        val signature = java.security.Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(LocalPairingGate.signingBytes("fds-device:" + session.fingerprint, challenge))
            sign()
        }
        assertTrue(pairing.prove(challenge.id, signature))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun allViews(view: android.view.View): List<android.view.View> =
            listOf(view) + if (view is android.view.ViewGroup)
                (0 until view.childCount).flatMap { allViews(view.getChildAt(it)) } else emptyList()
        ActivityScenario.launch<LocalSecurityActivity>(Intent(ctx, LocalSecurityActivity::class.java)
            .putExtra("approved", true)).use { scenario ->
            scenario.onActivity { activity ->
                val views = allViews(activity.window.decorView)
                val display = views.filterIsInstance<android.widget.TextView>()
                    .joinToString("\n") { it.text.toString() }
                assertTrue(display.contains(challenge.clientFingerprint))
                assertTrue(display.contains("com.example.allowed"))
                assertTrue(display.contains("screen.read"))
                assertTrue(views.filterIsInstance<android.widget.EditText>().all { it.text.isEmpty() })
                assertTrue(session.state.grants.listLocally().isEmpty())
                val reject = views.filterIsInstance<android.widget.Button>()
                    .single { it.text.toString() == "拒绝此配对" }
                assertTrue(reject.performClick())
                assertTrue(pairing.provedLocally().isEmpty())
                assertTrue(session.state.grants.listLocally().isEmpty())
            }
        }
        assertTrue(session.state.grants.listLocally().isEmpty())
    }

    @Test fun oauthReviewIsVisibleButOpeningAndRejectingDoNotIssueCode() {
        val session = requireNotNull(LocalSecuritySessions.startEmptyLocally(
            requireNotNull(LocalSecuritySessions.beginLocally())))
        val resource = "https://relay.example/mcp-v2/test"
        val redirect = "https://client.example/callback"
        val gate = requireNotNull(session.state.configureOAuthProbeLocally(resource, mapOf("test-client" to redirect)))
        val request = LocalOAuthGate.Request("test-client", redirect, resource,
            LocalOAuthGate.PROBE_SCOPE, "a".repeat(43), "S256", "state-for-test-1234")
        val delivery = requireNotNull(gate.beginForDelivery(request))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        fun allViews(view: android.view.View): List<android.view.View> =
            listOf(view) + if (view is android.view.ViewGroup)
                (0 until view.childCount).flatMap { allViews(view.getChildAt(it)) } else emptyList()
        ActivityScenario.launch<LocalSecurityActivity>(Intent(ctx, LocalSecurityActivity::class.java)
            .putExtra("approved", true)).use { scenario ->
            scenario.onActivity { activity ->
                val views = allViews(activity.window.decorView)
                val display = views.filterIsInstance<android.widget.TextView>()
                    .joinToString("\n") { it.text.toString() }
                assertTrue(display.contains("test-client"))
                assertTrue(display.contains(resource))
                assertTrue(display.contains(redirect))
                assertTrue(display.contains("fds:probe"))
                assertNull(gate.takeAuthorization(delivery))
                assertTrue(views.filterIsInstance<android.widget.Button>()
                    .single { it.text.toString() == "拒绝 OAuth 请求" }.performClick())
                assertTrue(gate.reviewsLocally().isEmpty())
                assertNull(gate.takeAuthorization(delivery))
            }
        }
        assertNull(gate.takeAuthorization(delivery))
    }

    @Test fun closingDomainClosesOAuthAndPreventsReconfiguration() {
        val session = requireNotNull(LocalSecuritySessions.startEmptyLocally(
            requireNotNull(LocalSecuritySessions.beginLocally())))
        val resource = "https://relay.example/mcp-v2/test"
        val redirect = "https://client.example/callback"
        val clients = mapOf("test-client" to redirect)
        val gate = requireNotNull(session.state.configureOAuthProbeLocally(resource, clients))
        assertNull(session.state.configureOAuthProbeLocally(resource, clients))
        val verifier = "a".repeat(64)
        val challenge = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val req = LocalOAuthGate.Request("test-client", redirect, resource,
            LocalOAuthGate.PROBE_SCOPE, challenge, "S256", "state-for-test-1234")
        val review = requireNotNull(gate.begin(req))
        val ticket = requireNotNull(gate.prepareReviewLocally(review))
        val auth = requireNotNull(gate.completeAfterSystemAuthenticationLocally(ticket))
        val token = requireNotNull(gate.exchange(auth.code, "test-client", redirect, resource, verifier))
        assertTrue(gate.permitsProbe(token.accessToken, resource))
        LocalSecuritySessions.stopLocally()
        assertFalse(gate.permitsProbe(token.accessToken, resource))
        assertNull(gate.begin(req))
        assertNull(session.state.configureOAuthProbeLocally(resource, clients))
    }

    @Test fun openingActivityWithExtrasDoesNotAuthorize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, LocalSecurityActivity::class.java)
            .putExtra("approved", true).putExtra("grant", "synthetic")
        ActivityScenario.launch<LocalSecurityActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertNull(LocalSecuritySessions.current())
            }
        }
        assertNull(LocalSecuritySessions.current())
    }
}
