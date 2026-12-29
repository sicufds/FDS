package app.fds.core.plan

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.regex.Pattern

/**
 * 1.9.122：技能库（运行时 v3 第三层）。按计划做成一件事后，模型顺带给出「换个参数也能做」的技能；
 * 下次同类的话在本地匹配上，就不问模型直接按计划做。
 *
 * 模型写的东西一律当作不可信的候选：
 *  - 匹配规则受限（长度、不允许嵌套重复这类会卡死的写法），要匹配原句和正例、不能匹配反例；
 *  - 步骤只允许看和点（不能 call 任意工具），参数只能填进 {槽位}，类型和长度都校验；
 *  - 同时命中两个技能就不用技能（交给模型）；失败扣分，失败 2 次停用；
 *  - 每一步照样过安全闸。
 */
object Skills {
    class Skill(
        val id: String,
        val match: String,
        val slots: Map<String, String>,
        val steps: JsonArray,
        val answer: String,
        val goal: String,
        var ok: Int = 0,
        var fail: Int = 0
    ) {
        val active get() = ok >= 2 && fail < 2
        val disabled get() = fail >= 2
    }

    class Hit(val skill: Skill, val vars: Map<String, String>)

    /** 技能里允许的步骤：只看和点，没有任意工具调用。 */
    val SAFE_OPS = setOf("open", "tap", "type", "keys", "scroll", "back", "wait", "expect", "assert", "read", "set", "if_seen", "loop")
    private val SLOT_TYPES = setOf("int", "number", "word", "text")
    private const val MAX = 50

    /** 校验模型给的技能。返回问题（null = 通过）。 */
    fun check(spec: JsonObject, original: String): String? {
        val match = str(spec, "match")
        if (match.isEmpty() || match.length > 400) return "匹配规则为空或过长"
        if (Regex("[+*}]\\)[+*{]").containsMatchIn(match) || match.count { it == '{' } > 4) return "匹配规则里有嵌套重复，可能卡死"
        val p = try { Pattern.compile(match) } catch (e: Exception) { return "匹配规则格式错误" }
        val names = slotNames(match)
        val slots = slotsOf(spec)
        if (names.toSet() != slots.keys) return "匹配规则中的槽位与 slots 不一致"
        if (slots.values.any { it !in SLOT_TYPES }) return "槽位类型只能是 int/number/word/text"
        if (extract(p, names, slots, original) == null) return "匹配规则无法匹配用户原话"
        val pos = list(spec, "pos")
        val neg = list(spec, "neg")
        if (pos.isEmpty() || neg.isEmpty()) return "要给至少一个正例和一个反例"
        if (pos.any { extract(p, names, slots, it) == null }) return "存在未匹配的正例"
        if (neg.any { p.matcher(it).find() }) return "存在被匹配的反例（规则过宽）"
        val steps = spec["steps"] as? JsonArray ?: return "没有 steps"
        if (steps.isEmpty() || steps.size > 30) return "步骤数不对"
        if (!allSafe(steps)) return "技能里只能有看和点的步骤（不能 call）"
        return null
    }

    private fun allSafe(steps: JsonArray): Boolean = steps.all { el ->
        val o = el as? JsonObject ?: return@all false
        val op = (o["do"] as? JsonPrimitive)?.contentOrNull ?: ""
        op in SAFE_OPS && listOf("then", "else", "steps").all { k -> (o[k] as? JsonArray)?.let { allSafe(it) } ?: true }
    }

    fun slotNames(match: String): List<String> = Regex("\\(\\?<([a-zA-Z][a-zA-Z0-9]*)>").findAll(match).map { it.groupValues[1] }.toList()

    /** 按规则从一句话里抠出参数，并校验类型和长度；不合格返回 null。 */
    fun extract(p: Pattern, names: List<String>, types: Map<String, String>, text: String): Map<String, String>? {
        val m = p.matcher(text)
        if (!m.find()) return null
        val out = LinkedHashMap<String, String>()
        for (n in names) {
            val v = (try { m.group(n) } catch (e: Exception) { null })?.trim() ?: return null
            if (v.isEmpty() || v.length > 30 || v.contains('\n') || v.contains('{') || v.contains('}')) return null
            when (types[n]) {
                "int" -> if (!Regex("-?\\d{1,12}").matches(v)) return null
                "number" -> if (!Regex("-?\\d{1,12}(\\.\\d{1,8})?").matches(v)) return null
                "word" -> if (!Regex("[\\p{L}\\p{N} _-]{1,20}").matches(v)) return null
            }
            out[n] = v
        }
        return out
    }

    // ---------- FDS 自己提炼（不靠模型记得教） ----------

    /**
     * 1.9.123：计划做成了、模型又没给 skill 时，FDS 自己提炼：用户原话里的数字如果在计划里出现过
     * （整个出现，或在 keys 里拆成一个个键），就把它们换成空位。匹配规则 = 原话原样，只有数字可变。
     * 没有可变的部分就不提炼（一字不差的重复由旧「配方」管）。结果仍要过 check。
     */
    fun autoSpec(text: String, plan: JsonObject): JsonObject? {
        val steps = plan["steps"] as? JsonArray ?: return null
        val nums = Regex("\\d+").findAll(text).map { it.value }.distinct().take(4).toList()
        if (nums.isEmpty()) return null
        var cur: JsonArray = steps
        val used = ArrayList<Pair<String, String>>()  // 数字 → 槽位名
        for ((i, n) in nums.withIndex()) {
            val slot = "n" + (i + 1)
            val next = replaceNum(cur, n, "{" + slot + "}")
            if (next.toString() != cur.toString()) { cur = next; used.add(n to slot) }
        }
        if (used.isEmpty()) return null
        // 原话→匹配规则：其余文字原样（空白随意），用到的数字换成 (?<nX>\d+)
        val slotOf = used.toMap()
        val sb = StringBuilder()
        var last = 0
        for (m in Regex("\\d+|\\s+").findAll(text)) {
            if (m.range.first > last) sb.append(Pattern.quote(text.substring(last, m.range.first)))
            sb.append(when {
                m.value.isBlank() -> "\\s*"
                slotOf[m.value] != null -> "(?<" + slotOf[m.value] + ">\\d+)"
                else -> Pattern.quote(m.value)
            })
            last = m.range.last + 1
        }
        if (last < text.length) sb.append(Pattern.quote(text.substring(last)))
        val match = sb.toString()
        if (match.length > 400) return null
        val other = listOf("7", "8", "9", "6")
        var pos = text
        for ((k, p) in used.withIndex()) pos = pos.replace(p.first, other[k])
        return buildJsonObject {
            put("match", match)
            put("slots", buildJsonObject { for ((_, s) in used) put(s, "int") })
            put("pos", buildJsonArray { add(JsonPrimitive(pos)) })
            put("neg", buildJsonArray { add(JsonPrimitive("打开设置")); add(JsonPrimitive("今天天气怎么样")) })
            put("steps", cur)
            put("answer", used.fold((plan["answer"] as? JsonPrimitive)?.contentOrNull ?: "") { a, (n, s) ->
                a.replace(Regex("(?<!\\d)" + n + "(?!\\d)"), "{" + s + "}")
            })
        }
    }

    /** 把计划里的某个数字换成空位：字符串里的整个数字，或 keys 里连着拆开的一串数字键。 */
    private fun replaceNum(arr: JsonArray, n: String, slot: String): JsonArray = JsonArray(arr.map { el ->
        val o = el as? JsonObject ?: return@map el
        JsonObject(o.mapValues { (k, v) ->
            when {
                k == "keys" && v is JsonArray -> {
                    val keys = v.map { (it as? JsonPrimitive)?.contentOrNull ?: "" }
                    val digits = n.map { it.toString() }
                    val out = ArrayList<String>()
                    var i = 0
                    var done = false
                    while (i < keys.size) {
                        if (!done && n.length > 1 && i + digits.size <= keys.size && keys.subList(i, i + digits.size) == digits) {
                            out.add(slot); i += digits.size; done = true
                        } else if (!done && keys[i] == n) { out.add(slot); i++; done = true } else { out.add(keys[i]); i++ }
                    }
                    JsonArray(out.map { JsonPrimitive(it) })
                }
                v is JsonArray -> replaceNum(v, n, slot)
                v is JsonPrimitive && v.isString && k != "do" && k != "pattern" ->
                    JsonPrimitive(v.content.replace(Regex("(?<!\\d)" + n + "(?!\\d)"), slot))
                else -> v
            }
        })
    })

    /**
     * 1.9.124：技能里的读取规则常常照第一次的答案写死了位数（564 → \d{3}），换个数就读不到（1,278）。
     * 重放时把限定位数的数字规则放宽成「任意位数、可带逗号和小数点」。
     */
    fun relax(steps: JsonArray): JsonArray = JsonArray(steps.map { el ->
        val o = el as? JsonObject ?: return@map el
        JsonObject(o.mapValues { (k, v) ->
            when {
                k == "pattern" && v is JsonPrimitive && v.isString -> JsonPrimitive(relaxPattern(v.content))
                v is JsonArray -> relax(v)
                else -> v
            }
        })
    })

    fun relaxPattern(p: String): String =
        p.replace(Regex("\\\\d\\{\\d+(,\\d*)?\\}"), "[\\\\d,.]+")
            .replace(Regex("\\[\\\\d\\](\\{\\d+(,\\d*)?\\})"), "[\\\\d,.]+")

    /** 存着的技能是否仍符合规则（不重跑正反例，只查结构和安全边界）。 */
    fun validStored(s: Skill): Boolean {
        if (s.match.isEmpty() || s.match.length > 400) return false
        if (Regex("[+*}]\\)[+*{]").containsMatchIn(s.match)) return false
        if (try { Pattern.compile(s.match); false } catch (e: Exception) { true }) return false
        if (slotNames(s.match).toSet() != s.slots.keys || s.slots.values.any { it !in SLOT_TYPES }) return false
        if (s.steps.isEmpty() || s.steps.size > 30 || !allSafe(s.steps)) return false
        return true
    }

    // ---------- 存取 ----------

    fun load(json: String?): MutableList<Skill> = try {
        (Json.parseToJsonElement(json ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Skill(str(o, "id"), str(o, "match"), slotsOf(o), o["steps"] as? JsonArray ?: return@mapNotNull null,
                str(o, "answer"), str(o, "goal"), (o["ok"] as? JsonPrimitive)?.intOrNull ?: 0, (o["fail"] as? JsonPrimitive)?.intOrNull ?: 0)
        }.filter { validStored(it) }.toMutableList()  // 1.9.125：从磁盘读回来的也重新校验（文件可能被改过、规则可能变严了）
    } catch (e: Exception) { ArrayList() }

    fun save(list: List<Skill>): String = buildJsonArray {
        for (s in list.takeLast(MAX)) add(buildJsonObject {
            put("id", s.id); put("match", s.match); put("answer", s.answer); put("goal", s.goal)
            put("slots", buildJsonObject { for ((k, v) in s.slots) put(k, v) })
            put("steps", s.steps); put("ok", s.ok); put("fail", s.fail)
        })
    }.toString()

    /** 把校验通过的候选加进库（同样的规则只留一份）；做成的这一次算成功 1 次。 */
    fun add(list: MutableList<Skill>, spec: JsonObject, original: String): Skill {
        list.removeAll { it.match == str(spec, "match") }
        val s = Skill("sk" + System.currentTimeMillis().toString(36), str(spec, "match"), slotsOf(spec), spec["steps"] as JsonArray,
            str(spec, "answer"), original.take(200), ok = 1)
        list.add(s)
        return s
    }

    /** 本地匹配：只有恰好一个没停用的技能命中、参数都合格时才用。 */
    fun match(list: List<Skill>, text: String): Hit? {
        val hits = list.filter { !it.disabled }.mapNotNull { s ->
            val p = try { Pattern.compile(s.match) } catch (e: Exception) { return@mapNotNull null }
            extract(p, slotNames(s.match), s.slots, text)?.let { Hit(s, it) }
        }
        return hits.singleOrNull()
    }

    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
    private fun list(o: JsonObject, k: String): List<String> = (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
    private fun slotsOf(o: JsonObject): Map<String, String> =
        (o["slots"] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: "text" } ?: emptyMap()
}
