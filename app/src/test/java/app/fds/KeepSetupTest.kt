package app.fds

import org.junit.Assert.*
import org.junit.Test

class KeepSetupTest {
    private fun s(id: String, done: Boolean) = KeepSetup.Step(id, id, "", "", done)
    @Test fun itGoesThroughWhatIsMissingOnceEach() {
        val all = listOf(s("a", true), s("b", false), s("c", false))
        assertEquals("b", KeepSetup.next(all, emptySet())?.id)
        assertEquals("c", KeepSetup.next(all, setOf("b"))?.id)   // 去过没开的不反复打开
        assertNull(KeepSetup.next(all, setOf("b", "c")))
        assertNull(KeepSetup.next(all.map { it.copy(done = true) }, emptySet()))
    }
    @Test fun eachBrandHasItsOwnPage() {
        assertTrue(KeepSetup.autostartPages("HUAWEI HUAWEI").all { it.first == "com.huawei.systemmanager" })
        assertEquals("com.hihonor.systemmanager", KeepSetup.autostartPages("HONOR HONOR").first().first)
        assertTrue(KeepSetup.autostartPages("Xiaomi Redmi").isNotEmpty())
        assertTrue(KeepSetup.autostartPages("Google google").isEmpty())   // 没有这个开关的手机不列这一项
        for (b in listOf("huawei", "honor", "xiaomi", "oppo", "vivo")) for ((p, a) in KeepSetup.autostartPages(b)) assertTrue(a.startsWith("com.") && p.startsWith("com."))
    }
}
