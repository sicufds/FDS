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
 * 长期记忆的“往事”层（情景记忆）。全部存在手机本地，不依赖任何模型公司的对话记录。
 *
 * 记忆架构（四层）：
 *  1. 人设（PersonaStore）：AI 是谁、怎么说话 —— 每次都带上。
 *  2. 铁律 + 事实（MemoryStore）：用户定的规矩、用户的偏好习惯 —— 每次都带上。
 *  3. 近期对话（ConversationStore）：最近十几轮原样带上，不再因为“新对话”或闲置而清空。
 *  4. 往事（这里）：滚出近期对话的每一轮、出门日记等，压成一两句存档；
 *     每次只按“和这次的话题像不像”挑最相关的几条带上，所以存很多也不会越来越贵。
 *
 * 检索完全本地：中文按两字一组、英文按单词切词，算重合度，再加一点“越新越优先”和“被想起越多越重要”。
 */
class EpisodeStore(
    private var file: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    data class Episode(val t: Long, val kind: String, val text: String, var hits: Int = 0, val tags: List<String> = emptyList())

    private val lock = Any()
    private val items = mutableListOf<Episode>()

    init { load() }

    fun size(): Int = synchronized(lock) { items.size }
    fun all(): List<Episode> = synchronized(lock) { items.toList() }

    /** kind：chat（对话）/ outing（出门日记）/ note（AI 自己记的感想）。 */
    fun add(kind: String, text: String, tags: List<String> = emptyList()) {
        val clean = text.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT)
        if (clean.length < 4 || MemoryStore.looksSensitive(clean)) return
        synchronized(lock) {
            if (items.any { it.text == clean }) return
            if (replaceNearDup(clean, clock(), kind, tags)) { save(); return }
            items.add(Episode(clock(), kind, clean, 0, MemoryTags.merge(tags, clean)))
            if (items.size > MAX_ITEMS) {
                // 满了：先丢掉“又旧又从没被想起过”的
                val victim = items.withIndex().minByOrNull { (i, e) -> e.hits * 1000 + i }?.index ?: 0
                items.removeAt(victim)
            }
            save()
        }
    }

    /** 把一轮对话压成一条往事（不调用任何 AI，免费）。 */
    fun archiveTurn(task: String, answer: String, timeMs: Long, tags: List<String> = emptyList()) {
        // 1.9.42：只存用户自己说的话，去掉专注台/系统加的一大段说明（以前会存成一堆一样的“【专注台】你和用户…”）
        val q = userPart(task).replace(Regex("\\s+"), " ").trim().take(90)
        val a = answer.replace(Regex("\\s+"), " ").trim().take(200)
        if (q.isEmpty()) return
        synchronized(lock) {
            val clean = ("用户说：" + q + (if (a.isNotEmpty()) " ｜ 我回答：$a" else "")).take(MAX_TEXT)
            if (MemoryStore.looksSensitive(clean) || items.any { it.text == clean }) return
            if (replaceNearDup(clean, timeMs, "chat", tags)) { save(); return }
            items.add(Episode(timeMs, "chat", clean, 0, MemoryTags.merge(tags, q + " " + answer)))
            while (items.size > MAX_ITEMS) items.removeAt(0)
            save()
        }
    }

    /** 用得最多的标签（给 AI 看“我的往事大概有哪些类”）。 */
    fun topTags(n: Int = 20): List<Pair<String, Int>> = synchronized(lock) {
        items.flatMap { it.tags }.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }.take(n).map { it.key to it.value }
    }

    /**
     * 和 query 最相关的几条。先按标签：query 里说到的标签（含词典大类）+ 额外指定的 tags；
     * 标签命中权重最大，再加字面重合、新近程度、被想起的次数。mark=true 时记一次“被想起”。
     */
    fun recall(query: String, k: Int = 5, mark: Boolean = true, tags: Collection<String> = emptyList()): List<Episode> {
        synchronized(lock) {
            val known = items.flatMap { it.tags }.toSet()
            val wantTags = (MemoryTags.inQuery(query, known) + tags.map { it.trim().trim('#') }.filter { it.isNotEmpty() })
                .map { it.lowercase() }.toSet()
            val qt = tokens(userPart(query))
            if (qt.isEmpty() && wantTags.isEmpty()) return emptyList()
            val now = clock()
            val scored = items.map { e ->
                val tagHit = e.tags.count { it.lowercase() in wantTags }.toDouble()
                val et = tokens(e.text)
                val overlap = qt.count { it in et }.toDouble()
                val days = (now - e.t).coerceAtLeast(0) / 86_400_000.0
                val relevance = 1.2 * tagHit + overlap / Math.sqrt(et.size + 1.0)
                val score = if (relevance == 0.0) 0.0 else relevance + 0.3 / (1 + days / 7) + 0.1 * minOf(e.hits, 5)
                e to score
            }.filter { it.second > 0.35 }.sortedByDescending { it.second }
            // 1.9.42：只留真正相关的：比最相关的那条差太多的不要（以前总是凑满 5 条，很多只是碰巧有两个字一样）
            val top = scored.firstOrNull()?.second ?: 0.0
            val picked = scored.filter { it.second >= maxOf(0.6, top * 0.5) }.take(k).map { it.first }
            val scoredFinal = picked
            if (mark && scoredFinal.isNotEmpty()) { scoredFinal.forEach { it.hits++ }; save() }
            return scoredFinal.sortedBy { it.t }
        }
    }

    /** 几乎一样的往事（同一件事反复说）只留最新的一条，被想起的次数带过来。在 lock 里调用。 */
    private fun replaceNearDup(clean: String, t: Long, kind: String, tags: List<String>): Boolean {
        val nt = tokens(clean); if (nt.size < 6) return false
        val nums = Regex("\\d+").findAll(clean).map { it.value }.toList()
        val from = (items.size - 300).coerceAtLeast(0)
        for (i in items.size - 1 downTo from) {
            val e = items[i]; if (e.kind != kind) continue
            // 数字不一样（第3个/第4个、不同金额日期）就是两件事，不合并
            if (Regex("\\d+").findAll(e.text).map { it.value }.toList() != nums) continue
            val et = tokens(e.text); if (et.isEmpty()) continue
            val inter = nt.count { it in et }.toDouble()
            if (inter / (nt.size + et.size - inter) >= 0.8) {
                items.removeAt(i)
                items.add(Episode(t, kind, clean, e.hits, MemoryTags.merge(tags + e.tags, clean)))
                return true
            }
        }
        return false
    }

    fun clear() = synchronized(lock) { items.clear(); save() }

    fun useFile(newFile: File) = synchronized(lock) {
        if (newFile.path == file.path) return@synchronized
        file = newFile; items.clear(); load()
    }

    private fun save() {
        try {
            SafeWrite.text(file, JsonArray(items.map { e ->
                buildJsonObject { put("t", e.t); put("k", e.kind); put("x", e.text); put("h", e.hits); put("g", e.tags.joinToString(",")) }
            }).toString())
        } catch (e: Exception) { }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val a = Json.parseToJsonElement(file.readText()) as? JsonArray ?: return
            for (el in a) {
                val o = el as? JsonObject ?: continue
                val x = (o["x"] as? JsonPrimitive)?.contentOrNull ?: continue
                items.add(Episode((o["t"] as? JsonPrimitive)?.longOrNull ?: 0L, (o["k"] as? JsonPrimitive)?.contentOrNull ?: "chat", x, (o["h"] as? JsonPrimitive)?.intOrNull ?: 0,
                    ((o["g"] as? JsonPrimitive)?.contentOrNull ?: "").split(',').filter { it.isNotBlank() }.ifEmpty { MemoryTags.auto(x) }))
            }
        } catch (e: Exception) { items.clear() }
    }

    companion object {
        const val MAX_TEXT = 320
        const val MAX_ITEMS = 2000

        private val STOP = setOf("一下", "什么", "怎么", "这个", "那个", "我们", "你们", "可以", "一个", "用户", "回答", "就是", "没有", "the", "and", "you", "for")

        /**
         * 去掉系统自动加在任务前面的说明块（以【…】开头、到空行为止的段落），只留用户自己的话。
         * 全是说明的话，就取最后 200 字（用户的话一般在最后）。
         */
        fun userPart(task: String): String {
            val paras = task.split(Regex("\\n\\s*\\n"))
            val kept = paras.filter { !it.trimStart().startsWith("【") }.joinToString("\n").trim()
            return kept.ifEmpty { task.takeLast(200) }
        }

        /** 中文：相邻两字一组；英文/数字：整词（小写）。 */
        fun tokens(s: String): Set<String> {
            val out = HashSet<String>()
            Regex("[a-zA-Z0-9]{2,}").findAll(s).forEach { out.add(it.value.lowercase()) }
            val han = s.filter { it.code in 0x4E00..0x9FFF || it == ' ' }
            for (run in han.split(' ')) for (i in 0 until run.length - 1) out.add(run.substring(i, i + 2))
            out.removeAll(STOP)
            return out
        }

        fun file(dir: File, characterId: String): File =
            File(dir, Characters.chatFile(dir, characterId).name.replace("conversation", "episodes"))
    }
}
