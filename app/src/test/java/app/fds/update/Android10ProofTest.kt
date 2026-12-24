package app.fds.update

import org.junit.Assert.*
import org.junit.Test

class Android10ProofTest {
    @Test fun requiresHardwareKeyAndHardwareAuthenticationEnforcement() {
        assertTrue(Android10Proof.accepts(true, true, true, -1))
        assertFalse(Android10Proof.accepts(false, true, true, -1))
        assertFalse(Android10Proof.accepts(true, false, true, -1))
        assertFalse(Android10Proof.accepts(true, true, false, -1))
    }

    @Test fun rejectsTimedAndUnknownKeyValidity() {
        for (seconds in listOf(Int.MIN_VALUE, -2, 0, 1, 120, Int.MAX_VALUE)) {
            assertFalse(Android10Proof.accepts(true, true, true, seconds))
        }
    }
}
