package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangelogTest {
    private val all = listOf(Changelog.Entry("2.0", "d", listOf("a")), Changelog.Entry("1.0", "d", listOf("b")))

    @Test fun showsOnlyUnseenCurrentVersion() {
        assertEquals("2.0", Changelog.pick(all, "2.0", "1.0")?.version)
        assertEquals("2.0", Changelog.pick(all, "2.0", "")?.version)
        assertNull(Changelog.pick(all, "2.0", "2.0"))
        assertNull(Changelog.pick(all, "9.9", ""))
    }

    @Test fun everyReleaseHasNotes() {
        assertTrue(Changelog.ALL.all { it.lines.isNotEmpty() })
        assertEquals(BuildConfig.VERSION_NAME, Changelog.ALL.first().version)
        // 背景的慢波始终在 0~1 之间
        assertTrue((0..200).all { Backdrop.wave(it * 0.7f, 5f, 0.3f) in 0f..1f })
    }

    @Test fun historyShowsOnlyLastThree() {
        val many = (1..6).map { Changelog.Entry("v$it", "d", listOf("x")) }
        assertEquals(listOf("v1", "v2", "v3"), Changelog.recent(many).map { it.version })
    }

    @Test fun textListsVersions() {
        val t = Changelog.asText(all)
        assertTrue(t.contains("v2.0") && t.contains("· b"))
    }
}

/** AI 回复的排版（Md.render）。 */
class MdTest {
    @Test fun stripsMarkdownMarks() {
        val src = "**《宁祧》方案交付完毕**\n\n## 一、设定\n> 玩家是**职位**，不是人\n- 五项数值**原样保留\n**，只重算 LEG\n---\n用 `gh.push` 提交"
        val out = Md.render(src).text
        assertEquals("《宁祧》方案交付完毕\n\n一、设定\n▎玩家是职位，不是人\n• 五项数值原样保留\n，只重算 LEG\n────────\n用 gh.push 提交", out)
    }

    @Test fun plainTextUntouched() {
        assertEquals("3 * 4 = 12", Md.render("3 * 4 = 12").text)
    }
}

class TaskOutputsTest {
    private fun o(vararg kv: Pair<String, String>) = kotlinx.serialization.json.JsonObject(kv.associate { it.first to kotlinx.serialization.json.JsonPrimitive(it.second) })

    @Test fun recognisesMadeFiles() {
        assertEquals(TaskOutputs.Target("my", "方案.md"), TaskOutputs.target("files.write", o("name" to "方案.md", "content" to "x"), null))
        assertEquals(TaskOutputs.Target("fs", "Documents/南北朝/表.xlsx"), TaskOutputs.target("ws.export", o("name" to "files/表.xlsx", "to" to "Documents/南北朝/表.xlsx"), null))
        assertEquals(TaskOutputs.Target("fs", "Documents/南北朝/表.xlsx"), TaskOutputs.target("ws.export", o("name" to "files/表.xlsx", "to" to "Documents/南北朝/"), null))
        assertEquals(TaskOutputs.Target("fs", "Download/a.zip"), TaskOutputs.target("fs.zip", o("path" to "Download/a"), o("zip" to "Download/a.zip")))
        assertNull(TaskOutputs.target("screen.tap", o("text" to "确定"), null))
    }
}

class CrashTextTest {
    @Test fun keepsCauseAndVersion() {
        val e = RuntimeException("外层", IllegalStateException("里面出错"))
        val t = CrashText.of(e, "1.4.4")
        assertTrue(t.startsWith("FDS 1.4.4 异常退出"))
        assertTrue(t.contains("java.lang.RuntimeException: 外层"))
        assertTrue(t.contains("原因：java.lang.IllegalStateException: 里面出错"))
        assertTrue(t.length <= 4000)
    }
}

class A11yHealthTest {
    private val pkg = "app.fds.android"
    private val cls = "app.fds.tools.screen.FdsAccessibilityService"

    @Test fun findsFdsInTheSystemList() {
        val h = app.fds.tools.screen.A11yHealth
        assertTrue(h.listed("com.other/.Svc:app.fds.android/app.fds.tools.screen.FdsAccessibilityService", pkg, cls))
        org.junit.Assert.assertFalse(h.listed("com.other/.Svc", pkg, cls))
        org.junit.Assert.assertFalse(h.listed("", pkg, cls))
        org.junit.Assert.assertFalse(h.listed(null, pkg, cls))
        // 类名在包名下面时系统会写成短格式
        assertTrue(h.listed("app.fds.android/.Svc", pkg, "app.fds.android.Svc"))
    }
}
