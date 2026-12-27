package app.fds

import org.junit.Assert.assertTrue
import org.junit.Test

class Ver196Test {
    @Test
    fun drawingAsksEachTime() {
        assertTrue(app.fds.core.policy.ToolConsent.each("image.gen"))
    }
}
