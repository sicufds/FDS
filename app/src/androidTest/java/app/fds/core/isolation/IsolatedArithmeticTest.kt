package app.fds.core.isolation

import android.content.Intent
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ServiceTestRule
import app.fds.tools.device.CalcTool
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IsolatedArithmeticTest {
    @get:Rule val service = ServiceTestRule()

    @Test fun realToolUsesIsolatedArithmeticInTestProfile() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        val tool = CalcTool(ctx)
        fun evaluate(expr: String) = tool.execute(buildJsonObject { put("expr", expr) })
            .getValue("result").jsonPrimitive.content
        assertEquals("7", evaluate("sqrt(9)+2^2"))
        assertEquals("6", evaluate("（2+1）×2"))
        try { evaluate("1/0"); fail("infinite result accepted") } catch (_: ToolException) { }
        try { evaluate("not a calculation"); fail("invalid expression accepted") } catch (_: ToolException) { }
        // On the main thread the isolated client must refuse rather than fall back.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try { evaluate("1+1"); fail("isolation failure fell back") } catch (_: ToolException) { }
        }
    }

    @Test fun serviceRejectsTrailingDataAndOversizedExpression() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        val remote = service.bindService(Intent(ctx, IsolatedArithmeticService::class.java))
        fun rejected(expression: String, extra: Boolean) {
            val request = Parcel.obtain()
            val response = Parcel.obtain()
            try {
                request.writeInterfaceToken(IsolatedArithmeticService.DESCRIPTOR)
                request.writeString(expression)
                if (extra) request.writeInt(1)
                assertTrue(remote.transact(IsolatedArithmeticService.EVALUATE, request, response, 0))
                try { response.readException(); fail("invalid payload accepted") }
                catch (_: SecurityException) { }
            } finally { request.recycle(); response.recycle() }
        }
        rejected("1+1", true)
        rejected("1".repeat(201), false)
        val request = Parcel.obtain()
        val response = Parcel.obtain()
        try {
            request.writeInterfaceToken(IsolatedArithmeticService.DESCRIPTOR)
            request.writeString("3*4")
            assertTrue(remote.transact(IsolatedArithmeticService.EVALUATE, request, response, 0))
            response.readException()
            assertEquals(1, response.readInt())
            assertEquals(12.0, response.readDouble(), 0.0)
            assertEquals(0, response.dataAvail())
        } finally { request.recycle(); response.recycle() }
    }
}
