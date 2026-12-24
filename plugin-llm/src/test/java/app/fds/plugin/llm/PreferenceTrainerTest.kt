package app.fds.plugin.llm

import org.junit.Assert.*
import org.junit.Test

class PreferenceTrainerTest {
    private val x = FloatArray(512).apply { this[1] = 1f }
    private val zero = FloatArray(2048)
    @Test fun learnsAndCanChangeMind() {
        var w = PreferenceTrainer.update(x, zero, 2)
        assertTrue(w[1025] > w[1])
        assertEquals(0f, zero[1025], 0f)
        repeat(30) { w = PreferenceTrainer.update(x, w, 0) }
        assertTrue(w[1] > w[1025])
        assertTrue(w.all { it in -8f..8f })
    }
    @Test fun rejectsInvalidUpdates() {
        assertTrue(runCatching { PreferenceTrainer.update(x,zero,4) }.isFailure)
        assertTrue(runCatching { PreferenceTrainer.update(x,FloatArray(2),0) }.isFailure)
        assertTrue(runCatching { PreferenceTrainer.update(FloatArray(512),zero,1) }.isFailure)
        assertTrue(runCatching { PreferenceTrainer.update(x,zero.apply { this[2]=Float.NaN },1) }.isFailure)
    }
}