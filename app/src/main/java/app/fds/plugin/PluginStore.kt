package app.fds.plugin

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * 插件自己的小本子：设置、最好成绩这些，下次运行还在。只有它自己看得到，更新时保留，删掉插件就一起没了。
 * 只在插件运行的那条线程上用。改得很勤时最多一秒写一次文件，运行结束时补上最后一次。
 */
internal class PluginStore(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val all = LinkedHashMap<String, JsonElement>(); private var size = 0; private var saved = -GAP; private var dirty = false
    init { if (file.isFile) try { (Json.parseToJsonElement(file.readText()) as JsonObject).forEach { (k, v) -> all[k] = v; size += weigh(k, v) } } catch (_: Exception) { file.renameTo(File(file.path + ".bad")) } }

    private fun weigh(k: String, v: JsonElement) = k.length + v.toString().length + 4
    private fun key(k: String) = k.also { require(it.length in 1..100) { "名字写 1 到 100 个字" } }
    fun keys(): List<String> = all.keys.toList()
    fun get(k: String): JsonElement = all[key(k)] ?: JsonNull
    /** 存空就是去掉。 */
    fun set(k: String, v: JsonElement) {
        val old = all[key(k)]?.let { weigh(k, it) } ?: 0; if (v is JsonNull) { all.remove(k); size -= old } else { val more = weigh(k, v); require(size - old + more <= MAX) { "存得太多了，加起来最多 25 万字。大的内容用 fds file write 存成文件" }; all[k] = v; size += more - old }
        dirty = true; if (clock() - saved >= GAP) flush()
    }
    fun flush() { if (!dirty) return; val t = File(file.path + ".new"); t.writeText(JsonObject(all).toString()); check(t.renameTo(file)) { "没有存下来，手机空间可能不够" }; dirty = false; saved = clock() }
    companion object { const val MAX = 250_000; private const val GAP = 1_000L }
}
