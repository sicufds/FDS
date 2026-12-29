package app.fds.relay

import android.app.ApplicationExitInfo
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LinkKeeperTest {
    @Test fun aLostLinkIsCheckedSooner() { assertTrue(LinkKeeper.gap(false) < LinkKeeper.gap(true)); assertEquals(5 * 60_000L, LinkKeeper.gap(false)) }
    @Test fun onlySurprisesAreReported() {
        for (r in listOf(ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_OTHER)) assertNotNull(LinkKeeper.why(r))
        assertNull(LinkKeeper.why(ApplicationExitInfo.REASON_EXIT_SELF))
    }
    /** 以前就是漏了这一句：服务被系统重启后，通知还在，连接却没有。 */
    @Test fun theServiceReconnectsByItself() { val s = File("src/main/java/app/fds/relay/RelayService.kt").readText().substringAfter("override fun onStartCommand").substringBefore("override fun onDestroy"); assertTrue("PairingHost.resume(this)" in s) }
}
