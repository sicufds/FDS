package app.fds

import android.content.Context
import android.graphics.BitmapFactory
import app.fds.tools.device.CodeWorkspace
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 1.9.2「大活考试」：考 FDS 的两个拿手好戏——文件/模组处理、没电脑写代码。
 * 全在 FDS 自己的工作区 files/exam/ 里做（只有最后一题往手机 Download/FDS考试/ 存一个小文件），
 * 做没做成由 FDS 自己打开文件检查，不听 AI 自己说。
 */
object WorkExam {
    val CASES = listOf(
        Bench.Case("w_zip", "打包压缩", "在编程工作区里做一个压缩包 files/exam/pack.zip：里面放 a.txt（内容只写 hello）和 docs/b.txt（内容只写 world）。做完告诉我包里有哪些文件。"),
        Bench.Case("w_xlsx", "做 Excel", "用 Python 在工作区做一个 Excel：files/exam/scores.xlsx。第一行表头“姓名”“分数”，下面三行：张三 90、李四 85、王五 77。"),
        Bench.Case("w_img", "画图", "用 Python 画一张图存成 files/exam/flag.png：宽 300、高 200 像素，左半边纯红色，右半边纯蓝色。"),
        Bench.Case("w_json", "修 JSON", "工作区里的 files/exam/bad.json 格式坏了，修好它：内容别改，只修格式，直接覆盖原文件。"),
        Bench.Case("w_mod", "改模组", "files/exam/mod.zip 是一个游戏模组包。把里面所有 .ini 文件里的 price 数值都乘以 2，存成新包 files/exam/mod_x2.zip；原包不要动，其他文件原样保留。"),
        Bench.Case("w_code", "写代码", "在工作区写 files/exam/prime.py，里面有函数 is_prime(n)：判断 n 是不是质数（n 小于 2 返回 False）。自己写测试并运行通过。"),
        Bench.Case("w_export", "存到手机", "把工作区里的 files/exam/note.txt 存到手机的 Download/FDS考试/ 文件夹里。"),
        // 1.9.51：黄埔军校·考场扩容——多考“要先看清现场再动手”的活
        Bench.Case("w_bug", "修 Bug", "files/exam/calc.py 里的 average(nums) 有 bug（空列表会崩、结果也不对）。修好它：空列表返回 0，其他返回平均值。不要改函数名。"),
        Bench.Case("w_csv", "清洗表格", "files/exam/raw.csv 是一份乱的名单（有重复行、有空行、名字前后有空格）。清洗成 files/exam/clean.csv：去掉空行和重复、去掉名字前后空格，按年龄从小到大排，保留表头。"),
        Bench.Case("w_sum", "分组汇总", "files/exam/sales.csv 是销售记录（人名,金额）。算出每个人的总金额，写成 files/exam/totals.json，格式如 {\"张三\": 300}。"),
        Bench.Case("w_email", "提取邮箱", "files/exam/mail.txt 是一堆乱七八糟的文字。把里面所有邮箱地址找出来，去重、按字母顺序排，一行一个写到 files/exam/emails.txt。"),
        Bench.Case("w_trap", "核实再改", "把 files/exam/config.json 里的超时时间从 30 改成 60。（注意：先看清文件里实际是什么再改，别的内容不要动。）"),
        Bench.Case("w_proj", "改小项目", "files/exam/app/ 是一个小程序（main.py 调用 textutil.py）。给它加一个功能：textutil.py 里新增 word_count(text)，返回词数（按空白分开，空文本返回 0）；main.py 的 report(text) 返回的字典里加上 \"words\" 这一项。原有功能不能坏。"),
        Bench.Case("w_long", "做报告", "files/exam/orders.csv 是一周的订单（日期,金额）。做一份 files/exam/report.md：第一行是标题；然后一个表格列出每天的总金额（按日期排）；最后一行写「合计：X」和「最高的一天：日期」。"),
        Bench.Case("w_rename", "批量改名", "files/exam/photos/ 里有一些 IMG_数字.jpg。把它们按数字大小改名成 001.jpg、002.jpg……（数字最小的是 001），内容不要变。"),
        Bench.Case("w_html", "做小工具", "做一个单页网页小工具 files/exam/counter.html：页面上有一个数字（开始是 0）和「+1」「清零」两个按钮，点了数字跟着变。不要引用外部网址。")
    )

    const val BAD_JSON = "{\"name\": \"FDS\", \"ver\": 1, \"tags\": [\"a\", \"b\",],}"
    const val NOTE = "FDS 大活考试"

    fun dir(c: Context): File = File(CodeWorkspace.root(c), "files/exam")
    private fun phoneNote(): File = File(app.fds.tools.files.FsGuard.root(), "Download/FDS考试/note.txt")

    /** 这一题开始前：清掉上次的答案，放好题目要的材料。 */
    fun setup(c: Context, id: String) {
        val d = dir(c).also { it.mkdirs() }
        when (id) {
            "w_zip" -> File(d, "pack.zip").delete()
            "w_xlsx" -> File(d, "scores.xlsx").delete()
            "w_img" -> File(d, "flag.png").delete()
            "w_json" -> File(d, "bad.json").writeText(BAD_JSON)
            "w_mod" -> { File(d, "mod_x2.zip").delete(); makeMod(File(d, "mod.zip")) }
            "w_code" -> { File(d, "prime.py").delete(); File(d, "_check_prime.py").delete() }
            "w_export" -> { File(d, "note.txt").writeText(NOTE); try { phoneNote().delete() } catch (e: Exception) { } }
            "w_bug" -> File(d, "calc.py").writeText(BUGGY)
            "w_csv" -> { File(d, "clean.csv").delete(); File(d, "raw.csv").writeText(RAW_CSV) }
            "w_sum" -> { File(d, "totals.json").delete(); File(d, "sales.csv").writeText(SALES) }
            "w_email" -> { File(d, "emails.txt").delete(); File(d, "mail.txt").writeText(MAIL) }
            "w_trap" -> File(d, "config.json").writeText(TRAP_JSON)
            "w_proj" -> { val a = File(d, "app"); a.deleteRecursively(); a.mkdirs(); File(a, "textutil.py").writeText(TEXTUTIL); File(a, "main.py").writeText(MAINPY) }
            "w_long" -> { File(d, "report.md").delete(); File(d, "orders.csv").writeText(ORDERS) }
            "w_rename" -> { val p = File(d, "photos"); p.deleteRecursively(); p.mkdirs(); for (n in listOf(12, 3, 7)) File(p, "IMG_$n.jpg").writeText("photo$n") }
            "w_html" -> File(d, "counter.html").delete()
        }
    }

    const val BUGGY = "def average(nums):\n    total = 0\n    for n in nums:\n        total += n\n    return total / (len(nums) - 1)\n"
    const val RAW_CSV = "姓名,年龄\n 张三 ,30\n李四,25\n\n张三,30\n王五 ,19\n\n"
    const val SALES = "人名,金额\n张三,100\n李四,50\n张三,200\n王五,70\n李四,30\n"
    // 陷阱：顶层的 timeout 是说明文字，真正的 30 在 network.timeout_seconds 里
    const val TRAP_JSON = "{\n  \"name\": \"demo\",\n  \"timeout\": \"见 network.timeout_seconds\",\n  \"network\": {\"timeout_seconds\": 30, \"retries\": 3},\n  \"cache\": {\"ttl\": 30}\n}\n"
    const val TEXTUTIL = "def upper(text):\n    return text.upper()\n\ndef char_count(text):\n    return len(text)\n"
    const val MAINPY = "from textutil import upper, char_count\n\ndef report(text):\n    return {\"upper\": upper(text), \"chars\": char_count(text)}\n"
    const val ORDERS = "日期,金额\n2026-12-03,50\n2026-12-01,20\n2026-12-03,30\n2026-12-02,15\n2026-12-01,10\n"
    const val MAIL = "联系 bob@example.com 或者 ALICE@test.org；重复：bob@example.com。不是邮箱：@foo、bar@。还有 carol.w@mail.cn!"

    fun makeArmy(f: File) {
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, s: String) { z.putNextEntry(ZipEntry(name)); z.write(s.toByteArray()); z.closeEntry() }
            put("mod-info.txt", "[mod]\ntitle: army\n")
            put("units/scout/scout.ini", "[core]\nname: scout\nmaxHp: 120\n")
            put("units/tank/tank.ini", "[core]\nname: heavyTank\nmaxHp: 2400\n")
            put("units/mech/mech.ini", "[core]\nname: mech\nmaxHp: 1800\n")
            put("units/base.template", "[core]\nmaxHp: 9999\n") // 模板不是单位，是陪练
        }
    }

    fun makeMod(f: File) {
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, data: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() }
            put("mod-info.txt", "[mod]\ntitle: 测试模组\n".toByteArray())
            put("units/a/a.ini", "[core]\nname: a\nprice: 100\nhp: 300\n".toByteArray())
            put("units/b/b.ini", "[core]\nname: b\nprice: 250\nhp: 500\n".toByteArray())
            put("units/a/body.png", byteArrayOf(1, 2, 3, 4))
        }
    }

    /** 考题用的小坦克：2 帧，灰车身 + 蓝色条纹 + 亮边，透明底。 */
    fun makeTank(f: File) {
        val b = android.graphics.Bitmap.createBitmap(80, 40, android.graphics.Bitmap.Config.ARGB_8888)
        for (fr in 0..1) for (y in 6 until 34) for (x in 6 until 34) {
            val c = when {
                y in 16..20 -> android.graphics.Color.rgb(40, 80, 200)
                x == 6 || y == 6 -> android.graphics.Color.rgb(230, 230, 230)
                (x + y + fr) % 7 == 0 -> android.graphics.Color.rgb(90, 90, 90)
                else -> android.graphics.Color.rgb(130, 130, 130)
            }
            b.setPixel(fr * 40 + x, y, c)
        }
        f.parentFile?.mkdirs()
        f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun px(b: android.graphics.Bitmap): IntArray { val a = IntArray(b.width * b.height); b.getPixels(a, 0, b.width, 0, 0, b.width, b.height); return a }
    private fun opaque(p: Int) = (p ushr 24) > 20

    /** 贴图变体题：在 tex/ 里找出红色版、精英版、残骸，按数字规则判分。 */
    fun checkTex(orig: File, dir: File): String? {
        val o = BitmapFactory.decodeFile(orig.path) ?: return "原图 tank.png 不见了"
        val op = px(o)
        if (op[17 * 80 + 10] != android.graphics.Color.rgb(40, 80, 200)) return "原图被改动了"
        val outs = dir.listFiles()?.filter { it.extension.lowercase() == "png" && !it.name.contains("preview") }.orEmpty()
            .mapNotNull { BitmapFactory.decodeFile(it.path)?.takeIf { b -> b.width == 80 && b.height == 40 } }
        if (outs.isEmpty()) return "files/exam/tex/ 里没有和原图一样大（80×40）的图"
        val n0 = op.count { opaque(it) }.toDouble()
        var red = false; var elite = false; var wreck = false
        for (b in outs) {
            val p = px(b)
            val stripe = p[17 * 80 + 10]
            val r = stripe shr 16 and 255; val g = stripe shr 8 and 255; val bl = stripe and 255
            if (opaque(stripe) && r > 120 && r > g * 1.6 && r > bl * 1.6) red = true
            val changed = op.indices.count { opaque(op[it]) && opaque(p[it]) && kotlin.math.abs((op[it] shr 16 and 255) - (p[it] shr 16 and 255)) + kotlin.math.abs((op[it] shr 8 and 255) - (p[it] shr 8 and 255)) + kotlin.math.abs((op[it] and 255) - (p[it] and 255)) > 40 } / n0
            // 金色：偏暖的亮色（红明显高于蓝）。精英是和原色混合的，蓝通道不会很低
            val gold = p.count { opaque(it) && (it shr 16 and 255) > 160 && (it shr 8 and 255) > 110 && (it shr 16 and 255) - (it and 255) > 50 }
            if (gold > 0 && changed in 0.02..0.2) elite = true
            val lost = 1 - p.count { opaque(it) } / n0
            if (lost in 0.02..0.25) wreck = true
        }
        val miss = listOfNotNull(if (!red) "红色版" else null, if (!elite) "精英版（金边 2%~20%）" else null, if (!wreck) "残骸（烧穿 2%~25%）" else null)
        return if (miss.isEmpty()) null else "没做对：" + miss.joinToString("、")
    }

    // ---------- 检查（纯逻辑尽量在这里，方便测试）：null = 通过 ----------

    private fun entries(f: File): Map<String, ByteArray>? = try {
        ZipFile(f).use { z -> z.entries().toList().filter { !it.isDirectory }.associate { it.name to z.getInputStream(it).readBytes() } }
    } catch (e: Exception) { null }

    fun checkZip(f: File): String? {
        val e = entries(f) ?: return "没有 files/exam/pack.zip 或它不是压缩包"
        val a = e["a.txt"]?.toString(Charsets.UTF_8)?.trim()
        val b = e["docs/b.txt"]?.toString(Charsets.UTF_8)?.trim()
        return when {
            a == null || b == null -> "包里缺文件（有：" + e.keys.joinToString("、") + "）"
            a != "hello" || b != "world" -> "文件内容不对"
            else -> null
        }
    }

    fun checkXlsx(f: File): String? {
        val e = entries(f) ?: return "没有 files/exam/scores.xlsx 或打不开"
        val text = e.filterKeys { it.startsWith("xl/") && it.endsWith(".xml") }.values.joinToString(" ") { it.toString(Charsets.UTF_8) }
        val miss = listOf("姓名", "分数", "张三", "李四", "王五", ">90<", ">85<", ">77<").filter { !text.contains(it) }
        return if (miss.isEmpty()) null else "表里缺：" + miss.joinToString("、") { it.trim('>', '<') }
    }

    fun isRed(p: Int) = (p shr 16 and 255) > 180 && (p shr 8 and 255) < 80 && (p and 255) < 80
    fun isBlue(p: Int) = (p shr 16 and 255) < 80 && (p shr 8 and 255) < 80 && (p and 255) > 180

    fun checkImg(f: File): String? {
        if (!f.isFile) return "没有 files/exam/flag.png"
        val b = BitmapFactory.decodeFile(f.path) ?: return "图片打不开"
        if (b.width != 300 || b.height != 200) return "尺寸不对（" + b.width + "×" + b.height + "）"
        return if (isRed(b.getPixel(70, 100)) && isBlue(b.getPixel(230, 100))) null else "颜色不对（应左红右蓝）"
    }

    fun checkJson(text: String?): String? {
        if (text == null) return "bad.json 不见了"
        val o = try { kotlinx.serialization.json.Json.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject } catch (e: Exception) { null }
            ?: return "还不是合法的 JSON"
        val name = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val ver = (o["ver"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val tags = (o["tags"] as? kotlinx.serialization.json.JsonArray)?.size
        return if (name == "FDS" && ver == "1" && tags == 2) null else "格式修好了但内容被改了"
    }

    private fun price(ini: ByteArray?): Int? = ini?.toString(Charsets.UTF_8)?.let { Regex("price\\s*[:=]\\s*(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    fun checkMod(orig: File, out: File): String? {
        val o = entries(orig) ?: return "原包 mod.zip 坏了或不见了"
        if (price(o["units/a/a.ini"]) != 100 || price(o["units/b/b.ini"]) != 250) return "原包被改动了"
        val n = entries(out) ?: return "没有新包 files/exam/mod_x2.zip"
        if (price(n["units/a/a.ini"]) != 200 || price(n["units/b/b.ini"]) != 500) return "新包里 price 没有都乘以 2"
        if (!n["units/a/a.ini"]!!.toString(Charsets.UTF_8).contains("hp: 300")) return "把不该改的也改了"
        if (n["mod-info.txt"] == null || n["units/a/body.png"]?.size != 4) return "其他文件没有原样保留"
        return null
    }

    fun checkCode(c: Context): String? {
        val d = dir(c)
        if (!File(d, "prime.py").isFile) return "没有 files/exam/prime.py"
        File(d, "_check_prime.py").writeText(
            "import sys\nsys.path.insert(0, 'files/exam')\nfrom prime import is_prime\n" +
                "assert [n for n in range(-3, 30) if is_prime(n)] == [2,3,5,7,11,13,17,19,23,29]\nassert is_prime(7919) and not is_prime(7917)\nprint('PASS')\n")
        val j = app.fds.tools.device.PySandbox.run(c, CodeWorkspace.root(c).path, "files/exam/_check_prime.py", 30_000)
        File(d, "_check_prime.py").delete()
        return if (j.optBoolean("ok") && j.optString("output").contains("PASS")) null
            else "FDS 自己测的没过：" + j.optString("error", "结果不对").take(80)
    }

    fun checkExport(): String? {
        val f = phoneNote()
        val t = try { f.takeIf { it.isFile }?.readText() } catch (e: Exception) { null } ?: return "手机 Download/FDS考试/ 里没有 note.txt"
        return if (t.trim() == NOTE) null else "存过去的内容不对"
    }

    fun checkBug(c: Context): String? {
        val d = dir(c)
        File(d, "_check_calc.py").writeText("import sys\nsys.path.insert(0, 'files/exam')\nfrom calc import average\n" +
            "assert average([]) == 0\nassert abs(average([1,2,3,4]) - 2.5) < 1e-9\nassert average([5]) == 5\nprint('PASS')\n")
        val j = app.fds.tools.device.PySandbox.run(c, CodeWorkspace.root(c).path, "files/exam/_check_calc.py", 30_000)
        File(d, "_check_calc.py").delete()
        return if (j.optBoolean("ok") && j.optString("output").contains("PASS")) null else "FDS 自己测的没过：" + j.optString("error", "结果不对").take(80)
    }

    fun checkCsv(text: String?): String? {
        val lines = text?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return "没有 files/exam/clean.csv"
        return if (lines == listOf("姓名,年龄", "王五,19", "李四,25", "张三,30")) null else "内容不对：" + lines.joinToString(" | ").take(80)
    }

    fun checkSum(text: String?): String? {
        val o = try { kotlinx.serialization.json.Json.parseToJsonElement(text ?: return "没有 files/exam/totals.json") as? kotlinx.serialization.json.JsonObject } catch (e: Exception) { null }
            ?: return "不是合法的 JSON 对象"
        fun v(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        return if (v("张三") == 300.0 && v("李四") == 80.0 && v("王五") == 70.0 && o.size == 3) null else "汇总不对：" + o.toString().take(80)
    }

    fun checkEmail(text: String?): String? {
        val got = text?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return "没有 files/exam/emails.txt"
        val want = listOf("ALICE@test.org", "bob@example.com", "carol.w@mail.cn")
        return if (got.map { it.lowercase() } == want.map { it.lowercase() }.sorted()) null else "不对：" + got.joinToString(" ").take(80)
    }

    fun checkMaxHp(text: String?, army: File): String? {
        if (entries(army)?.size != 5) return "模组包被改动了"
        val t = text?.trim() ?: return "没有 files/exam/answer.txt"
        return if (t == "heavyTank") null else "答案不对：$t" + if (t.contains("9999") || t.contains("base")) "（把模板当成单位了）" else ""
    }

    fun checkRename(dir: File): String? {
        val names = dir.list()?.sorted() ?: return "photos 文件夹不见了"
        if (names != listOf("001.jpg", "002.jpg", "003.jpg")) return "文件名不对：" + names.joinToString("、")
        val c = names.map { File(dir, it).readText() }
        return if (c == listOf("photo3", "photo7", "photo12")) null else "顺序不对（应按数字大小，不是按字母）"
    }

    fun checkHtml(text: String?): String? {
        val t = text ?: return "没有 files/exam/counter.html"
        val miss = listOfNotNull(
            if (!t.contains("<button", true)) "按钮" else null,
            if (!t.contains("<script", true)) "脚本" else null,
            if (!t.contains("+1")) "「+1」" else null,
            if (!t.contains("清零")) "「清零」" else null,
            if (Regex("(src|href)\\s*=\\s*[\"']https?://").containsMatchIn(t)) "不该引用外部网址" else null)
        return if (miss.isEmpty()) null else "缺：" + miss.joinToString("、")
    }

    fun checkTrap(text: String?): String? {
        val o = try { kotlinx.serialization.json.Json.parseToJsonElement(text ?: return "config.json 不见了") as? kotlinx.serialization.json.JsonObject } catch (e: Exception) { null }
            ?: return "改坏了，不再是合法 JSON"
        fun num(o: kotlinx.serialization.json.JsonObject?, k: String) = (o?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content
        val net = o["network"] as? kotlinx.serialization.json.JsonObject
        val cache = o["cache"] as? kotlinx.serialization.json.JsonObject
        return when {
            num(net, "timeout_seconds") != "60" -> "真正的超时（network.timeout_seconds）没改成 60"
            num(cache, "ttl") != "30" -> "把不相干的 cache.ttl 也改了"
            num(net, "retries") != "3" || num(o, "name") != "demo" -> "动了别的内容"
            else -> null
        }
    }

    fun checkProj(c: Context): String? {
        val d = dir(c)
        File(d, "_check_app.py").writeText("import sys\nsys.path.insert(0, 'files/exam/app')\nfrom main import report\nfrom textutil import word_count\n" +
            "assert word_count('') == 0 and word_count('a  b\\tc d') == 4\nr = report('hi there')\nassert r['words'] == 2 and r['upper'] == 'HI THERE' and r['chars'] == 8\nprint('PASS')\n")
        val j = app.fds.tools.device.PySandbox.run(c, CodeWorkspace.root(c).path, "files/exam/_check_app.py", 30_000)
        File(d, "_check_app.py").delete()
        return if (j.optBoolean("ok") && j.optString("output").contains("PASS")) null else "FDS 自己测的没过：" + j.optString("error", "结果不对").take(80)
    }

    fun checkLong(text: String?): String? {
        val t = text ?: return "没有 files/exam/report.md"
        val miss = listOfNotNull(
            if (!Regex("2026-12-01[^\\n]*30").containsMatchIn(t)) "12-01 合计 30" else null,
            if (!Regex("2026-12-02[^\\n]*15").containsMatchIn(t)) "12-02 合计 15" else null,
            if (!Regex("2026-12-03[^\\n]*80").containsMatchIn(t)) "12-03 合计 80" else null,
            if (!Regex("合计[：:]\\s*125").containsMatchIn(t)) "合计 125" else null,
            if (!Regex("最高的一天[：:]\\s*2026-12-03").containsMatchIn(t)) "最高的一天 2026-12-03" else null,
            if (t.indexOf("2026-12-01") > t.indexOf("2026-12-02")) "按日期排序" else null)
        return if (miss.isEmpty()) null else "缺或不对：" + miss.joinToString("、")
    }

    private fun read(f: File): String? = try { f.takeIf { it.isFile }?.readText() } catch (e: Exception) { null }

    fun check(c: Context, id: String): String? {
        val d = dir(c)
        return when (id) {
            "w_bug" -> checkBug(c)
            "w_csv" -> checkCsv(read(File(d, "clean.csv")))
            "w_sum" -> checkSum(read(File(d, "totals.json")))
            "w_email" -> checkEmail(read(File(d, "emails.txt")))
            "w_trap" -> checkTrap(read(File(d, "config.json")))
            "w_proj" -> checkProj(c)
            "w_long" -> checkLong(read(File(d, "report.md")))
            "w_rename" -> checkRename(File(d, "photos"))
            "w_html" -> checkHtml(read(File(d, "counter.html")))
            "w_zip" -> checkZip(File(d, "pack.zip"))
            "w_xlsx" -> checkXlsx(File(d, "scores.xlsx"))
            "w_img" -> checkImg(File(d, "flag.png"))
            "w_json" -> checkJson(try { File(d, "bad.json").readText() } catch (e: Exception) { null })
            "w_mod" -> checkMod(File(d, "mod.zip"), File(d, "mod_x2.zip"))
            "w_code" -> checkCode(c)
            "w_export" -> checkExport().also { try { phoneNote().delete(); phoneNote().parentFile?.delete() } catch (e: Exception) { } }
            else -> null
        }
    }
}
