package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver181Test {
    private val log = listOf(
        "11-29 17:00:00  旧的一行",
        "11-29 17:14:50  —— 新任务：打开 D1 → Create → 复制 ID",
        "11-29 17:14:52  ［提问官］1. 第一个问题",
        "2. 第二个问题",
        "11-29 17:15:29  第 1 次问 AI：输入 14,794（全价 13,258） · 输出 54",
        "11-29 17:15:30  AI 请求：screen.tap {\"element\":11}",
        "11-29 17:15:31  screen.tap → 失败（execution_failed）：the screen changed",
        "11-29 17:15:32  第 2 次问 AI：输入 1 · 输出 5611-29 17:15:33  AI 请求：screen.tap {\"element\":11}",
        "11-29 17:15:34  screen.tap → 失败（execution_failed）：the screen changed",
        "11-29 17:15:35  AI 请求：screen.tap {\"element\":11}",
        "11-29 17:16:40  AI 回复：已停止",
        "11-29 17:16:41  本次用量（token）：输入 100",
        "11-29 17:20:00  —— 新任务：第二个",
        "11-29 17:20:05  AI 回复：好了"
    ).joinToString("\n")

    @Test
    fun splitsByTaskAndRepairsGluedLines() {
        val tasks = LogTasks.split(log)
        assertEquals(3, tasks.size)
        assertEquals("（任务开始前的记录）", tasks[0].title)
        val t = tasks[1]
        assertEquals("打开 D1 → Create → 复制 ID", t.title)
        assertTrue(t.entries.any { it.text.contains("第二个问题") && it.text.startsWith("［提问官］") })
        assertEquals(2, t.asks)
        assertEquals(3, t.calls)
        assertEquals(2, t.fails)
        assertEquals("已停止", t.result)
        assertEquals(111L, t.seconds)
        assertEquals("用时 1 分 51 秒 · 问 AI 2 次 · 动手 3 次 · 失败 2 次", LogTasks.summary(t))
        val h = LogTasks.hints(t)
        assertTrue(h.any { it.startsWith("同一个动作做了 3 次") })
        assertTrue(h.any { it.startsWith("同样的失败出现 2 次") })
        assertTrue(h.any { it.contains("被停止") })
        assertTrue(h.any { it.contains("方案/议会") })
        val out = LogTasks.export(t, "1.8.1")
        assertTrue(out.startsWith("FDS 任务日志（v1.8.1）"))
        assertTrue(out.contains("—— 详细过程 ——"))
        assertTrue(out.contains("\n11-29 17:15:33  AI 请求："))
        assertFalse(out.contains("第二个\n"))
        assertEquals("好了", tasks[2].result)
        assertTrue(LogTasks.hints(tasks[2]).isEmpty())
    }

    @Test
    fun knowsWhenStepsAreGiven() {
        assertTrue(TaskShape.stepsGiven("打开 cloudflare → D1 → Create，名字填 fds"))
        assertTrue(TaskShape.stepsGiven("1. 打开设置\n2. 点蓝牙"))
        assertFalse(TaskShape.stepsGiven("帮我规划一下下周去上海的行程"))
        assertFalse(TaskShape.stepsGiven("算一下 3 -> 4 的差"))
    }
}
