package app.fds.core.plan

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 1.9.119：计划执行器（FDS 运行时 v3 的第一块）。
 *
 * 模型一次写出整份计划（声明式 JSON，不是代码），这里在手机上一步步执行、每步核对；
 * 每一步都交给 [call]（即任务循环里原有的工具执行），安全闸、批准、撤回、日志一律照旧。
 * 做不下去时返回「第几步、期望什么、屏幕上实际有什么」，让模型只重新规划剩下的步骤。
 *
 * 步骤（do）：open app | tap target [by=text|element] [index] | type text | keys [..] | scroll dir [until] [max] | back |
 *   wait appears|gone [timeout] | expect any [timeout]（等一会儿，没等到只记下）| assert any [timeout]（必须成立）|
 *   read pattern into | set var value | if_seen text then [else] | loop steps until [max] | call tool args
 * 每步可带：optional（失败不算错）、retry（再试几次）。字符串里的 {变量} 会替换成 read/set 得到的值。
 */
class PlanRunner(
    /** 执行一个工具，返回任务循环里的结果文字（{"ok":true,"data":{…}} 或 {"ok":false,…}）。 */
    private val call: (String, JsonObject) -> String,
    private val isCancelled: () -> Boolean = { false },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val onStep: (String) -> Unit = {},
    private val maxSteps: Int = 80,
    /** 技能重放时从用户原话里抠出的参数。 */
    initVars: Map<String, String> = emptyMap()
) {
    /**
     * kind（1.9.125）：not_found = 确定没执行（没找到目标、没看到文字），可以重试；
     * denied = 被拒、被拦、被停，不重试、optional 也不能跳过；
     * refused = 权限申请没有通过，停在这里交回 AI；
     * wrong = 写法不对，确定没执行：照原样重试没有用，交回 AI 改正；
     * unknown = 结果不确定（超时、只完成一部分），不重试，免得把同一个动作做两遍。
     */
    class Fail(val step: String, val expected: String, val why: String, val kind: String = "not_found", val far: Boolean = false) : Exception(why)

    private val WAIT_KEYS = setOf("do", "text", "appears", "gone", "timeout", "optional", "retry", "id", "note", "why")

    val vars = LinkedHashMap<String, String>(initVars)
    /** count：动过几次手，只用来防止没完没了；done：真正做完的。 */
    private var count = 0; private var done = 0
    private val notes = ArrayList<String>()
    /** 计划里直接调用的工具返回了什么。AI 写答复时还没执行，必须能看到真实结果。 */
    private val results = ArrayList<String>()
    private var lastIndex = ""

    fun run(plan: JsonObject): JsonObject {
        val steps = plan["steps"] as? JsonArray ?: return buildJsonObject {
            put("ok", false); put("error", "计划里没有 steps")
        }
        return try {
            check(steps, "")
            runSteps(steps, "")
            buildJsonObject {
                put("ok", true)
                put("steps_done", done); if (count > done) put("steps_tried", count)
                put("answer", fill(str(plan, "answer")))
                put("vars", buildJsonObject { for ((k, v) in vars) put(k, v) })
                if (results.isNotEmpty()) put("results", buildJsonArray { results.forEach { add(JsonPrimitive(it)) } })
                if (notes.isNotEmpty()) put("notes", buildJsonArray { notes.forEach { add(JsonPrimitive(it)) } })
            }
        } catch (f: Fail) {
            buildJsonObject {
                put("ok", false)
                put("failed_step", f.step)
                put("expected", f.expected)
                put("why", f.why)
                put("kind", f.kind)
                put("steps_done", done); if (count > done) put("steps_tried", count)
                // 在另一台手机上做的步骤，这台的画面没有关系，给了反而误导
                put("screen_now", if (f.far || f.kind == "denied" || f.kind == "refused") "" else try { screenText().take(1200) } catch (e: Exception) { "" })
                put("vars", buildJsonObject { for ((k, v) in vars) put(k, v) })
                put("next", if (f.far) "这一步是在另一台手机上做的。按 why 改正，再只为剩下的步骤写一份新计划（已做完的不要重做）。" else "先看 screen_now 里现在屏幕上有什么，再只为剩下的步骤写一份新计划（已做完的不要重做）。")
            }
        }
    }

    /** 断言等的是哪些字。写成 text 也认。 */
    private fun wanted(s: JsonObject) = (list(s, "any") + list(s, "text")).filter { it.isNotBlank() }

    /** 动手之前先把整份计划看一遍：写错的一步都不做，免得做到一半才发现，或者把空条件当成「看到了」。 */
    private fun check(steps: JsonArray, path: String) {
        for ((i, el) in steps.withIndex()) {
            val id = if (path.isEmpty()) (i + 1).toString() else "$path.${i + 1}"
            fun bad(want: String, why: String): Nothing = throw Fail(id, want, "$why。尚未执行任何步骤", "wrong")
            val s = el as? JsonObject ?: bad("每一步写成 {\"do\":…}", "这一步不是对象")
            fun has(vararg k: String) = k.any { str(s, it).isNotBlank() }
            when (val op = str(s, "do")) {
                "open" -> if (!has("app")) bad("open 写 app", "未写应用名")
                "tap" -> if (!has("target", "text")) bad("tap 写 target", "未写要点击的内容")
                "type" -> if ("text" !in s) bad("type 写 text", "未写要输入的文字")
                "keys" -> if ((s["keys"] as? JsonArray).isNullOrEmpty()) bad("keys 写成列表", "未写要按的键")
                "expect", "assert" -> if (wanted(s).isEmpty()) bad("$op 写 any（屏幕上应出现的文字）", "没有可核对的内容")
                "wait" -> (s.keys - WAIT_KEYS).let { odd -> if (odd.isNotEmpty()) bad("wait 写 text（等它出现）或 gone（等它消失），以及 timeout", "等待条件无法识别：" + odd.joinToString("、"))
                    if (!has("text", "appears", "gone") && listOf("text", "appears", "gone").any { it in s }) bad("wait 写 text 或 gone", "等待条件无法识别：内容为空") }
                "if_seen" -> { if (!has("text")) bad("if_seen 写 text", "没有判断条件"); if (s["then"] !is JsonArray && s["else"] !is JsonArray) bad("if_seen 写 then 或 else", "没有要执行的步骤")
                    (s["then"] as? JsonArray)?.let { check(it, id) }; (s["else"] as? JsonArray)?.let { check(it, id) } }
                "loop" -> check(s["steps"] as? JsonArray ?: bad("loop 写 steps", "没有 steps"), id)
                "call" -> if (!has("tool") || str(s, "tool") == "plan.run") bad("call 写 tool", "工具名不对")
                "back", "scroll", "read", "set" -> { }
                else -> bad("认识的步骤", "不认识的步骤 do=$op")
            }
        }
    }

    private fun runSteps(steps: JsonArray, path: String) {
        for ((i, el) in steps.withIndex()) {
            val s = el as JsonObject
            val id = if (path.isEmpty()) (i + 1).toString() else "$path.${i + 1}"
            lastIndex = id
            if (isCancelled()) throw Fail(id, "", "用户停止了任务")
            if (++count > maxSteps) throw Fail(id, "", "计划过长（超过 $maxSteps 步），已停下")
            val tries = 1 + ((s["retry"] as? JsonPrimitive)?.intOrNull ?: defaultRetry(str(s, "do"))).coerceIn(0, 3)
            val optional = (s["optional"] as? JsonPrimitive)?.contentOrNull == "true"
            var last: Fail? = null
            for (t in 0 until tries) {
                try {
                    one(s, id)
                    last = null; done++
                    break
                } catch (f: Fail) {
                    last = f
                    if (f.kind != "not_found") break  // 被拦/结果不确定：不重试
                    if (t < tries - 1) sleep(700)
                }
            }
            if (last != null) {
                if (optional && last.kind != "denied" && last.kind != "refused") notes.add("第 $id 步未完成（可省略）：" + last.why) else throw last
            }
        }
    }

    private fun defaultRetry(op: String) = when (op) { "tap", "open" -> 1; else -> 0 }

    private fun one(s: JsonObject, id: String) {
        val op = str(s, "do")
        onStep("计划第 $id 步：" + describe(s))
        when (op) {
            "open" -> open(fill(str(s, "app")), id)
            "tap" -> {
                val target = fill(str(s, "target").ifEmpty { str(s, "text") })
                val by = str(s, "by")
                val args = buildJsonObject {
                    if (by == "element") put("element", target.toIntOrNull() ?: 0) else put("text", target)
                    (s["index"] as? JsonPrimitive)?.intOrNull?.let { put("index", it) }
                }
                need("screen.tap", args, id, "点击「$target」")
            }
            "type" -> need("screen.type_text", buildJsonObject { put("text", fill(str(s, "text"))) }, id, "输入文字")
            "keys" -> need("screen.tap_keys", buildJsonObject {
                put("keys", buildJsonArray {
                    (s["keys"] as? JsonArray)?.forEach { k ->
                        val raw = (k as? JsonPrimitive)?.contentOrNull ?: ""
                        val v = fill(raw)
                        // 技能里写 {a}，填进 38 这样的多位数就拆成一个个键
                        if (v != raw && Regex("-?[0-9.]{2,}").matches(v)) v.forEach { c -> add(JsonPrimitive(c.toString())) } else add(JsonPrimitive(v))
                    }
                })
            }, id, "连按几个键")
            "back" -> need("screen.back", JsonObject(emptyMap()), id, "返回")
            "scroll" -> {
                val until = fill(str(s, "until"))
                val max = ((s["max"] as? JsonPrimitive)?.intOrNull ?: 6).coerceIn(1, 15)
                val dir = str(s, "dir").ifEmpty { "down" }
                if (until.isEmpty()) { need("screen.scroll", buildJsonObject { put("direction", dir) }, id, "滚动"); return }
                for (k in 0 until max) {
                    if (screenText().contains(until)) return
                    need("screen.scroll", buildJsonObject { put("direction", dir) }, id, "滚动")
                }
                if (!screenText().contains(until)) throw Fail(id, "滚动后看到「$until」", "滚了 $max 次尚未看到")
            }
            "wait" -> {
                // 提示里写的是 wait{text}：和 appears 一个意思。认不出的条件要报错，不能当成「画面不动就行」
                val appears = str(s, "appears").ifEmpty { str(s, "text") }; val gone = str(s, "gone")
                val odd = s.keys - WAIT_KEYS
                if (appears.isEmpty() && gone.isEmpty() && (odd.isNotEmpty() || listOf("appears", "text", "gone").any { it in s }))
                    throw Fail(id, "wait 写 text（等它出现）或 gone（等它消失），以及 timeout", "等待条件无法识别：" + (odd.ifEmpty { listOf("内容为空") }).joinToString("、"), "wrong")
                val args = buildJsonObject {
                    if (appears.isNotEmpty()) put("appears", fill(appears))
                    if (gone.isNotEmpty()) put("gone", fill(gone))
                    put("timeout", ((s["timeout"] as? JsonPrimitive)?.intOrNull ?: 10).coerceIn(3, 60))
                }
                val out = need("screen.wait_for", args, id, "等屏幕变化")
                if (data(out)?.get("met")?.let { (it as? JsonPrimitive)?.contentOrNull } == "false")
                    throw Fail(id, "等到 " + args.toString(), "超时了尚未等到")
            }
            "expect", "assert" -> {
                val any = wanted(s).map { fill(it) }
                val timeoutMs = (((s["timeout"] as? JsonPrimitive)?.intOrNull ?: 3).coerceIn(1, 30)) * 1000L
                if (!seen(any, timeoutMs)) {
                    if (op == "assert") throw Fail(id, "屏幕上有：" + any.joinToString(" / "), "未看到")
                    notes.add("第 $id 步未看到：" + any.joinToString(" / "))
                }
            }
            "read" -> {
                val into = str(s, "into").ifEmpty { "result" }
                val pattern = str(s, "pattern")
                val rx = if (pattern.isEmpty()) null else try { Regex(pattern) } catch (e: Exception) { throw Fail(id, "正则可用", "pattern 格式错误：" + (e.message ?: "").take(80)) }
                fun pickFrom(text: String): String? = if (rx == null) text.take(2000).ifBlank { null } else
                    rx.find(text)?.let { m -> if (m.groupValues.size > 1) m.groupValues[1] else m.value }
                // 1.9.120：读屏读不到（计算器显示屏、游戏这类自己画的字）就截图识字再找一次，不回头问 AI
                var blind: Fail? = null
                val v = (try { pickFrom(screenText()) } catch (f: Fail) { blind = f; null }) ?: ocrText().let { t -> if (t == null) blind?.let { throw it }; t?.let(::pickFrom) }
                if (v == null) throw Fail(id, "屏幕上有符合 $pattern 的字（读屏和截图识字都试过）", "未找到")
                vars[into] = v.trim()
            }
            "set" -> vars[str(s, "var").ifEmpty { "x" }] = fill(str(s, "value"))
            "if_seen" -> {
                val text = fill(str(s, "text"))
                val branch = if (screenText().contains(text)) s["then"] else s["else"]
                (branch as? JsonArray)?.let { runSteps(it, id) }
            }
            "loop" -> {
                val body = s["steps"] as? JsonArray ?: throw Fail(id, "loop 里有 steps", "没有 steps")
                val until = fill(str(s, "until"))
                val max = ((s["max"] as? JsonPrimitive)?.intOrNull ?: 5).coerceIn(1, 20)
                for (k in 0 until max) {
                    if (until.isNotEmpty() && screenText().contains(until)) return
                    runSteps(body, "$id#${k + 1}")
                }
                if (until.isNotEmpty() && !screenText().contains(until)) throw Fail(id, "循环到看见「$until」", "做了 $max 轮尚未看到")
            }
            "call" -> {
                val tool = str(s, "tool")
                if (tool.isEmpty() || tool == "plan.run") throw Fail(id, "有效的工具名", "工具名不对")
                val args = (s["args"] as? JsonObject)?.let { fillObj(it) } ?: JsonObject(emptyMap())
                val out = need(tool, args, id, "调用 $tool")
                if (tool == "trust.request" && (data(out)?.get("granted") as? JsonPrimitive)?.contentOrNull != "true")
                    throw Fail(id, "用户同意申请", (data(out)?.get("note") as? JsonPrimitive)?.contentOrNull ?: "申请未通过", "refused")
                if (results.size < 10) results.add("第 $id 步 $tool：" + (data(out)?.toString() ?: out).take(300))
                str(s, "into").takeIf { it.isNotEmpty() }?.let { vars[it] = (data(out)?.toString() ?: out).take(1500) }
            }
            else -> throw Fail(id, "认识的步骤", "不认识的步骤 do=$op")
        }
    }

    private fun open(app: String, id: String) {
        if (app.isEmpty()) throw Fail(id, "应用名", "未指定要打开的应用")
        val wantsClone = Regex("(?i)(分身|双开|clone)").containsMatchIn(app)
        val base = app.replace(Regex("(?i)(分身|双开|clone|原版)"), "").trim(' ', '（', '）', '(', ')')
        val args = if (!wantsClone && Regex("^[a-zA-Z][\\w]*(\\.[\\w]+)+$").matches(app)) {
            buildJsonObject { put("package", app) }
        } else {
            val out = need("device.list_apps", buildJsonObject { put("query", app) }, id, "找到应用「$app」")
            val apps = (data(out)?.get("apps") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            fun v(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val candidates = apps.filter { (v(it, "twin") == "true") == wantsClone }
            val exact = candidates.filter { v(it, "label").equals(app, true) ||
                v(it, "base_label").equals(base, true) || v(it, "package").equals(base, true) }
            val row = (if (exact.isNotEmpty()) exact.singleOrNull() else candidates.singleOrNull())
                ?: throw Fail(id, "明确的应用实例", "未找到唯一的「$app」实例；不能用同名应用或原版替代", "denied")
            val pkg = v(row, "package").takeIf { it.isNotBlank() }
                ?: throw Fail(id, "有效的应用包名", "应用列表没有包名", "denied")
            buildJsonObject {
                put("package", pkg)
                v(row, "instance_id").takeIf { it.isNotBlank() }?.let { put("instance_id", it) }
                if (wantsClone) put("twin", true)
            }
        }
        need("device.open_app", args, id, "打开 $app")
    }

    /** 执行一个工具，失败就抛 Fail。 */
    private fun need(tool: String, args: JsonObject, id: String, what: String): String {
        val out = call(tool, args)
        val o = parse(out)
        val ok = (o?.get("ok") as? JsonPrimitive)?.contentOrNull == "true"
        if (!ok) {
            val code = (o?.get("code") as? JsonPrimitive)?.contentOrNull ?: ""
            val msg = (o?.get("message") as? JsonPrimitive)?.contentOrNull ?: code.ifEmpty { out.take(160) }
            throw Fail(id, what, msg, kindOf(code, msg), tool == "remote.run")
        }
        if (tool == "device.open_app" && (data(out)?.get("instance_requires_verification") as? JsonPrimitive)?.contentOrNull == "true" &&
            (data(out)?.get("instance_verified") as? JsonPrimitive)?.contentOrNull != "true")
            throw Fail(id, "已核验的应用实例", "已请求启动，但前台实例还未确认；不要继续自动操作或重试", "denied")
        // 连按键只完成了一部分：不算成功，也不重试（不知道按到哪了）
        if ((data(out)?.get("all_done") as? JsonPrimitive)?.contentOrNull == "false")
            throw Fail(id, what, "只完成了一部分：" + ((data(out)?.get("pressed") as? JsonPrimitive)?.contentOrNull ?: "").take(80), "unknown")
        return out
    }

    /** 把工具的失败归类（见 Fail.kind）。 */
    private fun kindOf(code: String, msg: String): String = when {
        code in setOf("denied_by_user", "target_not_allowed", "cancelled", "pending_approval", "unknown_tool", "capability_unavailable") -> "denied"
        msg.contains("停止") || msg.contains("硬禁令") -> "denied"
        code == "target_not_found" -> "not_found"
        code == "invalid_arguments" -> "wrong"
        else -> "unknown"
    }

    private fun seen(any: List<String>, timeoutMs: Long): Boolean {
        var waited = 0L
        while (true) {
            var blind: Fail? = null
            val t = try { screenText() } catch (f: Fail) { blind = f; "" }
            if (any.any { t.contains(it) }) return true
            if (waited >= timeoutMs) { blind?.let { throw it }; return false }
            sleep(500); waited += 500
        }
    }

    private fun screenText(): String {
        var out = call("screen.read", JsonObject(emptyMap()))
        if (failed(out)) { sleep(700); out = call("screen.read", JsonObject(emptyMap())) }
        if (failed(out)) throw Fail(lastIndex, "能读到屏幕", "读屏失败，无法判断屏幕上有没有：" + ((parse(out)?.get("message") as? JsonPrimitive)?.contentOrNull ?: "没有结果").take(120), "unknown")
        val d = data(out) ?: return ""
        val texts = d["texts"] as? JsonArray
        return texts?.joinToString("\n") { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() } ?: d.toString()
    }

    /** 没看见和没能看是两回事：没能看的时候，靠它做的判断都不算数。 */
    private fun failed(out: String) = parse(out).let { it == null || (it["ok"] as? JsonPrimitive)?.contentOrNull == "false" }

    /** 截图识字的文字（从上到下）；没能识别返回空。 */
    private fun ocrText(): String? {
        val out = call("screen.read_image", JsonObject(emptyMap())); if (failed(out)) return null
        val items = data(out)?.get("items") as? JsonArray ?: return ""
        return items.joinToString("\n") { (((it as? JsonObject)?.get("text")) as? JsonPrimitive)?.contentOrNull ?: "" }
    }

    private fun parse(s: String): JsonObject? = try { Json.parseToJsonElement(s.substringBefore("\n【")) as? JsonObject } catch (e: Exception) { null }
    private fun data(s: String): JsonObject? = parse(s)?.let { (it["data"] as? JsonObject) ?: it }

    private fun str(o: JsonObject, k: String): String = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
    private fun list(o: JsonObject, k: String): List<String> = when (val v = o[k]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(v.contentOrNull)
        else -> emptyList()
    }

    fun fill(t: String): String = Regex("\\{(\\w+)\\}").replace(t) { m -> vars[m.groupValues[1]] ?: m.value }

    private fun fillObj(o: JsonObject): JsonObject = JsonObject(o.mapValues { (_, v) -> fillEl(v) })
    private fun fillEl(e: JsonElement): JsonElement = when (e) {
        is JsonPrimitive -> if (e.isString) JsonPrimitive(fill(e.content)) else e
        is JsonObject -> fillObj(e)
        is JsonArray -> JsonArray(e.map { fillEl(it) })
        else -> e
    }

    private fun describe(s: JsonObject): String {
        val op = str(s, "do")
        val what = listOf("app", "target", "text", "appears", "until", "tool").firstNotNullOfOrNull { k -> str(s, k).takeIf { it.isNotEmpty() } } ?: ""
        return (op + " " + fill(what)).trim().take(60)
    }
}
