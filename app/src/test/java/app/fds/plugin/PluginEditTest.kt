package app.fds.plugin

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.fds.core.command.CommandLine
import app.fds.core.command.FdsCommand
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginEditTest {
    private fun at(s: String) = TextFieldValue(s.replace("|", ""), TextRange(s.indexOf('|')))
    private fun show(v: TextFieldValue) = v.text.take(v.selection.start) + "|" + v.text.drop(v.selection.start)

    @Test fun keysPutTheCursorWhereYouTypeNext() {
        assertEquals("print(|)", show(CodeEdit.insert(at("|"), "print(|)")))
        assertEquals("  if (a) {\n    |\n  }", show(CodeEdit.insert(at("  if (a) |"), "{\n  |\n}")))
        assertEquals("print(\"你好|\")", show(CodeEdit.insert(TextFieldValue("print(你好)", TextRange(6, 8)), "\"|\"")))
    }

    @Test fun aNewLineKeepsTheIndent() {
        fun enter(before: String) = at(before).let { o -> show(CodeEdit.typed(o, TextFieldValue(o.text.take(o.selection.start) + "\n" + o.text.drop(o.selection.start), TextRange(o.selection.start + 1)))) }
        assertEquals("  a\n  |", enter("  a|")); assertEquals("for (x) {\n  |", enter("for (x) {|")); assertEquals("a\n|b", enter("a|b"))
        // 粘贴一大段、删除、普通打字都不动
        val pasted = TextFieldValue("  a\nb", TextRange(5)); assertEquals(pasted, CodeEdit.typed(at("  a|"), pasted))
    }

    @Test fun wideSymbolsAreFixedOutsideText() {
        assertEquals("print(\"你好，（世界）\");", PluginErrors.fixWide("print（“你好，（世界）”）；"))
        assertEquals("const a = \"中文，不动\" // 注释（不动）\nf(1,2)", PluginErrors.fixWide("const a = \"中文，不动\" // 注释（不动）\nf（1，2）"))
        assertEquals("print('a')", PluginErrors.fixWide("print(‘a’)")); assertEquals("print(\"a\")", PluginErrors.fixWide("print(“a\")"))
    }

    /** 说明书里的每条命令都要真的能用，写错了这里就过不去。 */
    @Test fun everyCommandInTheGuideIsWrittenRight() {
        val md = File("src/main/assets/plugin-guide.md").readText(); val parts = GuidePart.parse(md)
        assertTrue(parts.count { it.kind == GuidePart.Kind.CODE } > 10); assertTrue(parts.none { "```" in it.text || "**" in it.text })
        val run = FdsCommand({ _, _ -> true to "{}" })
        val inCode = Regex("fds(?:\\.json)?\\(\"([^\"]+)\"\\)").findAll(md).map { it.groupValues[1] }.toList(); assertTrue(inCode.size >= 9)
        val listed = parts.first { it.kind == GuidePart.Kind.CODE && it.text.startsWith("file ls") }.text.lines().map { it.split(Regex("\\s{2,}"))[0].replace("来源", "/sdcard/a").replace("目标", "/sdcard/b").replace("文件", "/sdcard/a") }
        for (line in (inCode + listed).filter { it != "命令" }) { val (ok, out) = run.run(line); assertTrue("$line → $out", ok || "没有执行" !in out && "写法不对" !in out); assertTrue(line, CommandLine.split(line).size == 1) }
        for (line in listOf("file ls /sdcard", "file find /sdcard a", "app list", "screen read")) assertTrue(line, run.run("$line --json").first)
        // 能用 json 的，说明书里都写了
        assertEquals(setOf("file ls", "file find", "file cat", "app list", "screen read", "screen ocr"), FdsCommand.VERBS.filter { "json" in it.flags }.map { it.noun + " " + it.name }.toSet())
    }
}
