package app.fds

import app.fds.core.plan.Skills
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillsTest {
    private val calc = """{
        "match":"计算器.*?(?<a>\\d+)\\s*[×xX*]\\s*(?<b>\\d+)",
        "slots":{"a":"int","b":"int"},
        "pos":["用计算器算 7×8","计算器里算 100*3"],
        "neg":["算一下 7×8","打开计算器"],
        "steps":[{"do":"open","app":"计算器"},{"do":"keys","keys":["AC","{a}","×","{b}","="]},{"do":"read","pattern":"(?m)^([\\d,.]{2,})$","into":"r"}],
        "answer":"计算器上显示 {r}"}"""

    private fun spec(s: String) = Json.parseToJsonElement(s) as JsonObject
    private val said = "打开手机上的计算器，用它算 38 × 56，告诉我计算器上显示的结果。"

    @Test fun goodSkillPasses() = assertNull(Skills.check(spec(calc), said))

    @Test fun tooWideIsRejected() {
        val wide = calc.replace("计算器.*?(?<a>", ".*?(?<a>")
        assertNotNull(Skills.check(spec(wide), said))
    }

    @Test fun unsafeStepIsRejected() {
        val bad = calc.replace("{\"do\":\"open\",\"app\":\"计算器\"}", "{\"do\":\"call\",\"tool\":\"sms.compose\",\"args\":{}}")
        assertNotNull(Skills.check(spec(bad), said))
    }

    @Test fun matchesNewNumbers() {
        val list = ArrayList<Skills.Skill>()
        Skills.add(list, spec(calc), said)
        val hit = Skills.match(list, "帮我用计算器算 123 × 45")
        assertEquals(mapOf("a" to "123", "b" to "45"), hit?.vars)
    }

    @Test fun slotInjectionIsRefused() {
        val list = ArrayList<Skills.Skill>()
        Skills.add(list, spec(calc.replace("\"a\":\"int\"", "\"a\":\"word\"").replace("(?<a>\\\\d+)", "(?<a>\\\\S+)")), said)
        assertNull(Skills.match(list, "计算器算 {r}×2"))
    }

    @Test fun twoHitsMeansAskTheModel() {
        val list = ArrayList<Skills.Skill>()
        Skills.add(list, spec(calc), said)
        Skills.add(list, spec(calc.replace("计算器.*?", "计算器.{0,40}?")), said)
        assertNull(Skills.match(list, "计算器算 3×4"))
    }

    @Test fun twoFailuresDisable() {
        val list = ArrayList<Skills.Skill>()
        val s = Skills.add(list, spec(calc), said)
        s.fail = 2
        assertNull(Skills.match(list, "计算器算 3×4"))
    }

    @Test fun fdsDistillsByItself() {
        val t = "打开手机上的计算器，用它算 29 × 64，告诉我计算器上显示的结果。"
        val plan = spec("""{"goal":"计算器算 29×64","steps":[{"do":"open","app":"计算器"},
            {"do":"keys","keys":["AC","2","9","×","6","4","="]},{"do":"read","pattern":"(?m)^([\\d,.]{2,})$","into":"r"}],
            "answer":"计算器上显示 {r}"}""")
        val s = Skills.autoSpec(t, plan)!!
        assertNull(Skills.check(s, t))
        val list = ArrayList<Skills.Skill>()
        Skills.add(list, s, t)
        val hit = Skills.match(list, "打开手机上的计算器，用它算 71 × 18，告诉我计算器上显示的结果。")
        assertEquals(mapOf("n1" to "71", "n2" to "18"), hit?.vars)
        assertTrue(s["steps"].toString().contains("{n1}"))
        // 完全不相干的话不匹配
        assertNull(Skills.match(list, "用它算 71 × 18"))
    }

    @Test fun nothingVariableMeansNoSkill() {
        val plan = spec("""{"steps":[{"do":"open","app":"设置"}]}""")
        assertNull(Skills.autoSpec("打开设置", plan))
        assertNull(Skills.autoSpec("打开设置第 3 页", plan))
    }

    @Test fun relaxDigitCounts() {
        assertEquals("(?m)^([\\d,.]+)$", Skills.relaxPattern("(?m)^(\\d{3})$"))
        assertEquals("([\\d,.]+)", Skills.relaxPattern("([\\d]{2,4})"))
        assertEquals("(\\d+)", Skills.relaxPattern("(\\d+)"))
        val p = Regex(Skills.relaxPattern("(?m)^(\\d{3})$"))
        assertEquals("1,278", p.find("71×18\n1,278\n7")?.groupValues?.get(1))
    }

    @Test fun roundTrip() {
        val list = ArrayList<Skills.Skill>()
        Skills.add(list, spec(calc), said)
        assertEquals(1, Skills.load(Skills.save(list)).size)
    }
}
