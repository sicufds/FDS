package app.fds.core.isolation

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.security.Signature

class BridgePairingKeysTest {
    @Test fun signingReuseForgetAndReplacement() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(ctx.packageName == "app.fds.android.securitytest")
        val keys = BridgePairingKeys
        keys.clearLocal()
        try {
            assertNull(keys.current())
            val cancelled = keys.beginFromUser()
            keys.cancel(cancelled)
            val request = keys.beginFromUser()
            keys.cancel(cancelled)
            fun rejected(r: BridgePairingKeys.Request) {
                try {
                    keys.forPairing(r)
                    fail("Stale pairing request accepted")
                } catch (_: IllegalStateException) {
                    // Expected before any key lookup or creation.
                }
            }
            rejected(cancelled)
            val first = keys.forPairing(request)
            rejected(request)
            val pub = first.certificate.publicKey
            assertNull(first.privateKey.encoded)
            assertArrayEquals(pub.encoded, keys.forPairing(keys.beginFromUser()).certificate.publicKey.encoded)
            val payload = "FDS synthetic TLS key check".toByteArray()
            val signature = Signature.getInstance("SHA256withRSA/PSS").run {
                initSign(first.privateKey)
                update(payload)
                sign()
            }
            assertTrue(Signature.getInstance("SHA256withRSA/PSS").run {
                initVerify(pub)
                update(payload)
                verify(signature)
            })
            val queued = keys.beginFromUser()
            keys.clearLocal()
            keys.clearLocal()
            rejected(queued)
            assertNull(keys.current())
            val replacement = keys.beginFromUser()
            rejected(queued)
            assertFalse(pub.encoded.contentEquals(keys.forPairing(replacement).certificate.publicKey.encoded))
            rejected(queued)
            val ui = BridgeLocalControl
            ui.forgetFromUser()
            assertTrue(ui.beginFromUser())
            val invalid = "12a456".toCharArray()
            assertNull(ui.submitFromUser(32001, invalid))
            assertTrue(invalid.all { it.code == 0 })
            val digits = "000123".toCharArray()
            val stale = checkNotNull(ui.submitFromUser(32001, digits))
            ui.cancelFromUser()
            assertTrue(digits.all { it.code == 0 })
            assertFalse(ui.exchange(stale) { _, _, _ -> error("stale request ran") })
            assertTrue(ui.beginFromUser())
            val live = "123456".toCharArray()
            val item = checkNotNull(ui.submitFromUser(32001, live))
            assertFalse(ui.exchange(item) { _, _, _ ->
                ui.forgetFromUser()
                assertTrue(ui.snapshot().awaitingExit)
                assertFalse(ui.beginFromUser())
                true
            })
            assertFalse(ui.snapshot().awaitingExit)
            assertTrue(live.all { it.code == 0 })
            assertNull(keys.current())
            assertTrue(ui.beginFromUser())
            val good = checkNotNull(ui.submitFromUser(32001, "654321".toCharArray()))
            assertTrue(ui.exchange(good) { _, _, _ -> true })
            assertEquals(EmbeddedShellStartup.Phase.PAIRED, ui.snapshot().phase)
            ui.forgetFromUser()
            fun exercise(correct: Boolean) {
                val loop = java.net.InetAddress.getByAddress(byteArrayOf(127,0,0,1))
                val factory = LocalAdbPairing.context().serverSocketFactory
                factory.createServerSocket(0, 1, loop).use { listener ->
                    listener.soTimeout = 8000
                    val job = java.util.concurrent.FutureTask {
                        (listener.accept() as javax.net.ssl.SSLSocket).use { socket ->
                            socket.soTimeout = 6000
                            socket.enabledProtocols = arrayOf("TLSv1.3")
                            socket.startHandshake()
                            val peer = ByteArray(8192)
                            peer[0] = 1
                            "synthetic-device".toByteArray().copyInto(peer, 1)
                            val result = LocalAdbPairing.exchange(socket, "000012".toCharArray(), peer, true)
                            result[0].toInt() == 0 && result[1].toInt() != 0
                        }
                    }
                    Thread(job).start()
                    assertTrue(ui.beginFromUser())
                    val digitsForTest = (if (correct) "000012" else "000013").toCharArray()
                    val submission = checkNotNull(ui.submitFromUser(listener.localPort, digitsForTest))
                    check(app.fds.BridgeControls.wired)
                    checkNotNull(app.fds.BridgePairingBackend.worker).invoke(submission)
                    val deadline = android.os.SystemClock.elapsedRealtime() + 18000L
                    while (ui.snapshot().phase == EmbeddedShellStartup.Phase.PAIRING &&
                        android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(25)
                    val ok = ui.snapshot().phase == EmbeddedShellStartup.Phase.PAIRED
                    if (!correct) assertEquals(EmbeddedShellStartup.Failure.PAIRING_FAILED, ui.snapshot().failure)
                    val remote = try { job.get(10, java.util.concurrent.TimeUnit.SECONDS) }
                        catch (e: java.util.concurrent.ExecutionException) {
                            if (correct) throw e
                            false
                        }
                    assertEquals(correct, remote)
                    assertEquals(correct, ok)
                    assertTrue(digitsForTest.all { it.code == 0 })
                    assertFalse(ui.snapshot().awaitingExit)
                    ui.forgetFromUser()
                }
            }
            exercise(true)
            exercise(false)
            assertFalse(ui.snapshot().awaitingExit)
            assertNull(keys.current())
        } finally {
            keys.clearLocal()
        }
    }
}
