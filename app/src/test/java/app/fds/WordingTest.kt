package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 显示文字的检查（规则见 docs/DESIGN.md 第 7 节）：给用户看的文字用正式说法，不用口语词和旧名称。 */
class WordingTest {
    /** 左边是不用的说法，右边是替代写法。 */
    private val instead = linkedMapOf(
        "钥匙" to "密钥", "铁律" to "固定规则", "闪退" to "异常退出", "出错了" to "发生错误", "没成功" to "未成功", "没做成" to "未完成", "没连上" to "未连接",
        "还没有" to "尚未 / 暂无", "打不开" to "无法打开", "连不上" to "无法连接", "读不了" to "无法读取", "用不了" to "无法使用", "做不了" to "无法执行", "改不了" to "无法修改",
        "关掉" to "关闭", "别人" to "他人", "不见了" to "已不存在", "太大" to "过大", "太长" to "过长", "太多" to "过多", "搞定" to "完成", "咱们" to "（删去）", "♡" to "（删去）"
    )

    /** 写给 AI 的提示词、角色口吻、匹配用户原话的词表、考题，以及历史更新说明。它们不直接显示在界面上。 */
    private val notShown = setOf(
        "Changelog.kt", "Prompts.kt", "WebAiDriver.kt", "PhoneLib.kt", "Methods.kt", "V3Prompt.kt", "Unified.kt", "ToolGroups.kt", "VisionSet.kt", "PluginMaker.kt", "WorkExam.kt", "AgentLoop.kt",
        "FdsCommand.kt", "Bench.kt", "MemoryTags.kt", "MemoryStore.kt", "Recipes.kt", "PersonaGuard.kt", "PersonaStore.kt", "TaskShape.kt"
    )
    private val text = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")

    private fun shown(): List<Pair<String, String>> {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return root.walkTopDown().filter { it.extension == "kt" && it.name !in notShown }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> l.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") } }
                .flatMap { (n, l) -> text.findAll(l).map { "${f.name}:${n + 1}" to it.groupValues[1] } }
        }.toList()
    }

    @Test fun shownTextUsesFormalWords() {
        val all = shown(); assertTrue("${all.size}", all.size > 5_000)
        val bad = all.filter { (_, t) -> "|" !in t }.flatMap { (at, t) -> instead.filter { it.key in t }.map { "$at 「${it.key}」改为「${it.value}」：${t.take(60)}" } }
        assertEquals(bad.joinToString("\n"), 0, bad.size)
    }

    /** 最新一版的更新说明也按同样的规则写。 */
    @Test fun theLatestNotesFollowToo() {
        val notes = Changelog.ALL.first().lines.joinToString("\n"); val bad = instead.keys.filter { it in notes && it != "钥匙" && it != "铁律" }
        assertTrue("$bad\n$notes", bad.isEmpty())
    }
}
