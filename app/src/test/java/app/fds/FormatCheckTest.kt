package app.fds

import app.fds.tools.files.FormatCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatCheckTest {
    @Test fun detectsKinds() {
        assertEquals("json", FormatCheck.detect("a.json", ""))
        assertEquals("ini", FormatCheck.detect("unit.ini", ""))
        assertEquals("ini", FormatCheck.detect("x", "[core]\nname: a"))
        assertEquals("text", FormatCheck.detect("x", "hello"))
    }

    @Test fun iniOk() {
        val r = FormatCheck.check("ini", "[core]\nname: a\n# note\n[graphics]\nimage = b.png\n")
        assertTrue(r.errors.isEmpty())
        assertTrue(r.warnings.isEmpty())
    }

    @Test fun iniProblems() {
        val r = FormatCheck.check("ini", "[core\nname：a\n[x]\nk=1\nk=2\n")
        assertTrue(r.errors.any { it.startsWith("第 1 行") })
        assertTrue(r.errors.any { it.contains("全角") })
        assertTrue(r.warnings.any { it.contains("重复") })
    }

    @Test fun iniUnknownKeysAgainstSpec() {
        val r = FormatCheck.check("ini", "[core]\nname: a\nmadeUpKey: 1\n", "core section: name, maxHp")
        assertTrue(r.warnings.any { it.contains("madeUpKey") })
        assertTrue(r.warnings.none { it.contains("、name") || it.endsWith("name") })
    }

    @Test fun iniUnclosedBlock() {
        val r = FormatCheck.check("ini", "[core]\ntext: \"\"\"abc\nmore\n")
        assertTrue(r.errors.any { it.contains("没有结束") })
    }

    @Test fun jsonErrorHasLine() {
        val r = FormatCheck.check("json", "{\n\"a\": 1,\n\"b\": }\n")
        assertEquals(1, r.errors.size)
        assertTrue(FormatCheck.check("json", "{\"a\":1}").errors.isEmpty())
    }

    @Test fun smartQuotesWarned() {
        assertTrue(FormatCheck.check("text", "name = “x”").warnings.any { it.contains("弯引号") })
    }

    @Test fun csvColumnMismatch() {
        val r = FormatCheck.check("csv", "a,b\n1,2\n3\n")
        assertTrue(r.warnings.any { it.contains("第 3 行") })
    }
}
