package app.fds.update

import app.fds.core.kernel.fs.FsTx
import kotlinx.serialization.json.*

/** Only for the local protected confirmation page. No file lookups, no
 * reconstructed grants and no influence on the journal's blocking status. */
internal object HeaderlessReview {
    private val labels = mapOf("move" to "移动", "copy" to "复制", "mkdir" to "创建目录",
        "write_text" to "写入文件", "trash" to "移入回收站")
    private val unsafe = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")

    private fun JsonObject.text(name: String) =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun safePath(value: String) = value.length in 1..512 &&
        !unsafe.containsMatchIn(value) && FsTx.norm(value) == value && FsTx.forbidden(value) == null

    fun describe(raw: String): String? {
        if (raw.length > 65536) return null
        val rows = raw.trimEnd('\n').split('\n')
        if (rows.size !in 3..101 || rows.size % 2 == 0) return null
        val parsed = rows.map { line ->
            val obj = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: Exception) { null }
                ?: return null
            // Refuse ambiguous fields (including repeated or escaped keys).
            if (obj.toString() != line) return null
            obj
        }
        if (parsed.last().text("state") != "undone") return null
        val parts = ArrayList<String>()
        val indexed = "i" in parsed.first()
        for (i in 0 until parsed.size / 2) {
            val a = parsed[2 * i]
            val b = parsed[2 * i + 1]
            if (a.text("state") != "pending" || b.text("state") != "done") return null
            if (indexed) {
                if (a["i"] != JsonPrimitive(i) || b["i"] != a["i"]) return null
            } else if ("i" in a || "i" in b) return null
            val op = a.text("op") ?: return null
            val label = labels[op] ?: return null
            val path = a.text("path") ?: return null
            if (!safePath(path) || b.text("op") != op || b.text("path") != path || a["to"] != b["to"]) return null
            val to = if ("to" in a) a.text("to") ?: return null else ""
            val dest = if (op == "move" || op == "copy") {
                if (!safePath(to)) return null
                "\n   目标  " + JsonPrimitive(to)
            } else {
                if (to.isNotEmpty()) return null
                ""
            }
            parts.add("${i+1}. $label  " + JsonPrimitive(path) + dest)
        }
        val list = parts.joinToString("\n")
        if (list.length > 8192) return null
        return "记录里有 ${parts.size} 组对应操作。末行标为已撤回，缺少逐项撤回凭据。以下仅为账本原有线索，不能证明文件现状。\n\n$list\n"
    }
}
