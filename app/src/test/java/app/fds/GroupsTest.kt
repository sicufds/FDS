package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupsTest {
    private val names = mapOf("a" to "写手", "b" to "审稿", "c" to "画师")
    private val members = listOf("a", "b", "c")

    @Test fun noMentionMeansHost() = assertEquals(listOf("a"), Groups.responders("大家好", members, names))
    @Test fun mentionsInOrder() = assertEquals(listOf("c", "b"), Groups.responders("@画师 画一张，@审稿 看看", members, names))
    @Test fun everyone() = assertEquals(members, Groups.responders("@所有人 报到", members, names))
    @Test fun promptHasHistoryAndTurn() {
        val p = Groups.prompt("工作组", listOf(Groups.Msg(1, "user", "开工"), Groups.Msg(2, "a", "好的")), names, "b")
        assertTrue(p.contains("用户：开工") && p.contains("写手：好的") && p.contains("轮到你（审稿）"))
    }

    @Test fun answerMentionsHandOffToOthers() {
        val n = mapOf("a" to "小安", "b" to "阿白", "c" to "老陈")
        val m = listOf("a", "b", "c")
        org.junit.Assert.assertEquals(listOf("c", "b"), Groups.relayed("@老陈 你来查，@阿白 你来写 @小安", m, n, "a", emptyList()))
        org.junit.Assert.assertEquals(listOf("b"), Groups.relayed("@老陈 @阿白", m, n, "a", listOf("c")))
        org.junit.Assert.assertEquals(emptyList<String>(), Groups.relayed("@所有人 完成", m, n, "a", emptyList()))
    }
}
