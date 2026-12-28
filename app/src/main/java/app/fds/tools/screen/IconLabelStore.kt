package app.fds.tools.screen

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Names for icons that have no text, remembered on the phone, kept apart per app.
 * Looked up by picture fingerprint ([PHash]) and size, so the same icon in another colour mode still matches.
 */
class IconLabelStore(private val file: File) {
    data class Entry(val hash: Long, val label: String, val w: Int, val h: Int, val hits: Int)

    private val lock = Any()
    private var data: MutableMap<String, MutableList<Entry>>? = null

    private fun load(): MutableMap<String, MutableList<Entry>> {
        data?.let { return it }
        val m = LinkedHashMap<String, MutableList<Entry>>()
        try {
            if (file.exists()) {
                val root = Json.parseToJsonElement(file.readText()).jsonObject
                for ((pkg, arr) in root) {
                    val list = ArrayList<Entry>()
                    for (el in (arr as? JsonArray) ?: continue) {
                        val o = el as? JsonObject ?: continue
                        val hash = (o["h"] as? JsonPrimitive)?.longOrNull ?: continue
                        val label = (o["l"] as? JsonPrimitive)?.contentOrNull ?: continue
                        list.add(Entry(hash, label, (o["w"] as? JsonPrimitive)?.intOrNull ?: 0, (o["ht"] as? JsonPrimitive)?.intOrNull ?: 0, (o["n"] as? JsonPrimitive)?.intOrNull ?: 0))
                    }
                    m[pkg] = list
                }
            }
        } catch (e: Exception) {
            m.clear()
        }
        data = m
        return m
    }

    private fun save() {
        val m = data ?: return
        val root = buildJsonObject {
            for ((pkg, list) in m) put(pkg, buildJsonArray {
                for (e in list) add(buildJsonObject {
                    put("h", e.hash); put("l", e.label); put("w", e.w); put("ht", e.h); put("n", e.hits)
                })
            })
        }
        try {
            file.parentFile?.mkdirs()
            app.fds.SafeWrite.text(file, root.toString())
        } catch (e: Exception) {
            // best effort
        }
    }

    private fun sizeClose(a: Int, b: Int): Boolean = a > 0 && b > 0 && a.toDouble() / b in 0.7..1.43

    /** The closest remembered name for this picture in this app, or null. */
    fun find(pkg: String, hash: Long, w: Int, h: Int): Entry? = synchronized(lock) {
        val list = load()[pkg] ?: return null
        var best: Entry? = null
        var bestD = Int.MAX_VALUE
        for (e in list) {
            if (!sizeClose(e.w, w) || !sizeClose(e.h, h)) continue
            val d = PHash.distance(e.hash, hash)
            if (d <= PHash.SAME && d < bestD) { best = e; bestD = d }
        }
        best
    }

    /** Remembers a name. A near-identical picture already stored is replaced (a correction). */
    fun put(pkg: String, hash: Long, label: String, w: Int, h: Int) = synchronized(lock) {
        val list = load().getOrPut(pkg) { ArrayList() }
        val old = list.indexOfFirst { sizeClose(it.w, w) && sizeClose(it.h, h) && PHash.distance(it.hash, hash) <= 2 }
        if (old >= 0) list[old] = Entry(hash, label, w, h, list[old].hits) else list.add(Entry(hash, label, w, h, 0))
        while (list.size > MAX_PER_APP) list.remove(list.minByOrNull { it.hits }!!)
        save()
    }

    /** Count a successful reuse, so useful names survive when the list is full. */
    fun hit(pkg: String, e: Entry) = synchronized(lock) {
        val list = load()[pkg] ?: return
        val i = list.indexOf(e)
        if (i >= 0) { list[i] = e.copy(hits = e.hits + 1); save() }
    }

    fun count(): Int = synchronized(lock) { load().values.sumOf { it.size } }

    fun clear() = synchronized(lock) {
        load().clear()
        save()
    }

    companion object {
        const val MAX_PER_APP = 300
    }
}
