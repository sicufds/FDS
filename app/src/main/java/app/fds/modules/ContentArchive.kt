package app.fds.modules

import java.io.*
import java.security.MessageDigest
import java.util.zip.*
import kotlinx.serialization.json.*

internal object ContentArchive {
    const val MAX = 9 * 1024 * 1024
    fun digest(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
    fun text(s: String, size: Int) = s.also {
        require(it.isNotBlank() && it.length <= size && it.none { c -> c.isISOControl() ||
            Character.getType(c) == Character.FORMAT.toInt() || c == '\u2028' || c == '\u2029' })
    }
    fun bounded(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val block = ByteArray(16384)
        while (true) {
            val n = input.read(block)
            if (n < 0) return out.toByteArray()
            require(n > 0 && out.size() + n <= max)
            out.write(block,0,n)
        }
    }
    fun pack(files: Map<String,ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((path,data) in files) {
                z.putNextEntry(ZipEntry(path))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray().also { require(it.size <= MAX) }
    }
    data class Verified(val info: ModuleGateway.Details, val materials: List<String>)
    private val path = Regex("(reference|example|prompt)/[a-z][a-z0-9_-]{0,62}[.]txt")
    private fun JsonObject.fields(vararg names: String) = require(keys == names.toSet())
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.also { require(it.isString) }.content
    private fun JsonObject.number(k: String) = getValue(k).jsonPrimitive.also { require(!it.isString) }.int
    fun read(bytes: ByteArray, checkContainer: Boolean = true, trust: (String) -> Pair<ModuleKeyPolicy.Key,String>): Verified {
        require(bytes.size in 1..MAX)
        val entries = linkedMapOf<String,ByteArray>()
        var total = 0
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val name = e.name
                require(!e.isDirectory && entries.size < 66 && name !in entries)
                val max = when (name) {
                    "module.json" -> 65536
                    "module.sig" -> 72
                    else -> { require(path.matches(name)); 1048576 }
                }
                val data = bounded(z,max)
                require(data.isNotEmpty())
                if (name.contains('/')) total += data.size
                require(total <= 8388608)
                entries[name] = data
            }
        }
        if (checkContainer) ModuleContainer.validate(bytes, entries)
        val raw = entries.remove("module.json")!!
        val signature = entries.remove("module.sig")!!
        val json = raw.decodeToString(throwOnInvalidSequence = true)
        // Count structural keys outside strings. Reject duplicate keys before using parsed fields.
        var quote = false
        var escape = false
        var depth = 0
        var keys = 0
        for (c in json) {
            if (escape) { escape = false; continue }
            if (quote && c == '\\') { escape = true; continue }
            if (c == '"') quote = !quote
            if (!quote) when (c) {
                '{','[' -> require(++depth <= 5)
                '}',']' -> require(--depth >= 0)
                ':' -> keys++
            }
        }
        val obj = Json.parseToJsonElement(json).jsonObject
        obj.fields("schemaVersion","hostApi","id","versionCode","kind","runtime","keyId","display","files","capabilities","toolRequests")
        val keyId = obj.str("keyId")
        val (key,label) = trust(keyId)
        require(keyId == key.keyId && key.verifiesManifest(raw,signature))
        require(obj.number("schemaVersion")==2 && obj.number("hostApi")==2)
        require(obj.str("kind")=="content" && obj.str("runtime")=="none")
        require(obj.getValue("capabilities").jsonArray.isEmpty() && obj.getValue("toolRequests").jsonArray.isEmpty())
        val display = obj.getValue("display").jsonObject
        display.fields("title","summary")
        val id = obj.str("id")
        require(ModuleKeyPolicy.allowsContent(id,id,key))
        val ref = ModuleGateway.Ref(id,obj.number("versionCode"),digest(raw))
        require(ref.versionCode > 0)
        val files = obj.getValue("files").jsonArray
        require(files.size in 1..64 && keys == 13 + 4 * files.size)
        val materials = mutableListOf<String>()
        val paths = files.map {
            val file = it.jsonObject
            file.fields("role","path","sha256","bytes")
            val name = file.str("path")
            val data = entries.remove(name)!!
            require(file.str("role")==name.substringBefore('/') && file.number("bytes")==data.size && digest(data)==file.str("sha256"))
            val body = data.decodeToString(throwOnInvalidSequence = true)
            require(!body.startsWith('\uFEFF') && '\u0000' !in body)
            materials.add(body)
            name
        }
        require(entries.isEmpty())
        return Verified(ModuleGateway.Details(ref,ModuleGateway.Kind.CONTENT,text(display.str("title"),48),
            text(display.str("summary"),240),label,keyId,total.toLong(),paths,emptyList(),emptyList()),materials)
    }
}
