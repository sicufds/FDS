package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectsLongTest {
    @Test fun stepWithPhase() {
        val s = Projects.parseStep("开发|ai: 做登录页")
        assertEquals("开发", s.phase)
        assertEquals("ai", s.who)
        assertEquals("做登录页", s.title)
        assertEquals("", Projects.parseStep("ai: 写文案").phase)
    }

    @Test fun oldProjectsStillLoad() {
        val old = "{\"id\":\"1\",\"title\":\"旧项目\",\"goal\":\"g\",\"steps\":[{\"title\":\"a\",\"who\":\"ai\",\"status\":\"todo\",\"note\":\"\"}],\"notes\":\"\"}"
        val p = Projects.fromJson(old)
        assertNotNull(p)
        assertEquals("general", p!!.kind)
        assertEquals(1, p.steps.size)
    }

    @Test fun roundTripKeepsEverything() {
        val p = Projects.Project("9", "宁祧平衡", "让各派势力均衡", mutableListOf(Projects.parseStep("分析|ai: 找问题")), "",
            "balance", "第 3 版，骑兵偏强", "削弱骑兵", "# 平衡目标\n均衡")
        Projects.addDecision(p, "骑兵攻击 -10%", "胜率 70% 太高")
        Projects.addLog(p, "测了 5 局")
        p.state = "版本：3"
        val back = Projects.fromJson(Projects.toJson(p))!!
        assertEquals("balance", back.kind)
        assertEquals("削弱骑兵", back.next)
        assertEquals("胜率 70% 太高", back.decisions[0].why)
        assertEquals("分析", back.steps[0].phase)
        assertEquals("版本：3", back.state)
    }

    @Test fun briefingIsShortAndHasTheEssentials() {
        val p = Projects.Project("9", "长篇", "推演一个王朝", mutableListOf(Projects.parseStep("推演|ai: 第一回合")), "",
            "story", "简".repeat(5000), "推演第 2 回合", "设".repeat(20000), state = "状".repeat(5000))
        val b = Projects.briefing(p, listOf("开局"))
        assertTrue(b.contains("文字游戏推演"))
        assertTrue(b.contains("下一步：推演第 2 回合"))
        assertTrue(b.contains("存档：开局"))
        assertTrue(b.length < 3600)
    }

    @Test fun gmAndPlayers() {
        val ps = Projects.parsePlayers("阿明|社民党领袖|激进\n\n小红｜军方\n老王")
        assertEquals(3, ps.size)
        assertEquals("军方", ps[1].role)
        assertEquals("", ps[2].role)
        val p = Projects.Project("1", "跑团", "g", mutableListOf(), "", "story", host = "user",
            players = "阿明|战士\n小红|法师", secrets = "幕后黑手是村长")
        val r = Projects.hostRules(p)
        assertTrue(r.contains("主持人（GM）"))
        assertTrue(r.contains("玩家 2 人"))
        assertTrue(r.contains("secrets"))
        // 秘密内容本身不进简报
        assertTrue(!Projects.briefing(p).contains("村长"))
        val back = Projects.fromJson(Projects.toJson(p))!!
        assertEquals("user", back.host)
        assertEquals("幕后黑手是村长", back.secrets)
        assertTrue(Projects.roundPrompt(p, "阿明攻击").contains("【给玩家】"))
    }

    @Test fun privatesGroupAndTemplates() {
        val p = Projects.Project("1", "谍战局", "多人谍战", mutableListOf(Projects.parseStep("推演|ai: 第一回合")), "", "story",
            spec = "# 世界观\n冷战柏林", host = "user", players = "阿明|间谍\n小红|警察", secrets = "阿明是双面间谍", group = "QQ 群：柏林")
        p.privates["阿明"] = "你在密信里看到了接头地点"
        val back = Projects.fromJson(Projects.toJson(p))!!
        assertEquals("你在密信里看到了接头地点", back.privates["阿明"])
        assertEquals("QQ 群：柏林", back.group)
        val rules = Projects.hostRules(p)
        assertTrue(rules.contains("阿明") && rules.contains("QQ 群：柏林"))
        // 私下情报的内容不进简报
        assertTrue(!Projects.briefing(p).contains("接头地点"))
        assertTrue(Projects.groupRoundPrompt(p).contains("只读不发"))
        // 模板：默认不带秘密、玩家和个人情报
        val t = Projects.exportTemplate(p, false)
        assertTrue(!t.contains("双面间谍") && !t.contains("阿明") && !t.contains("接头"))
        val imp = Projects.parseTemplate("看看这个：" + t + " 好玩")!!
        assertEquals("story", imp.kind)
        assertEquals("user", imp.host)
        assertEquals("推演", imp.steps[0].phase)
        assertTrue(imp.spec.contains("冷战柏林"))
        assertEquals("阿明是双面间谍", Projects.parseTemplate(Projects.exportTemplate(p, true))!!.secrets)
        assertEquals(null, Projects.parseTemplate("随便一段字"))
    }

    @Test fun templatesHaveStarterSteps() {
        for (id in listOf("app", "story", "history", "balance", "writing")) {
            val k = Projects.kind(id)
            assertEquals(id, k.id)
            assertTrue(k.steps.size >= 5)
            assertTrue(k.rules.isNotBlank())
            // 每一步都写了阶段
            assertTrue(k.steps.all { Projects.parseStep(it).phase.isNotBlank() })
        }
        val p = Projects.Project("1", "魏玛", "威玛共和国国策推演", mutableListOf(), "", "history", autoMinutes = 120)
        val b = Projects.briefing(p)
        assertTrue(b.contains("史料"))
        assertTrue(b.contains("自动推进"))
        assertTrue(Projects.continuePrompt(p).contains("task.later"))
        assertEquals(120, Projects.fromJson(Projects.toJson(p))!!.autoMinutes)
        assertEquals("general", Projects.kind("不存在").id)
    }

    /** 清单换过以后，页面上的那一步要认得出来；认不出就不动。 */
    @Test fun stepIsFoundInTheNewestList() {
        val old = Projects.parseStep("设计|ai: 画页面"); val now = Projects.fromJson("""{"id":"1","steps":[{"title":"新的一步"},{"title":"画页面"}]}""")!!
        org.junit.Assert.assertSame(now.steps[1], Projects.same(now, 0, old))
        org.junit.Assert.assertSame(now.steps[1], Projects.same(now, 1, old))
        org.junit.Assert.assertNull(Projects.same(now, 0, Projects.parseStep("ai: 删掉的一步")))
    }
}
