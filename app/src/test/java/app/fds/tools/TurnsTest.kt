package app.fds.tools.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {
    private var now = 0L; private var down = false; private val t = Turns({ now }) { down }

    @Test fun oneAtATimeAndOthersWaitForAPause() {
        assertTrue(t.take("a")); assertFalse(t.take("b")); assertTrue(t.take("a")); t.done("a", 1500); assertFalse("还有一下没做完", t.take("b")); t.done("a", 1500)
        now += 1000; assertFalse(t.take("b")); assertTrue("自己接着做不用等", t.take("a")); t.done("a", 1500); now += 1500; assertTrue(t.take("b")); assertFalse(t.take("a"))
    }
    @Test fun aHeldFingerKeepsTheTurn() { assertTrue(t.take("a")); t.done("a", 100); down = true; now += 60_000; assertFalse(t.take("b")); down = false; assertTrue(t.take("b")) }
    @Test fun someoneWhoNeverPausesStillLetsOthersIn() {
        assertTrue(t.take("a")); t.done("a", 1500); var got = 0L
        while (now < 20_000 && got == 0L) { now += 100; if (t.take("b")) got = now else if (t.take("a")) t.done("a", 1500) }
        assertTrue("$got", got in 4_000..4_500); t.done("b", 1500); assertFalse(t.take("a")); now += 1500; assertTrue(t.take("a"))
    }
    @Test fun leavingFreesItAtOnce() { assertTrue(t.take("a")); t.done("a", 8000); t.leave("a"); assertTrue(t.take("b")) }
    @Test fun someoneWhoGaveUpIsForgotten() { assertTrue(t.take("a")); t.done("a", 1500); assertFalse(t.take("b")); t.quit("b"); now += 5_000; assertTrue(t.take("a")); t.done("a", 1500); assertTrue(t.take("a")) }
}
