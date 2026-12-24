package app.fds

import app.fds.team.Council
import app.fds.team.TeamPresets
import org.junit.Assert.*
import org.junit.Test

class CouncilTest {
    private val m = listOf(Council.Member("deepseek", "DeepSeek"), Council.Member("gemini", "Gemini"), Council.Member("openai", "OpenAI"))

    @Test fun parsesVotes() {
        val v = Council.parseVote(0, "投票：方案 b\n理由：步骤最少\n补充：先确认已登录", 3)
        assertEquals(1, v.choice); assertEquals("步骤最少", v.reason); assertEquals("先确认已登录", v.addon)
        assertEquals(-1, Council.parseVote(0, "我觉得都不错", 3).choice)
        assertEquals(-1, Council.parseVote(0, "投票：Z", 3).choice)
        assertEquals("", Council.parseVote(0, "投票：A\n补充：无", 3).addon)
    }

    @Test fun majorityWinsTieGoesFirst() {
        val votes = listOf(Council.Vote(0, 1, "", ""), Council.Vote(1, 1, "", "加一步检查"), Council.Vote(2, 0, "", ""))
        val r = Council.decide(m, listOf("方案甲", "方案乙", "方案丙"), votes)!!
        assertEquals(1, r.winner)
        assertTrue(r.resolution.contains("方案乙")); assertTrue(r.resolution.contains("加一步检查"))
        assertTrue(r.minutes.startsWith("执行：Gemini"))
        assertEquals(0, Council.tally(listOf(Council.Vote(0, 0, "", ""), Council.Vote(1, 1, "", "")), 2).first)
    }

    @Test fun skipsMissingProposals() {
        val r = Council.decide(m, listOf("", "只有我交了", ""), emptyList())!!
        assertTrue(r.minutes.contains("Gemini")); assertTrue(r.resolution.contains("只有我交了"))
        assertNull(Council.decide(m, listOf("", "", ""), emptyList()))
    }

    @Test fun picksSmartFirstMax4() {
        val all = listOf("zhipu", "deepseek", "anthropic", "kimi", "openai").map { Council.Member(it, it) }
        assertEquals(listOf("anthropic", "openai", "deepseek", "kimi"), Council.pick(all).map { it.id })
    }

    @Test fun councilPresetOnlyExec() {
        val a = TeamPresets.assign(TeamPresets.Preset.COUNCIL, listOf("deepseek", "gemini"), "deepseek")
        assertEquals("deepseek", a[Team.ROLE_EXEC]); assertEquals("", a[Team.ROLE_SUP])
    }

    @Test fun webMembersFillInWithoutDuplicates() {
        val c = listOf(
            Council.Member("deepseek", "DeepSeek"),
            Council.Member("deepseek", "DeepSeek 网页版", "web"),
            Council.Member("chatgpt", "ChatGPT 网页版", "web"),
            Council.Member("kimi", "Kimi 网页版", "web")
        )
        val picked = Council.pick(c)
        assertEquals(listOf("DeepSeek", "ChatGPT 网页版", "Kimi 网页版"), picked.map { it.name })
        // 只有网页版也能开会
        assertEquals(2, Council.pick(c.drop(2)).size)
    }

    @Test fun webOnlyTeam() {
        val boss = TeamPresets.assign(TeamPresets.Preset.BOSS, emptyList(), "deepseek", web = true)
        assertEquals("web", boss[Team.ROLE_SUP]); assertEquals("", boss[Team.ROLE_EXEC])
        assertEquals("", TeamPresets.assign(TeamPresets.Preset.BOSS, emptyList(), "deepseek")[Team.ROLE_SUP])
    }
}
