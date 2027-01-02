package app.fds

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Remembers the current conversation across tasks (and app restarts), so "do it again" works.
 * Each task is kept as a short record: what the user said, what the AI did, what it answered.
 * Raw screen contents are NOT kept. Starts over after a long silence or when the user asks.
 */
class ConversationStore(
    private var file: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    data class Turn(val timeMs: Long, val task: String, val actions: List<String>, val answer: String, val tags: List<String> = emptyList(),
        /** 只在对话页显示的真实回答，不写入文件，也不发给 AI；关掉 FDS 后只剩 answer。 */
        val shown: String? = null,
        /** 没有完成的一轮：对话页照样显示并可重新发送，但不发给 AI。 */
        val failed: Boolean = false)

    /** 滚出近期对话的那一轮交给这里（存进本地“往事”）。 */
    @Volatile var onEvict: ((Turn) -> Unit)? = null

    private val lock = Any()
    private val turns = mutableListOf<Turn>()

    /** 对话页显示用的记录：比发给 AI 的上下文长得多（最多 300 轮），只给人看。 */
    private val viewTurns = mutableListOf<Turn>()

    /** 每变一次加一，对话页据此刷新。 */
    @Volatile var version = 0
        private set

    private fun viewFile(): File = File(file.parentFile, file.nameWithoutExtension + "-view.json")

    init {
        load()
        loadView()
    }

    fun add(task: String, actions: List<String>, answer: String, tags: List<String> = emptyList(), shown: String? = null) {
        synchronized(lock) {
            turns.add(Turn(clock(), task, actions.take(MAX_ACTIONS), answer, tags))
            while (turns.size > MAX_TURNS_KEPT) {
                val old = turns.removeAt(0)
                try { onEvict?.invoke(old) } catch (e: Exception) { }
            }
            save()
            dropFailed(task)
            viewTurns.add(turns.last().copy(shown = shown))
            while (viewTurns.size > MAX_VIEW) viewTurns.removeAt(0)
            write(viewTurns, viewFile())
            version++
        }
    }

    /** 连接失败等没有完成的一轮：只进对话页，不进后续上下文。同一句话重发时替换掉上一次的失败。 */
    fun addFailed(task: String, answer: String) = synchronized(lock) {
        dropFailed(task); viewTurns.add(Turn(clock(), task, emptyList(), answer, failed = true))
        while (viewTurns.size > MAX_VIEW) viewTurns.removeAt(0)
        write(viewTurns, viewFile()); version++
    }
    private fun dropFailed(task: String) { while (viewTurns.lastOrNull()?.let { it.failed && it.task == task } == true) viewTurns.removeAt(viewTurns.lastIndex) }

    /** 对话页要显示的全部记录。 */
    fun view(): List<Turn> = synchronized(lock) { viewTurns.map { t -> t.shown?.let { t.copy(answer = it, shown = null) } ?: t } }

    /** archive = 清掉前把这些对话存进本地“往事”（新对话时用，长期记忆不丢）。 */
    fun clear(archive: Boolean = false) {
        synchronized(lock) {
            if (archive) for (t in turns) try { onEvict?.invoke(t) } catch (e: Exception) { }
            turns.clear()
            save()
            viewTurns.clear()
            write(viewTurns, viewFile())
            version++
        }
    }

    fun size(): Int = synchronized(lock) { turns.size }

    /** 切换角色：每个角色有自己的对话记录。 */
    fun useFile(newFile: File) {
        synchronized(lock) {
            if (newFile.path == file.path) return
            file = newFile
            turns.clear()
            load()
            viewTurns.clear()
            loadView()
            version++
        }
    }

    /** Messages to put before the new task. Newest turns win when the budget runs out. */
    /** 上一次和用户说话是什么时候（没有就是 null）。 */
    fun lastTime(): Long? = synchronized(lock) { turns.lastOrNull()?.timeMs }

    /** 某个时间段里的对话（写「我们的今天」用）。 */
    fun between(from: Long, to: Long): List<Turn> = synchronized(lock) { turns.filter { it.timeMs in from until to } }

    fun history(): List<JsonObject> {
        synchronized(lock) {
            // 不再因为隔了很久就清空：长期陪伴的 AI 应该接得上之前的话
            val picked = ArrayList<Turn>()
            var chars = 0
            for (turn in turns.asReversed()) {
                val cost = turn.task.length + turn.answer.length + turn.actions.sumOf { it.length }
                if (picked.size >= MAX_TURNS_SENT || (picked.isNotEmpty() && chars + cost > MAX_CHARS)) break
                picked.add(turn)
                chars += cost
            }
            picked.reverse()
            val out = ArrayList<JsonObject>()
            for (turn in picked) {
                out.add(buildJsonObject {
                    put("role", "user")
                    // 带上是什么时候说的：AI 才知道“昨晚”“上周”说过什么、过去了多久
                    put("content", "（" + TimeSense.stamp(turn.timeMs) + "）" + turn.task)
                })
                out.add(buildJsonObject {
                    put("role", "assistant")
                    put("content", describe(turn))
                })
            }
            return out
        }
    }

    private fun describe(turn: Turn): String {
        if (turn.actions.isEmpty()) return turn.answer
        val steps = turn.actions.mapIndexed { i, a -> (i + 1).toString() + ") " + a }.joinToString("；")
        return "（我当时执行了：$steps）\n" + turn.answer
    }

    private fun save() = write(turns, file)

    /** 做到一半断开的回答。1.9.351 以前也当成正常回答存着，读出来时一样按没完成显示。 */
    private fun loadView() {
        val f = viewFile()
        if (!f.exists()) { viewTurns.addAll(turns); return }
        viewTurns.addAll(read(f))
    }

    private fun read(f: File): List<Turn> = try {
        val out = ArrayList<Turn>()
        val array = Json.parseToJsonElement(f.readText()) as? JsonArray
        if (array != null) for (element in array) {
            val o = element as? JsonObject ?: continue
            val time = (o["t"] as? JsonPrimitive)?.longOrNull ?: continue
            val task = (o["task"] as? JsonPrimitive)?.contentOrNull ?: continue
            val answer = (o["answer"] as? JsonPrimitive)?.contentOrNull ?: ""
            val actions = (o["actions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val tags = ((o["tags"] as? JsonPrimitive)?.contentOrNull ?: "").split(',').filter { it.isNotBlank() }
            out.add(Turn(time, task, actions, answer, tags, failed = (o["failed"] as? JsonPrimitive)?.contentOrNull == "true" || cut(answer)))
        }
        out
    } catch (e: Exception) { emptyList() }

    private fun write(list: List<Turn>, target: File) {
        try {
            val json = JsonArray(
                list.map { t ->
                    buildJsonObject {
                        put("t", t.timeMs)
                        put("task", t.task)
                        put("actions", buildJsonArray { for (a in t.actions) add(a) })
                        put("answer", t.answer)
                        put("tags", t.tags.joinToString(","))
                        if (t.failed) put("failed", true)
                    }
                }
            )
            SafeWrite.text(target, json.toString())
        } catch (e: Exception) {
            // Memory is best effort: never crash because of it.
        }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val array = Json.parseToJsonElement(file.readText()) as? JsonArray ?: return
            for (element in array) {
                val o = element as? JsonObject ?: continue
                val time = (o["t"] as? JsonPrimitive)?.longOrNull ?: continue
                val task = (o["task"] as? JsonPrimitive)?.contentOrNull ?: continue
                val answer = (o["answer"] as? JsonPrimitive)?.contentOrNull ?: ""
                val actions = (o["actions"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?: emptyList()
                val tags = ((o["tags"] as? JsonPrimitive)?.contentOrNull ?: "").split(',').filter { it.isNotBlank() }
                turns.add(Turn(time, task, actions, answer, tags))
            }
        } catch (e: Exception) {
            turns.clear()
        }
    }

    companion object {
        const val IDLE_RESET_MS = 6L * 60 * 60 * 1000
        const val MAX_TURNS_KEPT = 24
        const val MAX_TURNS_SENT = 12
        const val MAX_CHARS = 6000
        const val MAX_ACTIONS = 20
        const val MAX_VIEW = 300
        /** AI 没连上、任务没做完时的开头。 */
        const val CUT = "本次未完成：无法连接 AI 服务"
        /** 做到一半连不上，或被服务商的审核拦下。 */
        fun cut(answer: String) = answer.startsWith(CUT) || answer.startsWith("本次未完成：" + app.fds.core.ai.Review.HEAD)
    }
}
