package app.fds

import org.junit.Assert.assertFalse
import org.junit.Test

class ModuleCatalogViewTest {
    /** 安全校验就绪前，任何状态都不能下载。 */
    @Test fun installerStaysClosedUntilVerified() {
        for (s in ModuleCatalogView.State.values()) assertFalse(ModuleCatalogView.canDownload(s))
    }
}
