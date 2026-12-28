package app.fds

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Long-term memory kept on the phone.
 *  - RULE ("iron rule"): written ONLY by the user. The AI can neither add, change nor delete them.
 *  - FACT: habits and preferences. The AI may add them (rate limited, no sensitive data) and delete them.
 * Memory can never change permissions or safety rules: those live in code.
 */
class MemoryStore(
    private var file: File,
    /** 不为空时：铁律存在这个共享文件里（所有角色共用），file 只放当前角色的事实。为空时保持老的单文件行为。 */
    private val rulesFile: File? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    enum class Kind { RULE, FACT }

    data class Entry(val id: Int, val kind: Kind, val text: String, val source: String, val timeMs: Long)

    enum class AddResult { OK, DUPLICATE, TOO_LONG, EMPTY, SENSITIVE, RATE_LIMITED, FULL, SAVE_FAILED }

    /** 1.9.32：最近一次保存失败的原因（成功时清空），不再悄悄吞掉。 */
    @Volatile var lastSaveError: String? = null
        private set

    private val lock = Any()
    private val entries = mutableListOf<Entry>()
    private val aiAddTimes = mutableListOf<Long>()

    init {
        load()
    }

    fun rules(): List<Entry> = synchronized(lock) { entries.filter { it.kind == Kind.RULE } }

    fun facts(): List<Entry> = synchronized(lock) { entries.filter { it.kind == Kind.FACT } }

    /** User only. */
    fun addRule(text: String): AddResult = add(Kind.RULE, text.trim(), "user")

    /** User adding a fact by hand. */
    fun addFactByUser(text: String): AddResult = add(Kind.FACT, text.trim(), "user")

    /** The AI adding a fact: limited and screened. */
    fun addFactByAi(text: String): AddResult {
        val clean = text.trim()
        synchronized(lock) {
            val now = clock()
            aiAddTimes.removeAll { now - it > AI_WINDOW_MS }
            if (aiAddTimes.size >= AI_MAX_PER_WINDOW) return AddResult.RATE_LIMITED
        }
        if (looksSensitive(clean)) return AddResult.SENSITIVE
        val result = add(Kind.FACT, clean, "ai")
        if (result == AddResult.OK) synchronized(lock) { aiAddTimes.add(clock()) }
        return result
    }

    /** User: deletes anything. */
    fun delete(id: Int): Boolean = synchronized(lock) {
        val removed = entries.removeAll { it.id == id }
        if (removed) save()
        removed
    }

    /** AI: may only delete facts, never iron rules. Returns null if the id is not a fact. */
    fun deleteFactByAi(id: Int): Boolean = synchronized(lock) {
        val removed = entries.removeAll { it.id == id && it.kind == Kind.FACT }
        if (removed) save()
        removed
    }

    private fun add(kind: Kind, text: String, source: String): AddResult {
        if (text.isEmpty()) return AddResult.EMPTY
        if (text.length > MAX_TEXT) return AddResult.TOO_LONG
        synchronized(lock) {
            if (entries.any { it.kind == kind && it.text == text }) return AddResult.DUPLICATE
            if (kind == Kind.FACT) {
                // 1.9.45：说的是同一件事（大部分字一样）就用新的替换旧的，不再新旧两条互相矛盾
                val nt = EpisodeStore.tokens(text)
                val old = if (nt.size >= 3) entries.filter { it.kind == Kind.FACT && (source == "user" || it.source == "ai") && about(it.text) == about(text) }.maxByOrNull { e ->
                    val et = EpisodeStore.tokens(e.text); val inter = nt.count { it in et }.toDouble()
                    if (et.isEmpty()) 0.0 else inter / (nt.size + et.size - inter)
                }?.takeIf { e -> val et = EpisodeStore.tokens(e.text); val inter = nt.count { it in et }.toDouble(); et.isNotEmpty() && inter / (nt.size + et.size - inter) >= 0.6 } else null
                if (old != null) {
                    val i = entries.indexOf(old)
                    entries[i] = Entry(old.id, kind, text, source, clock())
                    return if (save()) AddResult.OK else AddResult.SAVE_FAILED
                }
            }
            val limit = if (kind == Kind.RULE) MAX_RULES else MAX_FACTS
            if (entries.count { it.kind == kind } >= limit) {
                // 事实满了：挤掉最旧的一条 AI 自己记的（用户亲手写的和铁律不动）
                val victim = if (kind == Kind.FACT) entries.filter { it.kind == Kind.FACT && it.source == "ai" }.minByOrNull { it.timeMs } else null
                if (victim == null) return AddResult.FULL
                entries.remove(victim)
            }
            val id = (entries.maxOfOrNull { it.id } ?: 0) + 1
            entries.add(Entry(id, kind, text, source, clock()))
            return if (save()) AddResult.OK else AddResult.SAVE_FAILED
        }
    }

    private fun entryJson(e: Entry) = buildJsonObject {
        put("id", e.id)
        put("kind", e.kind.name)
        put("text", e.text)
        put("source", e.source)
        put("t", e.timeMs)
    }

    private fun save(): Boolean {
        try {
            val shared = rulesFile
            if (shared == null) {
                app.fds.SafeWrite.text(file, JsonArray(entries.map { entryJson(it) }).toString())
            } else {
                app.fds.SafeWrite.text(shared, JsonArray(entries.filter { it.kind == Kind.RULE }.map { entryJson(it) }).toString())
                app.fds.SafeWrite.text(file, JsonArray(entries.filter { it.kind == Kind.FACT }.map { entryJson(it) }).toString())
            }
            lastSaveError = null
            return true
        } catch (e: Exception) {
            lastSaveError = e.javaClass.simpleName + ": " + (e.message ?: "")
            return false
        }
    }

    private fun readEntries(f: File): List<Entry> {
        val out = ArrayList<Entry>()
        try {
            if (!f.exists()) return out
            val array = Json.parseToJsonElement(f.readText()) as? JsonArray ?: return out
            for (element in array) {
                val o = element as? JsonObject ?: continue
                val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: continue
                val kind = when ((o["kind"] as? JsonPrimitive)?.contentOrNull) {
                    "RULE" -> Kind.RULE
                    "FACT" -> Kind.FACT
                    else -> continue
                }
                val text = (o["text"] as? JsonPrimitive)?.contentOrNull ?: continue
                val source = (o["source"] as? JsonPrimitive)?.contentOrNull ?: "user"
                val time = (o["t"] as? JsonPrimitive)?.longOrNull ?: 0L
                out.add(Entry(id, kind, text, source, time))
            }
        } catch (e: Exception) {
            out.clear()
        }
        return out
    }

    /** 铁律和事实分文件后，两边的编号可能重复；编号只用来在界面和工具里指代，重排即可。 */
    private fun fixIds(): Boolean {
        val seen = HashSet<Int>()
        var next = (entries.maxOfOrNull { it.id } ?: 0) + 1
        var changed = false
        for (i in entries.indices) {
            val e = entries[i]
            if (!seen.add(e.id)) {
                entries[i] = e.copy(id = next)
                seen.add(next)
                next++
                changed = true
            }
        }
        return changed
    }

    private fun load() {
        entries.clear()
        val shared = rulesFile
        if (shared == null) {
            entries.addAll(readEntries(file))
            return
        }
        val rules = readEntries(shared).filter { it.kind == Kind.RULE }.toMutableList()
        val mine = readEntries(file)
        var migrate = false
        // 老版本：铁律和事实在同一个文件里。第一次把铁律搬到共享文件。
        for (r in mine.filter { it.kind == Kind.RULE }) {
            migrate = true
            if (rules.none { it.text == r.text }) rules.add(r)
        }
        entries.addAll(rules)
        entries.addAll(mine.filter { it.kind == Kind.FACT })
        if (fixIds() || migrate) save()
    }

    /** 切换角色：换成另一个角色的事实文件，铁律不变。 */
    fun useFactsFile(newFile: File) {
        synchronized(lock) {
            if (rulesFile == null || newFile.path == file.path) return
            file = newFile
            entries.removeAll { it.kind == Kind.FACT }
            entries.addAll(readEntries(newFile).filter { it.kind == Kind.FACT })
            if (fixIds()) save()
        }
    }

    companion object {
        const val MAX_TEXT = 200
        const val MAX_RULES = 50
        const val MAX_FACTS = 200
        const val AI_MAX_PER_WINDOW = 5
        const val AI_WINDOW_MS = 10L * 60 * 1000

        private val ABOUT = Regex("(周|星期|礼拜)[一二三四五六日天末]|早上|上午|中午|下午|傍晚|晚上|[一二三四五六七八九十]+月|妈|爸|爷爷|奶奶|外公|外婆|姥姥|姥爷|哥|姐|弟|妹|儿子|女儿|老婆|老公|妻子|丈夫|女朋友|男朋友|女友|男友")
        /** 说的是谁、哪一天。这些不一样就是两件事：「妈妈对花生过敏」不能被「爸爸对花生过敏」顶掉。 */
        internal fun about(text: String): Set<String> = ABOUT.findAll(text).map { it.value.replace("星期", "周").replace("礼拜", "周") }.toSet()

        /** A simple screen against passwords, codes and card-like numbers. Not a guarantee. */
        fun looksSensitive(text: String): Boolean {
            val lower = text.lowercase()
            if (listOf("密码", "口令", "验证码", "password", "passwd", "cvv", "token", "secret").any { lower.contains(it) }) {
                return true
            }
            return Regex("\\d{8,}").containsMatchIn(text.replace(" ", "").replace("-", ""))
        }
    }
}
