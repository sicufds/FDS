package app.fds.core.command

import app.fds.core.cage.ToolEffects
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class FdsCommandTest {
    /** 一部假手机：路径 → 内容，文件夹的内容是空值。只按真实工具的参数名和报错回应。 */
    private class Phone {
        val fs = sortedMapOf<String, String?>("Download" to null, "Download/命令测试" to null, "Download/命令测试/播放器_1.2.apk" to "a", "Download/命令测试/播放器_1.2(1).apk" to "a",
            "Download/命令测试/记事本_3.0.apk" to "b", "Download/命令测试/会议.txt" to "周三下午")
        val calls = ArrayList<Pair<String, JsonObject>>(); var deny: String? = null
        private fun key(a: JsonObject, k: String = "path") = a[k]!!.jsonPrimitive.content.also { assertTrue(it, it == "/" || it.startsWith("/storage/emulated/0/")) }.removePrefix("/storage/emulated/0").trim('/')
        private fun fail(code: String, m: String) = false to "没成功（$code）：$m"
        fun call(tool: String, a: JsonObject): Pair<Boolean, String> {
            calls.add(tool to a)
            if (tool == deny) return false to "用户在手机上拒绝了该操作。请停止并询问用户，不要更换方法重试。"
            fun ok(s: String) = true to s
            return when (tool) {
                "fs.list" -> { val d = key(a); if (d.isNotEmpty() && (d !in fs || fs[d] != null)) return fail("target_not_found", "不是文件夹或不存在")
                    ok(buildJsonObject { put("items", buildJsonArray { fs.keys.filter { it.substringBeforeLast('/', "") == d && it != d }.forEach { k -> add(buildJsonObject { put("name", k.substringAfterLast('/')); put("dir", fs[k] == null); fs[k]?.let { put("bytes", it.length) } }) } }) }.toString()) }
                "fs.move", "fs.copy" -> { val f = key(a, "from"); val t = key(a, "to"); if (f !in fs) return fail("target_not_found", "源文件不存在"); if (t in fs) return fail("target_not_allowed", if (fs[t] == null) "目标是已有的文件夹，请写明目标文件名" else "目标已存在，不会覆盖")
                    fs[t] = fs[f]; if (tool == "fs.move") fs.remove(f); t.substringBeforeLast('/').let { if (it !in fs) fs[it] = null }; ok("""{"moved":"x"}""") }
                "fs.mkdir" -> { if (key(a) in fs) return fail("target_not_allowed", if (fs[key(a)] == null) "文件夹已存在" else "已有同名文件"); fs[key(a)] = null; ok("""{"created":"x"}""") }
                "fs.write" -> { fs[key(a)] = a["content"]!!.jsonPrimitive.content; ok("""{"ok":true}""") }
                "fs.delete" -> { if (key(a) !in fs) return fail("target_not_found", "不存在"); fs.remove(key(a)); ok("""{"moved_to_recycle":"x"}""") }
                "doc.read" -> fs[key(a)]?.let { ok(buildJsonObject { put("kind", "text"); put("total_chars", it.length); put("offset", 0); put("text", it) }.toString()) } ?: fail("target_not_found", "文件不存在")
                "undo" -> ok(if (a["action"]!!.jsonPrimitive.content == "list") """{"changes":["#8 移动 a.apk","#7 新建 b"]}""" else """{"result":"已撤回"}""")
                "screen.read" -> ok("""{"package":"com.android.settings","truncated":false,"texts":["设置","WLAN","关于手机"],"elements":[{"n":0,"label":"WLAN","type":"switch","checked":true},{"n":1,"label":"关于手机","type":"button"}]}""")
                "fs.edit" -> { val n = (fs[key(a)] ?: return fail("target_not_found", "文件不存在")).split(a["find"]!!.jsonPrimitive.content).size - 1; if (n != 1 && a["all"] == null) return fail("invalid_arguments", "「周三」出现了 $n 次（第 1 行），没有改动。只改一处就多写几个字，让它只对上一处；每一处都改就用全部替换")
                    fs[key(a)] = fs[key(a)]!!.replace(a["find"]!!.jsonPrimitive.content, a["replace"]!!.jsonPrimitive.content); ok("""{"edited":"x","count":$n}""") }
                "approval.result" -> if (a["id"]!!.jsonPrimitive.int == 3) ok("""{"commit":"abc"}""") else false to "没有这个请求"
                "fs.hash" -> fs[key(a)]?.let { ok("""{"name":"x","sha256":"h-$it"}""") } ?: fail("target_not_found", "文件不存在")
                "fds.status" -> ok(if (a["history"] == null) """{"text":"【不正常】没有"}""" else """{"text":"【变化记录】全部"}""")
                "fs.search" -> ok("""{"count":1,"results":[{"path":"Download/发票.pdf","dir":false,"bytes":2048}]}""")
                "device.list_apps" -> ok("""{"total":2,"shown":1,"apps":[{"label":"设置","package":"com.android.settings"}]}""")
                "screen.tap" -> ok("""{"tapped":true,"note":"画面变了，用 screen.read_image 看一眼。"}""")
                "screen.read_image" -> ok("""{"package":"com.calc","items":[{"n":0,"text":"5,888","x":908,"y":578}]}""")
                "screen.wait_text" -> ok("""{"appeared":false}""")
                else -> ok("{}")
            }
        }
        val cmd = FdsCommand(::call).apply { apps = { n -> listOf("设置" to "com.android.settings", "微信" to "com.tencent.mm", "微信读书" to "com.tencent.weread").filter { it.first == n || it.second == n }.ifEmpty { if (n.isEmpty()) listOf("设置" to "com.android.settings") else listOf("微信" to "com.tencent.mm", "微信读书" to "com.tencent.weread").filter { it.first.contains(n) } } } }
        fun run(s: String) = cmd.run(s)
        fun tools() = calls.map { it.first }
    }
    private fun good(p: Phone, s: String) = p.run(s).let { assertTrue(it.second, it.first); it.second }
    private fun bad(p: Phone, s: String) = p.run(s).let { assertFalse(it.second, it.first); it.second }

    @Test fun linksAndSettingsPagesOpenInOneStep() {
        val got = ArrayList<Pair<String, JsonObject>>()
        val f = FdsCommand({ t, a -> got.add(t to a); true to """{"launch_requested":true}""" })
        for (c in listOf("fds app link 'geo:0,0?q=a b'", "fds app link market://details?id=a.b --app com.x.y", "fds app settings 电池", "fds app settings")) assertTrue(c, f.run(c).first)
        assertEquals(listOf("device.open_link", "device.open_link", "device.open_settings", "device.open_settings"), got.map { it.first })
        assertEquals("""{"url":"geo:0,0?q=a b"}""", got[0].second.toString()); assertEquals("""{"url":"market://details?id=a.b","package":"com.x.y"}""", got[1].second.toString())
        assertEquals("""{"page":"battery"}""", got[2].second.toString()); assertEquals("""{"page":"main"}""", got[3].second.toString())
        for (c in listOf("fds app link abc", "fds app settings xyz", "fds app open https://a.com")) assertFalse(c, f.run(c).first); assertEquals(4, got.size)
    }

    @Test fun theWholeTidyingTaskIsOneMessage() {
        val p = Phone()
        val out = good(p, "fds file mkdir /sdcard/Download/命令测试/安装包 && fds file mv /sdcard/Download/命令测试/*.apk /sdcard/Download/命令测试/安装包/\nfds file ls /sdcard/Download/命令测试/安装包")
        assertTrue(out, out.contains("已移动 3 个到 /sdcard/Download/命令测试/安装包/：播放器_1.2(1).apk、播放器_1.2.apk、记事本_3.0.apk"))
        assertTrue(out, out.contains("（3 项）")); assertTrue("Download/命令测试/会议.txt" in p.fs)
    }

    @Test fun everyUsualWayToWriteAPathWorks() {
        for (s in listOf("/sdcard/Download/a.txt", "/storage/emulated/0/Download/a.txt", "手机:/Download/a.txt", "手机:Download/a.txt", "~/Download/a.txt", "Download/a.txt", "/Download/a.txt", "/sdcard//Download/./a.txt"))
            assertEquals(s, "/sdcard/Download/a.txt", FdsCommand.path(s))
        assertEquals("/sdcard", FdsCommand.path("/sdcard/")); assertEquals("/sdcard", FdsCommand.path("/"))
        for (s in listOf("/data/data/app.fds/x", "/etc/hosts", "/sdcard/../data", "Download/../../x", "/storage/ABCD-1234/x")) assertThrows(s, CommandError::class.java) { FdsCommand.path(s) }
    }

    @Test fun movingFollowsTheUsualRules() {
        val p = Phone(); val d = "/sdcard/Download/命令测试"
        assertEquals("已移动：$d/会议.txt → $d/会议2.txt", good(p, "fds file mv $d/会议.txt $d/会议2.txt"))
        good(p, "fds file mkdir $d/旧"); assertTrue(good(p, "fds file mv $d/会议2.txt $d/旧").contains("到 $d/旧/")); assertTrue("Download/命令测试/旧/会议2.txt" in p.fs)
        good(p, "fds file cp $d/记事本_3.0.apk $d/会议.txt"); assertTrue(bad(p, "fds file mv $d/播放器_1.2.apk $d/会议.txt").contains("已存在"))
        // 引号里的 * 是普通字符
        assertTrue(bad(p, "fds file mv '$d/*.apk' $d/旧/").contains("不存在"))
    }

    @Test fun replaceSaysHowToChangeEveryPlace() {
        val p = Phone(); val f = "/sdcard/Download/命令测试/会议.txt"; p.fs["Download/命令测试/会议.txt"] = "周三下午，下次周三"
        val why = bad(p, "fds file replace $f 周三 周四"); assertTrue(why, "出现了 2 次" in why && "--all" in why && "全部替换" !in why)
        assertTrue(good(p, "fds file replace $f 周三 周四 --all").endsWith("共 2 处")); assertEquals("周四下午，下次周四", p.fs["Download/命令测试/会议.txt"])
        // 写在前面、写了值、写两次
        good(p, "fds file replace --all $f 周四 周五"); assertTrue(bad(p, "fds file replace $f a b --all=1").contains("不用写值")); assertTrue(bad(p, "fds file replace $f a b --all --all").contains("写了两次"))
    }

    @Test fun drawnScreensAreReadFromThePicture() {
        val p = Phone(); val out = good(p, "fds screen tap 1 && fds screen tap 2 && fds screen ocr")
        assertTrue(out, "已点 1\n画面变了，用 fds screen ocr 看一眼。" in out && "已点 2（同上）" in out && out.endsWith("5,888  908,578")); assertFalse("read_image" in out)
        assertTrue("画面变了" in good(p, "fds screen tap 3")); p.cmd.readOnly = true; good(p, "fds screen ocr")
        assertTrue(good(p, "fds help wait").contains("例如：fds wait 3")); assertFalse("<动作>" in good(p, "fds help undo"))
    }

    @Test fun waitingForTheUsersAnswer() {
        val p = Phone(); p.cmd.readOnly = true
        assertEquals("commit：abc", good(p, "fds wait 3")); assertEquals("commit：abc", good(p, "fds wait #3")); assertTrue(bad(p, "fds wait 4").contains("没有这个请求"))
        assertTrue(bad(p, "fds wait 加载完成").contains("fds screen wait")); bad(p, "fds wait"); bad(p, "fds wait 4 && fds file ls /sdcard").let { assertTrue(it, "后面 1 条没有执行" in it) }; assertTrue(FdsCommand.help().contains("fds wait <编号>"))
    }

    @Test fun mistakesTeachTheRightCommand() {
        val p = Phone()
        assertTrue(bad(p, "fds ls /sdcard").contains("fds file ls")); assertTrue(bad(p, "fds flie ls").contains("是不是 file"))
        assertTrue(bad(p, "fds file lst /sdcard").contains("是不是 ls")); assertTrue(bad(p, "fds file mv /sdcard/a").contains("写法：fds file mv"))
        assertTrue(bad(p, "fds file ls /sdcard/我的 文件").contains("要加引号")); assertTrue(bad(p, "fds file ls --all /sdcard").contains("没有选项 --all"))
        assertTrue(bad(p, "fds file cat /sdcard/a | grep x").contains("不支持管道")); assertTrue(bad(p, "echo x > /sdcard/a").contains("fds file write"))
        assertTrue(bad(p, "fds file cat \"/sdcard/a").contains("引号未配对")); assertTrue(bad(p, "fds file write /sdcard/a.txt \"一\\n二\"").contains("<<'EOF'"))
        assertTrue(bad(p, "fds app open 微").contains("微信读书")); assertTrue(bad(p, "fds app open 支付").contains("fds app list"))
        assertTrue("写错的命令一步都不执行", p.calls.isEmpty())
        assertTrue(bad(p, "fds file cat /sdcard/Download/命令测试/会义.txt").contains("是不是：/sdcard/Download/命令测试/会议.txt"))
    }

    @Test fun aBadLineLaterStopsEverythingBeforeItStarts() { val p = Phone(); bad(p, "fds file rm /sdcard/Download/命令测试/会议.txt && fds file mvv a b"); assertTrue(p.calls.isEmpty()) }

    @Test fun badPathsAreCaughtBeforeTheFirstStep() {
        for (l in listOf("fds file mv /data/x /sdcard/a", "fds file rm /sdcard/../x", "fds file cp /sdcard/*/a.txt /sdcard/b/", "fds file mv /sdcard/a /sdcard/*")) {
            val p = Phone(); assertTrue(l, bad(p, "fds file mkdir /sdcard/x && $l").startsWith("没有执行")); assertTrue(l, p.calls.isEmpty()) }
    }

    @Test fun hintsNeverAskTheUser() {
        val p = Phone(); p.cmd.peek = FdsCommand.Port { _, _ -> false to "" }
        val out = bad(p, "fds file cat /sdcard/Download/命令测试/会义.txt"); assertFalse(out.contains("是不是")); assertEquals(listOf("doc.read"), p.tools())
    }

    @Test fun refusalStopsTheRestAndSaysWhatWasDone() {
        val p = Phone(); p.deny = "fs.delete"
        val out = bad(p, "fds file mkdir /sdcard/x && fds file rm /sdcard/Download/命令测试/会议.txt && fds file ls /sdcard")
        assertTrue(out, out.contains("已新建文件夹 /sdcard/x/") && out.contains("拒绝") && out.contains("后面 1 条没有执行")); assertEquals(listOf("fs.mkdir", "fs.delete"), p.tools())
        val q = Phone(); q.fs["Download/命令测试/目标/播放器_1.2.apk"] = "z"; q.fs["Download/命令测试/目标"] = null
        val half = bad(q, "fds file mv /sdcard/Download/命令测试/*.apk /sdcard/Download/命令测试/目标/"); assertTrue(half, half.contains("已移动：播放器_1.2(1).apk") && half.contains("还有 1 个没有处理"))
    }

    @Test fun multiLineContentIsKeptExactly() {
        val p = Phone(); good(p, "fds file write /sdcard/a.csv <<'EOF'\n类别,总额\n餐饮,\"1 && 2\" | \$x\n\n  缩进\nEOF\nfds file cat /sdcard/a.csv")
        assertEquals("类别,总额\n餐饮,\"1 && 2\" | \$x\n\n  缩进\n", p.fs["a.csv"])
        assertTrue(bad(p, "fds file write /sdcard/a <<EOF\nx").contains("EOF"))
    }

    @Test fun screenShowsNumbersAndTapsThem() {
        val p = Phone(); val out = good(p, "fds screen read")
        assertTrue(out, out.contains("#0 WLAN  switch，已打开") && out.contains("#1 关于手机") && out.contains("其他文字：设置"))
        good(p, "fds screen tap #1 && fds screen tap 540,1200 && fds screen tap \"3\" && fds screen tap WLAN --nth 2 && fds app open 设置")
        assertEquals("""[{"element":1},{"x":540,"y":1200},{"text":"3"},{"text":"WLAN","index":1},{"package":"com.android.settings"}]""", p.calls.drop(1).map { it.second }.toString().replace(" ", ""))
        assertTrue(bad(p, "fds screen wait 完成").contains("还没有「完成」"))
    }

    @Test fun existingFolderIsFineButAFileInTheWayIsNot() {
        val p = Phone(); assertTrue(good(p, "fds file mkdir -p /sdcard/Download/命令测试").contains("文件夹已存在"))
        assertTrue(bad(p, "fds file mkdir /sdcard/Download/命令测试/会议.txt").contains("同名文件"))
    }

    @Test fun listsShowRealPathsAndSizes() {
        val p = Phone(); assertEquals("找到 1 个：\n/sdcard/Download/发票.pdf  2.0 KB", good(p, "fds file find /sdcard *发票*"))
        assertTrue(good(p, "fds app list").contains("共 2 个，只列出前 1 个"))
        good(p, "fds file cat /sdcard/Download/命令测试/会议.txt"); assertEquals("doc.read", p.tools().last())
    }

    @Test fun theReadOnlyEntryNeverChangesAnything() {
        val changing = setOf("fs.write", "fs.edit", "fs.move", "fs.copy", "fs.delete", "fs.mkdir", "fs.open", "device.open_app", "screen.tap", "screen.tap_point", "screen.long_press", "screen.type_text",
            "screen.scroll", "screen.swipe", "screen.back", "screen.nav", "screen.capture")
        for (v in FdsCommand.VERBS) {
            val p = Phone(); p.cmd.readOnly = true; p.cmd.local = v.noun == "on"; p.cmd.apps = { listOf("设置" to "com.android.settings") }; val out = p.run(v.example)
            assertTrue(v.head, p.tools().none { it in changing }); assertTrue(v.head, p.calls.none { it.first == "undo" && it.second["action"]!!.jsonPrimitive.content != "list" })
            assertEquals(v.head, v.reads, !out.second.contains("会改动手机"))
        }
        val p = Phone(); p.cmd.readOnly = true; bad(p, "fds file ls /sdcard && fds file rm /sdcard/Download/命令测试/会议.txt"); assertTrue(p.calls.isEmpty()); good(p, "fds undo")
    }

    @Test fun duplicatesAreShownWithoutExtraSteps() {
        val c = FdsCommand({ _, _ -> true to """{"items":[{"name":"a(1).apk","dir":false,"bytes":5,"same_as":"a.apk"},{"name":"a.apk","dir":false,"bytes":5}]}""" })
        assertTrue(c.run("fds file ls").second.contains("a(1).apk  5 B（内容和 a.apk 完全相同）"))
        val out = good(Phone(), "fds file hash /sdcard/Download/命令测试/*.apk"); assertTrue(out, out.endsWith("内容完全相同：播放器_1.2(1).apk、播放器_1.2.apk")); assertEquals(4, out.lines().size)
        val dir = java.nio.file.Files.createTempDirectory("same").toFile(); fun f(n: String, t: String) = java.io.File(dir, n).apply { writeText(t) }
        val a = f("x.txt", "one"); val b = f("x(1).txt", "one"); val d = f("y.txt", "two"); f("空1", ""); f("空2", "")
        assertEquals(mapOf(b to "x.txt"), app.fds.tools.files.sameContent(dir.listFiles()!!.toList())); assertTrue(app.fds.tools.files.sameContent(listOf(a, b, d), cap = 5).isEmpty())
    }

    @Test fun hexUsesByteCursorInsteadOfFormattedTextLength() {
        val c = FdsCommand({ tool, args ->
            assertEquals("file.inspect", tool)
            assertEquals("12", args["entry"]!!.jsonPrimitive.content)
            if (args["offset"] == null) true to """{"hex":"00000000  00 01","offset":0,"count":2,"next_offset":2}"""
            else {
                assertEquals("2", args["offset"].toString())
                true to """{"hex":"00000002  02","offset":2,"count":1}"""
            }
        })
        val cmd = "fds file cat /sdcard/a.npk --entry 12"
        assertTrue(c.run(cmd).second.contains("--offset 2"))
        val first = Json.parseToJsonElement(c.run("$cmd --json").second).jsonObject
        assertEquals("2", first["next"].toString())
        val last = Json.parseToJsonElement(c.run("$cmd --offset 2 --json").second).jsonObject
        assertFalse("next" in last)
        assertTrue(last["text"]!!.jsonPrimitive.content.contains("00000002  02"))
    }

    @Test fun anyFileCanBeRead() {
        val seen = ArrayList<Pair<String, JsonObject>>(); val c = FdsCommand({ t, a -> seen.add(t to a); true to """{"text":"内容"}""" }); fun last(k: String) = seen.last().second[k]?.jsonPrimitive?.content
        for (x in listOf("a.npk", "a.7z", "a.tgz", "a.db")) { assertEquals(x, "内容", c.run("fds file cat /sdcard/$x").second); assertEquals(x, "file.inspect", seen.last().first) }
        c.run("fds file cat /sdcard/a.npk --entry 12"); assertEquals("12", last("entry")); c.run("fds file cat /sdcard/怪文件 --bytes 0,64"); assertEquals("file.inspect" to "0,64", seen.last().first to last("bytes"))
        c.run("fds file cat 安装包:com.a.b/assets/res.npk --entry ui/a.ktx"); assertEquals("device.apk_asset", seen.last().first); assertEquals(listOf("com.a.b", "assets/res.npk", "ui/a.ktx"), listOf("package", "path", "entry").map { last(it) })
        c.run("fds file cat 安装包:com.a.b --find npk"); assertEquals("device.apk_resources" to "npk", seen.last().first to last("query"))
    }

    @Test fun readingPicksTheRightToolForTheFormat() {
        val seen = ArrayList<Pair<String, JsonObject>>()
        val c = FdsCommand({ t, a -> seen.add(t to a); true to if (t == "doc.read") (if (a["query"] == null) """{"kind":"pdf","total_chars":3,"info":"第 7 到 9 页，共 20 页；接着读用 sheet=10","offset":0,"text":"正文"}""" else """{"snippets":["@3: 金额 12"]}""") else """{"path":"x"}""" })
        assertEquals("（第 7 到 9 页，共 20 页；接着读用 --page 10）\n正文\n（共 3 字，读到第 2 字。接着读加 --offset 2）", c.run("fds file cat /sdcard/a.pdf --page 7").second)
        assertEquals("@3: 金额 12", c.run("fds file cat /sdcard/a.csv --find=金额").second); c.run("fds file cat /sdcard/a.PNG"); c.run("fds file cat /sdcard/a.zip")
        assertEquals(listOf("doc.read", "doc.read", "image.view", "file.inspect"), seen.map { it.first }); assertEquals("7", seen[0].second["sheet"]!!.jsonPrimitive.content)
    }

    @Test fun bigFoldersAreReadToTheEnd() {
        val names = (1..450).map { "f%03d.txt".format(it) }
        val c = FdsCommand({ _, a -> val from = a["offset"]?.jsonPrimitive?.int ?: 0
            true to buildJsonObject { put("total", 450); put("items", buildJsonArray { names.drop(from).take(200).forEach { add(buildJsonObject { put("name", it); put("dir", false); put("bytes", 1) }) } }) }.toString() })
        val (ok, out) = c.run("fds file ls /sdcard/x"); assertTrue(ok); assertTrue(out.contains("（450 项）") && out.contains("f450.txt"))
    }

    @Test fun aStarSkipsTheTargetFolderItself() {
        val p = Phone(); good(p, "fds file mkdir /sdcard/Download/命令测试/全部"); val out = good(p, "fds file mv /sdcard/Download/命令测试/* /sdcard/Download/命令测试/全部/")
        assertTrue(out, out.contains("已移动 4 个")); assertTrue(p.calls.none { it.first == "fs.move" && it.second["from"]!!.jsonPrimitive.content.endsWith("/全部") })
        val dir = java.nio.file.Files.createTempDirectory("fds").toFile(); val inner = java.io.File(dir, "a/b")
        assertThrows(app.fds.core.tool.ToolException::class.java) { app.fds.tools.files.FsGuard.requireOutside(java.io.File(dir, "a"), inner) }
        app.fds.tools.files.FsGuard.requireOutside(java.io.File(dir, "a"), java.io.File(dir, "ab"))
    }

    @Test fun whatTheToolDidNotDoIsNotReportedAsDone() {
        fun one(json: String, line: String) = FdsCommand({ _, _ -> true to json }).apply { apps = { listOf("设置" to "com.android.settings") } }.run(line)
        assertEquals(false to "没有滚动：已经到头，或这一屏不能滚动。", one("""{"scrolled":false}""", "fds screen scroll"))
        assertTrue(one("""{"launch_requested":true,"verified":false}""", "fds app open 设置").second.contains("还没核实"))
        assertEquals("已请求打开 设置（com.android.settings）\n屏幕上要先选一项：原版、分身", one("""{"launch_requested":true,"verified":true,"needs_choice":true,"window_texts":["原版","分身"]}""", "fds app open 设置").second)
        val hidden = """{"withheld":true,"note":"画面里露出了通知"}"""
        for (l in listOf("fds screen read", "fds file ls", "fds undo", "fds file cat a.txt")) assertEquals(l, false, one(hidden, l).first)
        assertTrue(one(hidden, "fds screen read").second.contains("画面里露出了通知"))
    }

    @Test fun statusOnlyReads() {
        val p = Phone(); p.cmd.readOnly = true; assertEquals("【不正常】没有", good(p, "fds status")); assertEquals("【变化记录】全部", good(p, "fds status history")); assertEquals("【不正常】没有", good(p, "fds error"))
        assertEquals(setOf("fds.status"), p.tools().toSet()); assertTrue(bad(p, "fds status fix").contains("只能写 history"))
    }

    @Test fun undoListsFirstAndNeedsExplicitNumbers() {
        val p = Phone(); assertTrue(good(p, "fds undo").contains("#8 移动 a.apk")); assertEquals("list", p.calls.single().second["action"]!!.jsonPrimitive.content)
        assertEquals("#8 已撤回\n#7 已撤回", good(p, "fds undo 8 #7")); assertTrue(bad(p, "fds undo last").contains("不是编号"))
        assertEquals("#8 已撤回", good(p, "fds file undo 8"))
    }

    @Test fun timeLimitLeavesTheRestForNextTime() {
        var t = 0L; val p = Phone(); val c = FdsCommand(p::call) { t += 30_000; t }
        val (ok, out) = c.run("fds file ls /sdcard && fds file mkdir /sdcard/a && fds file mkdir /sdcard/b"); assertFalse(ok); assertTrue(out, out.contains("时间到了，还有 1 条没有执行")); assertEquals(2, p.calls.size)
        t = 0; val q = Phone(); val (_, half) = FdsCommand(q::call) { t += 30_000; t }.run("fds file mv /sdcard/Download/命令测试/*.apk /sdcard/安装包/")
        assertTrue(half, half.contains("已移动 2 个到 /sdcard/安装包/") && half.contains("还有 1 个没有处理，请接着发：/sdcard/Download/命令测试/记事本_3.0.apk"))
    }

    @Test fun askingThePersonToDoOneStep() {
        var answer = """{"done":true,"note":"x"}"""; val got = ArrayList<JsonObject>()
        fun cmd(inPhone: Boolean) = FdsCommand({ t, a -> assertEquals("user.help", t); got.add(a); true to answer }).apply { local = inPhone }
        assertTrue(cmd(true).run("fds user hand \"点一下圈住的图标\" --at 540,1200").first)
        assertEquals("""{"x":540,"y":1200,"request":"点一下圈住的图标","seconds":120}""", got.last().toString())
        cmd(true).run("fds user hand 输入密码 --at #3 --seconds 30"); assertEquals("""{"element":3,"request":"输入密码","seconds":30}""", got.last().toString())
        cmd(false).run("fds user hand 点登录 --at 登录 --seconds 150"); assertEquals("外部 AI 等不了那么久", """{"text":"登录","request":"点登录","seconds":40}""", got.last().toString())
        answer = """{"done":false,"note":"用户不想做这一步。"}"""; assertEquals(false to "用户不想做这一步。", cmd(true).run("fds user hand 点一下 && fds screen read"). let { it.first to it.second.lines().first { l -> !l.startsWith("$") } })
    }

    /** 交给另一台手机的那一段，拆开再拼回去意思不能变。 */
    @Test fun aCommandForAnotherPhoneArrivesUnchanged() {
        fun words(s: String) = CommandLine.split(s).map { l -> l.words.map { it.text } to l.body }
        for (c in listOf("fds screen tap 关于手机", "screen tap \"#3\"", "fds file write \"/sdcard/a b.txt\" \"it's \\\"好\\\" & | ; \$5\"", "fds file mv /sdcard/*.apk /sdcard/x/", "fds file write /sdcard/a.txt <<'EOF'\n第一行\nEOF2\n  第二行\nEOF", "sys pm disable-user --user 0 com.a.b")) {
            val got = ArrayList<String>(); val f = FdsCommand({ t, a -> assertEquals("remote.run", t); assertEquals("备用机", a["device"]!!.jsonPrimitive.content); got.add(a["command"]!!.jsonPrimitive.content); true to "{\"text\":\"好\"}" }).apply { local = true }
            assertEquals(c, true to "好", f.run("fds on 备用机 $c")); assertEquals(c, words(c), words(got.single()))
        }
        val p = Phone(); assertTrue("外部 AI 看不到也用不了", !p.run("fds on 备用机 screen read").first && p.calls.isEmpty() && "fds on" !in FdsCommand.help())
    }

    /** 命令只能翻译成已经归入权限类别的工具，否则会被 cage 整个拒绝。 */
    @Test fun everyCommandUsesAKnownToolAndItsOwnExample() {
        for (v in FdsCommand.VERBS) {
            val p = Phone(); p.cmd.local = v.noun == "on"; p.cmd.apps = { listOf("设置" to "com.android.settings") }
            p.run(v.example.replace("<编号>", "1"))
            assertFalse(v.head, p.run(v.example).second.startsWith("写法不对")); assertFalse(v.head, p.run(v.example).second.startsWith("没有执行"))
            for (t in p.tools()) assertTrue("$t from ${v.head}", t in ToolEffects.ids || t == "approval.result")
            assertTrue(good(p, ("fds ${v.noun} ${v.name}").trim() + " --help").contains(v.head))
        }
        assertTrue(FdsCommand.help().length < 2800)
    }

    /** import fds 拼出来的写法：引号里的 * 不当通配符，内容一字不差，长文件能一段段接着读。 */
    @Test fun whatThePythonLibraryWritesIsUnderstood() {
        val w = CommandLine.split("""fds file mv '/sdcard/it'"'"'s/'*'.apk' '/sdcard/a b/' --all --ms='5 6'""").single().words
        assertEquals(listOf("fds", "file", "mv", "/sdcard/it's/*.apk", "/sdcard/a b/", "--all", "--ms=5 6"), w.map { it.text }); assertFalse(w[3].quoted); assertTrue(w[4].quoted)
        var got: JsonObject? = null; val c = FdsCommand({ _, a -> got = a; true to """{"text":"你好","total_chars":5,"offset":0}""" }).apply { exact = true }
        assertTrue(c.run("fds file write '/sdcard/a' 'x\\ny'").first); assertEquals("x\\ny", got!!["content"]!!.jsonPrimitive.content)
        assertEquals("""{"text":"你好","next":2}""", c.run("fds file cat '/sdcard/a' --json").second)
    }

    @Test fun aSentenceNeedsNoQuotes() {
        val got = ArrayList<Pair<String, JsonObject>>()
        val f = FdsCommand({ t, a -> got.add(t to a); true to """{"typed":true,"now":"安卓 智能体","text":"页面没有换，用 browser.read","part":true,"moved":true,"appeared":true}""" })
        for (c in listOf("fds browser type 9 安卓 智能体", "fds browser type 9 \"安卓 智能体\"", "fds browser type [9] 安卓 '智能体'")) { assertTrue(c, f.run(c).first); assertEquals("""{"n":9,"text":"安卓 智能体"}""", got.last().second.toString()) }
        f.run("fds browser find 登录 按钮").let { assertTrue(it.second, it.first && "fds browser read" in it.second) }; assertEquals("browser.read" to """{"find":"登录 按钮"}""", got.last().let { it.first to it.second.toString() })
        f.run("fds browser read --find 登录"); assertEquals("""{"find":"登录"}""", got.last().second.toString()); assertTrue("翻了一屏" in f.run("fds browser go down").second)
        assertTrue(f.run("fds screen type 你好 世界").first); assertTrue("你好 世界" in got.last().second.toString())
        // 地址和文件名照旧要写清楚，不替他猜
        assertFalse(f.run("fds browser open a.com b.com").first); assertFalse(f.run("fds file cat /sdcard/a b.txt").first)
    }
}
