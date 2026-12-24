package app.fds.core.policy

import app.fds.core.policy.BridgeSetupNavigation.Destination
import app.fds.core.policy.BridgeSetupNavigation.Status
import org.junit.Assert.assertEquals
import org.junit.Test

class BridgeSetupNavigationTest {
    @Test fun exactScreenOpenedWithoutFallback() {
        val calls = mutableListOf<Destination>()
        val result = BridgeSetupNavigation.open {
            calls.add(it)
            Status.OPENED
        }
        assertEquals(listOf(Destination.DEVELOPER_OPTIONS), calls)
        assertEquals(BridgeSetupNavigation.Result(Destination.DEVELOPER_OPTIONS, Status.OPENED), result)
    }

    @Test fun missingScreenFallsBackToSettingsHome() {
        val calls = mutableListOf<Destination>()
        val result = BridgeSetupNavigation.open {
            calls.add(it)
            if (it == Destination.DEVELOPER_OPTIONS) Status.UNAVAILABLE else Status.OPENED
        }
        assertEquals(listOf(Destination.DEVELOPER_OPTIONS, Destination.SYSTEM_SETTINGS), calls)
        assertEquals(BridgeSetupNavigation.Result(Destination.SYSTEM_SETTINGS, Status.OPENED), result)
    }

    @Test fun denialOrFailureNeverRetriesViaAnotherScreen() {
        for (status in listOf(Status.BLOCKED, Status.FAILED)) {
            val calls = mutableListOf<Destination>()
            val result = BridgeSetupNavigation.open {
                calls.add(it)
                status
            }
            assertEquals(listOf(Destination.DEVELOPER_OPTIONS), calls)
            assertEquals(BridgeSetupNavigation.Result(Destination.DEVELOPER_OPTIONS, status), result)
        }
    }

    @Test fun fallbackFailureIsReportedWithoutFurtherRetries() {
        for (status in listOf(Status.UNAVAILABLE, Status.BLOCKED, Status.FAILED)) {
            val calls = mutableListOf<Destination>()
            val result = BridgeSetupNavigation.open {
                calls.add(it)
                if (it == Destination.DEVELOPER_OPTIONS) Status.UNAVAILABLE else status
            }
            assertEquals(listOf(Destination.DEVELOPER_OPTIONS, Destination.SYSTEM_SETTINGS), calls)
            assertEquals(BridgeSetupNavigation.Result(Destination.SYSTEM_SETTINGS, status), result)
        }
    }
}
