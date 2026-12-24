package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybookTest {
    private fun tip(app: String, goal: String, t: Long, pkg: String = "") = Tip(app, pkg, goal, "点A→点B", t)

    @Test fun upsertReplacesSameAppAndGoal() {
        val l = Playbook.upsert(listOf(tip("豆包", "生图", 1)), tip(" 豆包", "生图", 5))
        assertEquals(1, l.size)
        assertEquals(5L, l[0].updated)
        assertEquals(2, Playbook.upsert(l, tip("豆包", "写文案", 6)).size)
    }

    @Test fun upsertKeepsNewestWhenFull() {
        var l = emptyList<Tip>()
        for (i in 1..Playbook.MAX + 5) l = Playbook.upsert(l, tip("app$i", "g", i.toLong()))
        assertEquals(Playbook.MAX, l.size)
        assertTrue(l.none { it.app == "app1" })
    }

    @Test fun findByNameOrPackageAndGoal() {
        val l = listOf(tip("豆包", "生图", 1, "com.larus.nova"), tip("豆包", "写文案", 2, "com.larus.nova"), tip("剪映", "图文成片", 3))
        assertEquals(2, Playbook.find(l, "豆包").size)
        assertEquals(2, Playbook.find(l, "com.larus.nova").size)
        assertEquals("写文案", Playbook.find(l, "豆包", "写文案").first().goal)
        assertTrue(Playbook.find(l, "微信").isEmpty())
        assertTrue(Playbook.find(l, "").isEmpty())
    }

    @Test fun jsonRoundTripAndRemove() {
        val l = listOf(tip("豆包", "生图", 1), tip("剪映", "图文成片", 2))
        assertEquals(l, Playbook.parse(Playbook.toJson(l)))
        assertEquals(1, Playbook.remove(l, "豆包", "").size)
        assertEquals(2, Playbook.remove(l, "豆包", "别的").size)
    }
}
