package app.fds.tools.device

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class JsRuntimeDeviceTest {
    @Test fun javascriptStillComputesWithoutNavigationOrUnboundedLogs() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val out = JsSandbox.run(ctx, "console.log('x'.repeat(10000));return 6*7;", 15000)
        assertTrue(out.error, out.ok)
        assertEquals("42", out.result)
        assertTrue(out.output.startsWith("xxx"))
        assertTrue(out.output.length <= 4100)
    }
}
