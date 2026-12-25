package app.fds

import app.fds.core.ai.ToolGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGroupsTest {
    @Test fun toolsMapToGroups() {
        assertEquals("companion", ToolGroups.groupOf("ledger.add")?.id)
        assertEquals("project", ToolGroups.groupOf("project")?.id)
        assertEquals("project", ToolGroups.groupOf("ai_app.ask")?.id)
        assertEquals("store", ToolGroups.groupOf("web.download")?.id)
    }

    @Test fun coreToolsAreNeverGrouped() {
        assertNull(ToolGroups.groupOf("media.control"))
        assertNull(ToolGroups.groupOf("web.search"))
        // 1.9.53：核心只有统一工具，旧的文件工具进隐藏的 legacy
        for (id in listOf("file.read", "file.write", "file.edit", "file.list", "file.op", "memory", "code.exec", "code.check"))
            assertNull(id, ToolGroups.groupOf(id))
        for (id in listOf("fs.search", "code.read", "code.write", "code.edit", "code.run", "ws.export", "ws.zip", "inbox.read", "memory.save", "tex.edit"))
            assertEquals(id, ToolGroups.LEGACY, ToolGroups.groupOf(id)?.id)
        assertNull(ToolGroups.byId(ToolGroups.LEGACY))
        // 操作屏幕是技能包
        assertEquals("screen", ToolGroups.groupOf("screen.read")?.id)
        assertEquals("screen", ToolGroups.groupOf("code.phone")?.id)
        assertTrue("screen" in ToolGroups.forText("打开计算器算一下 128×7"))
        assertEquals("code", ToolGroups.groupOf("gh.pull")?.id)
    }

    /** 网站在内置浏览器里开，点名的应用才去手机上开。 */
    @Test fun websitesGoToTheBrowserAndNamedAppsToThePhone() {
        val web = ToolGroups.Road.WEB; val phone = ToolGroups.Road.PHONE; val other = ToolGroups.Road.OTHER
        for (t in listOf("打开bilibili", "用浏览器打开哔哩哔哩", "用内置浏览器工具", "打开 x.com 看看", "去知乎搜一下露营装备", "登录 https://example.com 看看订单", "看看 GitHub 上有什么新项目")) assertEquals(t, web, ToolGroups.road(t))
        for (t in listOf("打开微信", "打开计算器算一下 128×7", "打开 b站 app", "在手机上打开知乎应用", "用手机浏览器应用打开 example.com", "点一下右上角")) assertEquals(t, phone, ToolGroups.road(t))
        for (t in listOf("把这个仓库推送到 github", "帮我做一个网页", "整理一下下载文件夹", "你好")) assertTrue(t, ToolGroups.road(t) != web)
        assertEquals(other, ToolGroups.road("你好"))
        // 刚说完用浏览器，接着只说打开什么
        assertEquals(web, ToolGroups.road("打开游民星空", "用内置浏览器工具")); assertEquals(phone, ToolGroups.road("打开游民星空")); assertEquals(phone, ToolGroups.road("打开微信", "用内置浏览器工具"))
    }

    @Test fun keywordsPickGroups() {
        assertTrue("companion" in ToolGroups.forText("午饭 28"))
        assertTrue("sched" in ToolGroups.forText("每天早上帮我查天气"))
        assertTrue(ToolGroups.forText("你好").isEmpty())
    }
}

class CompactTextTest {
    @Test fun shortTextKept() {
        assertEquals("abc", app.fds.core.ai.AgentLoop.compactText("abc"))
    }

    @Test fun longTextShrinks() {
        val t = app.fds.core.ai.AgentLoop.compactText("x".repeat(2000))
        assertTrue(t.length < 400)
        assertTrue(t.contains("已省略"))
    }
}

class ShrinkArgsTest {
    @Test fun longFieldsShrinkShortStay() {
        val doc = "宁".repeat(5000)
        val args = """{"name":"方案.md","content":"$doc"}"""
        val out = app.fds.core.ai.AgentLoop.shrinkArgs(args)
        val o = kotlinx.serialization.json.Json.parseToJsonElement(out) as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertEquals("\"方案.md\"", o["name"].toString())
        org.junit.Assert.assertNull(o["content"])  // 长字段整个拿掉，不留半截可抄的内容
        val c = o["_已省略"].toString()
        org.junit.Assert.assertTrue(c.contains("5000 字") && c.length < 300)
        org.junit.Assert.assertEquals("""{"text":"hi"}""", app.fds.core.ai.AgentLoop.shrinkArgs("""{"text":"hi"}"""))
        org.junit.Assert.assertEquals("not json " + "x".repeat(500), app.fds.core.ai.AgentLoop.shrinkArgs("not json " + "x".repeat(500)))
    }
}

class PagingTest {
    @Test fun pagesThroughLongText() {
        val text = "字".repeat(12000)
        val p1 = app.fds.tools.device.Paging.page(text, 0, 5000)
        org.junit.Assert.assertEquals(5000, (p1["content"] as kotlinx.serialization.json.JsonPrimitive).content.length)
        org.junit.Assert.assertEquals("5000", p1["next_offset"].toString())
        org.junit.Assert.assertEquals("12000", p1["total_chars"].toString())
        val p3 = app.fds.tools.device.Paging.page(text, 10000, 5000)
        org.junit.Assert.assertEquals(2000, (p3["content"] as kotlinx.serialization.json.JsonPrimitive).content.length)
        org.junit.Assert.assertNull(p3["next_offset"])
        org.junit.Assert.assertEquals(0, (app.fds.tools.device.Paging.page(text, 99999, 10)["content"] as kotlinx.serialization.json.JsonPrimitive).content.length)
    }
}

class FeedbackTest {
    @Test fun diffShowsWhatAppearedAndWhatWentAway() {
        val (new, gone) = app.fds.tools.screen.ScreenChange.diff(
            listOf("首页", "消息", "写评论", "发送"),
            listOf("首页", "消息", "发送成功", "评论 1", "评论 1"))
        org.junit.Assert.assertEquals(listOf("发送成功", "评论 1"), new)
        org.junit.Assert.assertEquals(listOf("写评论", "发送"), gone)
    }

    @Test fun stuckWatchWarnsWhenTheSameTapKeepsDoingNothing() {
        val w = app.fds.core.ai.StuckWatch()
        org.junit.Assert.assertNull(w.note("tap A", true))
        org.junit.Assert.assertNotNull(w.note("tap A", true))
        org.junit.Assert.assertNull(w.note("tap B", false))
        org.junit.Assert.assertNull(w.note("tap B", true))
        org.junit.Assert.assertNull(w.note("tap C", true))
        org.junit.Assert.assertTrue(w.note("tap D", true)!!.contains("连续 3 个"))
    }

    @Test fun picturesTellChangesTheTextCannot() {
        val w = app.fds.tools.screen.ScreenChange.TW
        val a = IntArray(w * 160) { 240 }
        val b = a.copyOf()
        // 计算器显示屏上多了一个“7”：屏幕中间几格变黑
        for (y in 40..43) for (x in 50..52) b[y * w + x] = 20
        org.junit.Assert.assertTrue(app.fds.tools.screen.ScreenChange.visualChanged(a, b))
        // 只有最上面状态栏的时间变了：不算
        val c = a.copyOf()
        for (y in 1..3) for (x in 0..10) c[y * w + x] = 20
        org.junit.Assert.assertFalse(app.fds.tools.screen.ScreenChange.visualChanged(a, c))
        // 光标闪一下（两三格）：不算
        val d = a.copyOf()
        for (y in 60..62) d[y * w + 30] = 20
        org.junit.Assert.assertFalse(app.fds.tools.screen.ScreenChange.visualChanged(a, d))
    }

    @Test fun tickingNumbersAreNotAMove() {
        val sc = app.fds.tools.screen.ScreenChange
        org.junit.Assert.assertTrue(sc.numbersOnly(listOf("25 分钟后响铃"), listOf("26 分钟后响铃")))
        org.junit.Assert.assertFalse(sc.numbersOnly(listOf("暂停", "00:01.82"), listOf("开始", "00:00.00")))
        org.junit.Assert.assertFalse(sc.numbersOnly(emptyList(), listOf("16:37")))
    }

    @Test fun codeHowToComesWhenTheGroupOpens() {
        org.junit.Assert.assertTrue(app.fds.Prompts.groupManual("code").contains("gh.pull"))
        org.junit.Assert.assertFalse(app.fds.Prompts.groupManual("code").contains("inbox.list"))
        org.junit.Assert.assertTrue(app.fds.Prompts.groupManual("project").contains("ai_app.ask"))
        org.junit.Assert.assertEquals("", app.fds.Prompts.groupManual("draw"))
    }
}

class OwnAccountsTest {
    @Test fun logSurvivesRoundTripAndCountsOnlyToday() {
        val day = 24 * 3600_000L
        val now = 1_800_000_000_000L
        val items = listOf(
            app.fds.OwnAccounts.Item(now - day, "com.a", "点赞", ""),
            app.fds.OwnAccounts.Item(now - 60_000L, "com.a", "发送", "说得真好"),
            app.fds.OwnAccounts.Item(now, "com.b", "关注", "")
        )
        val back = app.fds.OwnAccounts.parse(app.fds.OwnAccounts.encode(items))
        org.junit.Assert.assertEquals(3, back.size)
        org.junit.Assert.assertEquals("说得真好", back[1].text)
        org.junit.Assert.assertEquals(2, app.fds.OwnAccounts.usedOn(back, now))
        org.junit.Assert.assertEquals(0, app.fds.OwnAccounts.parse("坏的").size)
    }

    @Test fun labelIsTheTappedText() {
        org.junit.Assert.assertEquals("发送", app.fds.OwnAccounts.labelOf("在 com.xingin.xhs 里点击「发送」"))
    }



}
