package app.fds

import org.junit.Assert.*
import org.junit.Test

class TerminalStepsTest {
    private fun l(kind: String, text: String, who: String = "") = AiTerminal.Line(0L, kind, who, text)

    @Test fun oneStepIsOneEntry() {
        val s = terminalSteps(listOf(l("call", "写入文件（fs.write）", "GPT"), l("call", "└ 新建文件：a.txt", "GPT"), l("ok", "写入文件（fs.write） — 成功（133 毫秒）", "GPT")))
        assertEquals(1, s.size); assertEquals("新建文件：a.txt", s[0].detail); assertEquals("成功（133 毫秒）", s[0].outcome)
    }

    @Test fun twoAgentsAtOnceKeepTheirOwnResults() {
        val s = terminalSteps(listOf(l("call", "读（a）", "GPT"), l("call", "└ 甲", "GPT"), l("call", "读（a）", "Claude"), l("call", "└ 乙", "Claude"),
            l("err", "读（a） — 没成功：不存在（5 毫秒）", "Claude"), l("ok", "读（a） — 成功（9 毫秒）", "GPT")))
        assertEquals(listOf("甲" to "成功（9 毫秒）", "乙" to "没成功：不存在（5 毫秒）"), s.map { it.detail to it.outcome })
    }

    @Test fun nothingIsLostWhenItCannotBeMatched() {
        // 手机里的智能体有自己的写法；开头被清掉的结果、只看出错时单独的一行，都原样留着
        val all = listOf(l("task", "开始"), l("call", "file.list {}"), l("ok", "148 个文件"), l("ok", "读（a） — 成功（9 毫秒）", "GPT"), l("call", "└ 没头的说明", "GPT"), l("ai", "好了"))
        assertEquals(all.map { it.text }, terminalSteps(all).map { it.head.text })
        // 同一个工具连用两次，各配各的
        val twice = terminalSteps(listOf(l("call", "点（t）", "G"), l("ok", "点（t） — 成功（1 毫秒）", "G"), l("call", "点（t）", "G"), l("ok", "点（t） — 成功（2 毫秒）", "G")))
        assertEquals(listOf("成功（1 毫秒）", "成功（2 毫秒）"), twice.map { it.outcome })
    }

    @Test fun whoIsWorkingIsShownForAMinute() {
        AiTerminal.remoteBegin("x", "GPT #1", 1_000); assertEquals("GPT #1", AiTerminal.remoteName(200_000))
        assertEquals(500L, AiTerminal.remoteEnd("x", "GPT #1", 1_500)); assertNull(AiTerminal.remoteEnd("x", "GPT #1", 1_600))
        assertEquals("GPT #1", AiTerminal.remoteName(60_000)); assertNull(AiTerminal.remoteName(62_000))
    }
}
