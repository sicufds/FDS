package app.fds.relay

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DevTaskTest {
    private val empty = buildJsonObject {}
    @Test fun retiredEndpointsNeverGrantOrRevoke() {
        for (id in listOf("task.begin", "task.end"))
            assertNotNull(DevTask.retired(id, empty))
    }

    @Test fun staleTicketsNeverFallBackToOrdinaryApproval() {
        for (v in listOf(JsonNull, JsonPrimitive("old"), JsonPrimitive(false)))
            for (id in listOf("gh.push", "gh.dispatch", "file.read", "screen.read"))
                assertNotNull(DevTask.retired(id, buildJsonObject { put("_task", v) }))
    }

    @Test fun ordinaryRequestsUseTheRegularPolicy() {
        assertNull(DevTask.retired("file.read", empty))
    }
}
