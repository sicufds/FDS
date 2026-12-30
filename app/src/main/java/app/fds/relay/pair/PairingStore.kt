package app.fds.relay.pair

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.serialization.json.*

/** One owner in the phone process, under noBackupFilesDir. Never store bearer values.
 * A failed/interrupted transaction leaves a durable fence. Never fall back to an old index.
 */
internal class PairingStore(
    private val dir: File,
    private val syncDir: (File) -> Unit
) : PairingCore.Store {
    private val index = File(dir, "connections-v3.json")
    private val fence = File(dir, "connections-v3.pending")
    private val tmp = File(dir, "connections-v3.tmp")

    private fun clean() {
        check(dir.isDirectory && !Files.isSymbolicLink(dir.toPath()))
        for (f in listOf(index, fence, tmp)) check(!Files.isSymbolicLink(f.toPath()))
        check(!fence.exists() && !tmp.exists()) { "配对记录未完成，请在本机重置配对" }
    }

    override fun load(): List<PairingCore.Connection> {
        clean()
        if (Files.notExists(index.toPath())) return emptyList()
        check(index.isFile && index.length() in 1..MAX_BYTES)
        val root = Json.parseToJsonElement(index.readBytes().decodeToString(throwOnInvalidSequence = true)).jsonObject
        check(root.getValue("version").jsonPrimitive.int == 3)
        return root.getValue("rows").jsonArray.map { row ->
            val o = row.jsonObject
            fun str(k: String) = o.getValue(k).jsonPrimitive.also { check(it.isString) }.content
            PairingCore.Connection(str("id"), str("client"), str("resource"), str("name"),
                o.getValue("created").jsonPrimitive.long, o.getValue("last").jsonPrimitive.long,
                str("hash"), o.getValue("used").jsonArray.map { it.jsonPrimitive.content },
                o["from"]?.jsonPrimitive?.content.orEmpty())
        }
    }

    override fun save(rows: List<PairingCore.Connection>) {
        clean()
        check(fence.createNewFile())
        syncDir(dir)
        val bytes = buildJsonObject {
            put("version", 3)
            put("rows", buildJsonArray {
                for (c in rows) add(buildJsonObject {
                    put("id", c.id)
                    put("client", c.clientId)
                    put("resource", c.resource)
                    put("name", c.name)
                    put("created", c.created)
                    put("last", c.last)
                    put("hash", c.hash)
                    if (c.from.isNotEmpty()) put("from", c.from)
                    put("used", JsonArray(c.used.map { JsonPrimitive(it) }))
                })
            })
        }.toString().toByteArray()
        check(bytes.size <= MAX_BYTES && tmp.createNewFile())
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), index.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        syncDir(dir)
        check(fence.delete())
        syncDir(dir)
    }

    private companion object { const val MAX_BYTES = 2_097_152L }
}
