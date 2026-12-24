package app.fds

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 1.9.51 新考题的判分规则：对的答案要过，常见的错答案要拦住。 */
class WorkExamNewTest {
    @Test fun csv() {
        assertNull(WorkExam.checkCsv("姓名,年龄\n王五,19\n李四,25\n张三,30\n"))
        assertNotNull(WorkExam.checkCsv("姓名,年龄\n张三,30\n李四,25\n王五,19\n"))   // 没排序
        assertNotNull(WorkExam.checkCsv("姓名,年龄\n 王五 ,19\n李四,25\n张三,30\n张三,30\n"))  // 没去重
        assertNotNull(WorkExam.checkCsv(null))
    }

    @Test fun sum() {
        assertNull(WorkExam.checkSum("{\"张三\": 300, \"李四\": 80, \"王五\": 70}"))
        assertNull(WorkExam.checkSum("{\"张三\": 300.0, \"李四\": 80.0, \"王五\": 70.0}"))
        assertNotNull(WorkExam.checkSum("{\"张三\": 200, \"李四\": 80, \"王五\": 70}"))
        assertNotNull(WorkExam.checkSum("不是 json"))
    }

    @Test fun email() {
        assertNull(WorkExam.checkEmail("ALICE@test.org\nbob@example.com\ncarol.w@mail.cn\n"))
        assertNotNull(WorkExam.checkEmail("bob@example.com\nbob@example.com\n"))
        assertNotNull(WorkExam.checkEmail("ALICE@test.org\nbob@example.com\ncarol.w@mail.cn!\n"))
    }

    @Test fun html() {
        assertNull(WorkExam.checkHtml("<span id=n>0</span><button>+1</button><button>清零</button><script>let n=0</script>"))
        assertNotNull(WorkExam.checkHtml("<button>+1</button><script src=\"https://x.com/a.js\"></script>清零"))
        assertNotNull(WorkExam.checkHtml("<p>0</p>"))
    }

    @Test fun rename() {
        val d = File(System.getProperty("java.io.tmpdir"), "fds_rename_" + System.nanoTime()).also { it.mkdirs() }
        File(d, "001.jpg").writeText("photo3"); File(d, "002.jpg").writeText("photo7"); File(d, "003.jpg").writeText("photo12")
        assertNull(WorkExam.checkRename(d))
        File(d, "002.jpg").writeText("photo12"); File(d, "003.jpg").writeText("photo7")  // 按字母排的常见错
        assertNotNull(WorkExam.checkRename(d))
        d.deleteRecursively()
    }

    @Test fun trap() {
        val good = WorkExam.TRAP_JSON.replace("\"timeout_seconds\": 30", "\"timeout_seconds\": 60")
        assertNull(WorkExam.checkTrap(good))
        assertNotNull(WorkExam.checkTrap(WorkExam.TRAP_JSON))  // 没改
        assertNotNull(WorkExam.checkTrap(good.replace("\"ttl\": 30", "\"ttl\": 60")))  // 全部 30 都换了
        assertNotNull(WorkExam.checkTrap("{\"timeout\": 60}"))
    }

    @Test fun longReport() {
        val ok = "# 一周订单\n| 日期 | 金额 |\n|---|---|\n| 2026-12-01 | 30 |\n| 2026-12-02 | 15 |\n| 2026-12-03 | 80 |\n合计：125，最高的一天：2026-12-03\n"
        assertNull(WorkExam.checkLong(ok))
        assertNotNull(WorkExam.checkLong(ok.replace("| 2026-12-03 | 80 |", "| 2026-12-03 | 50 |")))
        assertNotNull(WorkExam.checkLong(null))
    }

    @Test fun maxHp() {
        val f = File.createTempFile("fds_army", ".zip")
        WorkExam.makeArmy(f)
        assertNull(WorkExam.checkMaxHp("heavyTank\n", f))
        assertTrue(WorkExam.checkMaxHp("base", f)!!.contains("模板"))
        assertNotNull(WorkExam.checkMaxHp("mech", f))
        f.delete()
    }
}
