package app.fds

import app.fds.core.ai.deliveryOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScriptFirstTest {
    @Test fun deliversWhenScriptPrintsIt() {
        val r = "{\"ok\":true,\"data\":{\"ok\":true,\"output\":\"tests 12/12\\n【交付】已写好 files/exam/prime.py，12 个测试全部通过\"},\"fds_time\":\"x\"}"
        assertEquals("已写好 files/exam/prime.py，12 个测试全部通过", deliveryOf(r))
    }

    @Test fun noDeliveryOnError() {
        val r = "{\"ok\":true,\"data\":{\"ok\":false,\"output\":\"【交付】做好了\",\"error\":\"AssertionError\"}}"
        assertNull(deliveryOf(r))
    }

    @Test fun noDeliveryWithoutMarker() {
        assertNull(deliveryOf("{\"ok\":true,\"data\":{\"ok\":true,\"output\":\"done\"}}"))
    }

    @Test fun notesAfterResultAreIgnored() {
        val r = "{\"ok\":true,\"data\":{\"ok\":true,\"output\":\"【交付】好了\"}}\n【注意】这次跑代码前没能备份"
        assertEquals("好了", deliveryOf(r))
    }
}
