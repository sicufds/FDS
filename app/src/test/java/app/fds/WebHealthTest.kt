package app.fds

import app.fds.webai.WebHealth
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebHealthTest {
    @Test fun readsTag() = assertTrue(WebHealth.probeOk("<tool_call>{\"name\":\"calc_eval\",\"arguments\":{\"expr\":\"1+1\"}}</tool_call>"))
    @Test fun readsFence() = assertTrue(WebHealth.probeOk("```json\n{\"name\":\"calc.eval\",\"arguments\":{\"expr\":\"1+1\"}}\n```"))
    @Test fun rejectsPlain() = assertFalse(WebHealth.probeOk("好的，我会调用工具。"))
}
