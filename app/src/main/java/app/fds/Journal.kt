package app.fds

import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** “露米刚才做了什么”：每个任务一条人话记录，只存在本机，最多保留最近 40 条。 */
object Journal {
    class Entry(val time: Long, val task: String, val steps: List<String>, val result: String)

    private const val KEY = "journal"
    private const val MAX = 40

    fun load(p: SharedPreferences): List<Entry> = try {
        (Json.parseToJsonElement(p.getString(KEY, "[]") ?: "[]") as JsonArray).mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            Entry(
                (o["t"] as? JsonPrimitive)?.longOrNull ?: 0L,
                (o["task"] as? JsonPrimitive)?.contentOrNull ?: "",
                (o["steps"] as? JsonArray)?.mapNotNull { s -> (s as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                (o["res"] as? JsonPrimitive)?.contentOrNull ?: ""
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(p: SharedPreferences, task: String, steps: List<String>, result: String) {
        val all = (load(p) + Entry(System.currentTimeMillis(), task.take(200), steps.take(40).map { it.take(160) }, result.take(300))).takeLast(MAX)
        val arr = JsonArray(all.map {
            buildJsonObject {
                put("t", it.time); put("task", it.task); put("res", it.result)
                put("steps", JsonArray(it.steps.map { s -> JsonPrimitive(s) }))
            }
        })
        p.edit().putString(KEY, arr.toString()).apply()
    }

    fun clear(p: SharedPreferences) {
        p.edit().remove(KEY).apply()
    }
}
