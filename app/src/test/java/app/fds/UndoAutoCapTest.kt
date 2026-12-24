package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class UndoAutoCapTest {
    private val MB = 1024L * 1024
    @Test fun smallPhoneGetsFloor() = assertEquals(100 * MB, UndoLog.autoCap(500 * MB))
    @Test fun midPhoneGetsFivePercent() = assertEquals(300 * MB, UndoLog.autoCap(6000 * MB))
    @Test fun bigPhoneCappedAt500() = assertEquals(500 * MB, UndoLog.autoCap(900_000 * MB))
}
