package app.fds.update

import app.fds.core.kernel.fs.FsTx
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import kotlinx.serialization.json.*

/** Only the local review UI may request resolution. A damaged log needs separate repair. */
internal object JournalScan {
    data class Item(val journal: File?, val i: Int, val op: String, val path: String, val to: String,
                    val state: String, val fingerprint: String, val snapshot: String)
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun JsonObject.str(k: String) = (get(k) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun validPath(s: String) = FsTx.norm(s) == s && FsTx.forbidden(s) == null
    fun items(lines: List<String>, file: File? = null): List<Item>? = parse(lines, file) {}

    private fun parse(lines: List<String>, file: File?, at: (Int) -> Unit): List<Item>? {
        val last = linkedMapOf<Int, Item>()
        var fp: String? = null
        var committed = false
        var reviewing = false
        val prefix = StringBuilder()
        for ((index, raw) in lines.withIndex()) {
            val offset = prefix.length
            prefix.append(raw).append('\n')
            if (raw.isBlank()) continue
            at(index + 1)
            val obj = try { Json.parseToJsonElement(raw).jsonObject } catch (_: Exception) { return null }
            val st = obj.str("state") ?: return null
            if (fp == null) {
                if (st != "begin") return null
                fp = obj.str("fingerprint")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
                continue
            }
            if (st == "committed") {
                if (committed || reviewing || last.values.any { it.state !in setOf("done","noop") } ||
                    obj["count"] != JsonPrimitive(last.values.count { it.state == "done" })) return null
                committed = true
                continue
            }
            if (st == "undone") {
                if (last.values.any { it.state !in setOf("noop","reverted","resolved","failed_clean") }) return null
                reviewing = true
                continue
            }
            val i = (obj["i"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
            if (i !in 0 until FsTx.MAX_OPS) return null
            val prev = last[i]
            if (st == "resolved" || st == "reverted") {
                reviewing = true
                if (prev == null) return null
                if (st == "resolved") {
                    if (prev.state !in setOf("pending","failed","unknown") || obj.str("by") != "user" ||
                        obj.str("fingerprint") != fp || obj.str("prior") != digest(prefix.substring(0,offset).toByteArray())) return null
                } else if (prev.state !in setOf("done","failed_clean")) return null
                last[i] = prev.copy(state = st)
                continue
            }
            if (committed || reviewing) return null
            val op = obj.str("op") ?: return null
            val path = obj.str("path") ?: return null
            val to = obj.str("to") ?: return null
            // 原位覆盖只允许宿主生成账本，不能加入 Python 的 FsTx.OPS。
            if (op == "replace_text" || op == "restore_text") {
                val id = obj.str("backup") ?: return null
                val before = obj.str("before") ?: return null
                val after = obj.str("after") ?: return null
                val sha = Regex("[0-9a-f]{64}")
                if (i != 0 || !id.startsWith("phone:") || id.length > 256 || !sha.matches(before) ||
                    !sha.matches(after) || before == after || st !in setOf("pending","done","failed_clean") ||
                    (st == "done" && obj.str("post") != "file:$after") ||
                    FsTx.Manifest(listOf(FsTx.Op(op, path, id, "$before:$after"))).fingerprint != fp) return null
            } else if (op !in FsTx.OPS || last[0]?.op in setOf("replace_text", "restore_text")) return null
            if (!validPath(path) || (if (op in setOf("move","copy")) !validPath(to) else to.isNotEmpty())) return null
            val current = Item(file,i,op,path,to,st,fp,"")
            when (st) {
                "pending", "noop" -> if (i != last.size || last.values.lastOrNull()?.state in
                    setOf("pending","unknown","failed","failed_clean") || (st == "noop" && op != "mkdir")) return null
                "done", "unknown", "failed", "failed_clean" ->
                    if (prev != current.copy(state = "pending")) return null
                else -> return null
            }
            last[i] = current
        }
        if (fp == null) return null
        return last.values.filter { it.state in setOf("pending","failed","unknown") }
    }
    fun unknown(lines: List<String>) = items(lines)?.isNotEmpty() ?: true
    private fun scan(f: File): List<Item> {
        check(f.length() <= MAX_JOURNAL)
        val bytes = f.readBytes()
        val raw = bytes.decodeToString(throwOnInvalidSequence = true)
        val rows = items(raw.split('\n'), f) ?: error("账本损坏")
        if (rows.isEmpty()) return rows
        val hash = digest(bytes)
        return rows.map { it.copy(snapshot = hash) }
    }
    private const val MAX_JOURNAL = 16L * 1024 * 1024
    private val NAME = Regex("[A-Za-z0-9_.-]{1,120}\\.jsonl")

    /** 读取类失败（目录/权限/链接/超限/读错）只阻断并提示重读，不给修复入口。返回 null 表示可信读到了全部字节。 */
    private fun readTrusted(dir: File, f: File): Pair<ByteArray?, String> {
        return try {
            if (!NAME.matches(f.name)) return null to "文件名不可信"
            val p = f.toPath()
            if (Files.isSymbolicLink(p) || !Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null to "不是普通文件"
            if (f.canonicalFile.parentFile != dir.canonicalFile) return null to "不在操作记录目录里"
            if (f.length() > MAX_JOURNAL) return null to "文件过大"
            f.readBytes() to ""
        } catch (e: Exception) { null to ("无法读取：" + (e.message ?: e.javaClass.simpleName)).take(80) }
    }
    /** 内容类损坏：编码/结构/顺序/确认绑定无效。返回类别，合法返回 null。 */
    private fun corruptKind(bytes: ByteArray): String? {
        val raw = try { bytes.decodeToString(throwOnInvalidSequence = true) } catch (_: Exception) { return "编码损坏" }
        return if (items(raw.split('\n')) == null) "结构或顺序无效" else null
    }

    // The old undo writer emitted {"state":"reverted","i":"0"}. Recognise
    // ONLY a fully closed transaction. Keep the executable parser strict:
    // this exception cannot authorize a replay, a repair or a second undo.
    private val legacyIndex = Regex("""\{"state":"reverted","i":"(0|[1-9][0-9]{0,2})"\}""")
    private fun closedLegacy(dir: File, f: File, raw: String): Boolean {
        if (!raw.endsWith("{\"state\":\"undone\"}\n")) return false
        // Previous repair evidence must still go through acceptedMatches.
        if (listOf(credFile(dir, f.name), archFile(dir, f.name), markFile(dir, f.name))
                .any { !Files.notExists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }) return false
        val rows = raw.dropLast(1).split('\n')
        if (rows.size !in 6..(3 * FsTx.MAX_OPS + 3)) return false
        val normalized = ArrayList<String>(rows.size)
        var committed = false
        var sawLegacy = false
        for ((index, line) in rows.withIndex()) {
            val obj = try { Json.parseToJsonElement(line).jsonObject } catch (_: Exception) { return false }
            if (obj.toString() != line) return false
            when (obj.str("state")) {
                "begin" -> if (index != 0 || obj.size != 2) return false
                "pending", "done", "noop" -> if (committed) return false
                "committed" -> {
                    if (committed || obj.size != 2) return false
                    committed = true
                }
                "reverted" -> {
                    if (!committed) return false
                    val i = legacyIndex.matchEntire(line)?.groupValues?.get(1) ?: return false
                    normalized.add("""{"state":"reverted","i":$i}""")
                    sawLegacy = true
                    continue
                }
                "undone" -> if (index != rows.lastIndex) return false
                else -> return false
            }
            normalized.add(line)
        }
        // Reuse every path, fingerprint, count, previous-state and completion check.
        return sawLegacy && items(normalized)?.isEmpty() == true
    }

    // Display only. Never copy arbitrary strings, paths or hashes into the UI.
    // Keep corruptKind stable because existing repair receipts bind that value.
    private val knownStates = setOf("begin", "pending", "done", "noop", "failed", "failed_clean",
        "unknown", "committed", "reverted", "resolved", "undone")
    private val filePrefix = Regex("""[0-9]+_([a-f0-9]{16})(?:_[A-Za-z0-9-]+)?\.jsonl""")

    private fun headerReason(obj: JsonObject, name: String): String {
        val state = obj.str("state")
        val problem = when {
            "state" !in obj -> "缺少 state"
            state == null -> "state 不是字符串"
            state != "begin" -> "应为 begin，实际为" +
                (if (state in knownStates) " $state" else "未识别状态")
            else -> null
        }
        val fp = obj.str("fingerprint")
        val fingerprint = when {
            "fingerprint" !in obj -> "缺少 fingerprint"
            fp == null -> "fingerprint 不是字符串"
            fp.length != 64 -> "fingerprint 长度为 ${fp.length}，要求 64"
            !fp.matches(Regex("[a-f0-9]{64}")) -> "fingerprint 含非小写十六进制字符"
            else -> null
        }
        val prefix = filePrefix.matchEntire(name)?.groupValues?.get(1)
        val match = if (prefix != null && fp != null && fp.length >= 16) {
            if (fp.startsWith(prefix)) "前 16 位与文件名一致" else "前 16 位与文件名不一致"
        } else null
        return listOfNotNull(problem, fingerprint, match).joinToString("，")
    }

    private fun headerSummary(rows: List<String>): String {
        // Bounded descriptive counts. They do not prove that a transaction finished.
        val counts = linkedMapOf<String, Int>()
        var last = ""
        var strings = 0
        for (row in rows) {
            if (row.isBlank()) continue
            val obj = try { Json.parseToJsonElement(row) as? JsonObject } catch (_: Exception) { null }
            val st = obj?.str("state")?.takeIf { it in knownStates } ?: "其他"
            if (st == "reverted" && obj?.str("i") != null) strings++
            counts[st] = (counts[st] ?: 0) + 1
            last = st
        }
        val summary = counts.entries.joinToString("、") { "${it.key}×${it.value}" }
        val extra = if (strings > 0) "，字符串撤回序号×$strings" else ""
        return "仅供排查：$summary$extra，末条 $last"
    }

    private fun detail(raw: String, name: String): String {
        var line = 0
        val rows = raw.split('\n')
        parse(rows, null) { line = it }
        if (line == 0) return "缺少开始记录"
        val row = rows[line - 1]
        val obj = try { Json.parseToJsonElement(row) as? JsonObject } catch (_: Exception) { null }
        val reason = when {
            obj == null -> "这一行不是完整的 JSON 对象"
            line == rows.indexOfFirst { it.isNotBlank() } + 1 -> {
                val why = headerReason(obj, name)
                if (raw.length <= 64 * 1024 && rows.size <= 3 * FsTx.MAX_OPS + 4)
                    "开始记录无效：$why。" + headerSummary(rows)
                else "开始记录无效：$why"
            }
            legacyIndex.matches(row) -> "旧版撤回序号，无法核实整笔撤回"
            else -> "字段、状态顺序或核对凭证无效"
        }
        return "第 ${line} 行，$reason"
    }

    @Synchronized fun unresolved(dir: File): List<Item> {
        val files = dir.listFiles { f -> f.name.endsWith(".jsonl") } ?: error("无法读取操作记录目录")
        return files.sortedBy { it.name }.flatMap { f ->
            val (bytes, why) = readTrusted(dir, f)
            if (bytes == null) return@flatMap listOf(Item(f, -1, "", why, "", "unreadable", "", ""))
            val kind = corruptKind(bytes)
            if (kind == null) {
                try { scan(f) } catch (_: Exception) { listOf(Item(f, -1, "", "重读时变化", "", "unreadable", "", "")) }
            } else if (acceptedMatches(dir, f.name, bytes, kind)) emptyList()
            else {
                val raw = if (kind == "编码损坏") null else bytes.decodeToString(throwOnInvalidSequence = true)
                if (raw != null && closedLegacy(dir, f, raw)) emptyList()
                else listOf(Item(f, -1, "", raw?.let { detail(it, f.name) } ?: kind,
                    bytes.size.toString(), "corrupt", "", digest(bytes)))
            }
        } + orphanProofs(dir, files.map { it.name }.toSet())
    }

    /** 只有接管凭证/标记、原件却不在：继续阻断（不能拿“没有账本”当已修复）。 */
    private fun orphanProofs(dir: File, journals: Set<String>): List<Item> {
        val rd = repairDir(dir)
        if (!rd.exists()) return emptyList()
        val names = rd.listFiles() ?: error("无法读取修复记录目录")
        return names.mapNotNull { f ->
            val n = f.name
            val j = when { n.endsWith(".accept.json") -> n.removeSuffix(".accept.json"); n.endsWith(".unsynced") -> n.removeSuffix(".unsynced"); else -> null }
            if (j != null && j !in journals) Item(f, -1, "", "接管凭证没有对应的原记录", "", "unreadable", "", "") else null
        }.distinctBy { it.journal?.name }
    }

    // ---------- 损坏账本：保留原件并由本机用户接管未核实结果（GPT DESIGN-aed45a3 第 1 项） ----------
    private fun repairDir(dir: File) = File(dir, "repair")
    private fun credFile(dir: File, name: String) = File(repairDir(dir), "$name.accept.json")
    private fun archFile(dir: File, name: String) = File(repairDir(dir), "$name.orig")
    private val CRED_KEYS = setOf("schema", "journal", "sha256", "length", "kind", "archive", "at", "by", "result")

    /** 只有原件仍是同一损坏内容、凭证完整匹配、归档逐字节一致，才算“用户已接管”。其余一律继续阻断。 */
    private fun acceptedMatches(dir: File, name: String, bytes: ByteArray, kind: String, ignoreMarker: Boolean = false): Boolean = try {
        val cf = credFile(dir, name); val af = archFile(dir, name)
        if (!cf.isFile || !af.isFile || af.length() != bytes.size.toLong() || cf.length() > 4096 || (!ignoreMarker && markFile(dir, name).exists())) false else {
            val text = cf.readText()
            val o = Json.parseToJsonElement(text).jsonObject
            // 拒绝重复键：重新序列化后键数必须一致
            val keyCount = Regex("\"([a-z0-9]+)\"\\s*:").findAll(text).count()
            o.keys == CRED_KEYS && keyCount == CRED_KEYS.size &&
                o.str("journal") == name && o.str("archive") == af.name && o.str("by") == "user" &&
                o.str("result") == "accepted_unknown" && o.str("kind") == kind &&
                (o["schema"] as? JsonPrimitive)?.intOrNull == 1 &&
                o.str("sha256") == digest(bytes) && (o["length"] as? JsonPrimitive)?.longOrNull == bytes.size.toLong() &&
                af.readBytes().contentEquals(bytes)
        }
    } catch (_: Exception) { false }

    /** 一次性预览票据：只认当前一张，用一次即作废；重启后失效（只在内存）。调用方不能传任意路径。 */
    class RepairTicket internal constructor(internal val dir: File, val name: String, val sha256: String,
                                            val length: Long, val kind: String, internal val gen: Long,
                                            internal val review: String? = null) {
        fun confirmationBody(): String = buildString {
            append("记录 ").append(name).append("，摘要 ").append(sha256.take(12)).append("\n")
            if (review != null) {
                append(review)
                append("\n只想查看或尚未核对完，请点取消。\n")
            }
            append("确认并通过身份验证后，系统会保留原件并解除这份记录的阻断。结果仍未核实，不会重试、恢复文件或再次撤回。")
        }
    }
    @Volatile private var ticket: RepairTicket? = null
    private var gen = 0L
    @Synchronized fun preview(dir: File, item: Item): RepairTicket {
        check(item.state == "corrupt" && item.journal != null) { "这一项不是损坏记录" }
        val f = item.journal
        val (bytes, why) = readTrusted(dir, f)
        checkNotNull(bytes) { why }
        val kind = corruptKind(bytes) ?: error("记录已不是损坏状态，请重新读取")
        val hash = digest(bytes)
        check(hash == item.snapshot && bytes.size.toString() == item.to) { "记录在预览前已变更，请重新读取" }
        check(kind == "编码损坏" || !closedLegacy(dir, f, bytes.decodeToString(throwOnInvalidSequence = true))) {
            "已核实旧版撤回，无需接管"
        }
        val review = if (kind == "编码损坏" || bytes.size > 65536) null
            else HeaderlessReview.describe(bytes.decodeToString(throwOnInvalidSequence = true))
        return RepairTicket(dir, f.name, hash, bytes.size.toLong(), kind, ++gen, review).also { ticket = it }
    }
    @Synchronized fun cancelPreview() { ticket = null }
    @Synchronized fun cancelPreview(expected: RepairTicket) {
        if (ticket === expected) ticket = null
    }

    /**
     * 目录项持久化（GPT DECISION-18a4abb）：Android 上用 Os.open + Os.fsync，失败就抛出、继续阻断。
     * 只有 JVM 单元测试会替换它（没有 android.system.Os）。
     */
    @Volatile internal var dirSync: (File) -> Unit = { d ->
        val fd = android.system.Os.open(d.path, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
    }
    private fun syncDir(d: File) = dirSync(d)
    private fun markFile(dir: File, name: String) = File(repairDir(dir), "$name.unsynced")

    /** 在 UpgradeGate.repair（独占）里调用。凭证是唯一生效点；任何一步失败都不报成功、继续阻断。原 .jsonl 不改。 */
    @Synchronized fun acceptCorrupt(t: RepairTicket) {
        check(t === ticket) { "这次确认已过期，请重新查看" }
        ticket = null
        val dir = t.dir; val f = File(dir, t.name)
        fun reread(): ByteArray {
            val (b, why) = readTrusted(dir, f); checkNotNull(b) { why }
            check(digest(b) == t.sha256 && b.size.toLong() == t.length) { "记录在确认前已变更，请重新查看" }
            check(corruptKind(b) == t.kind) { "记录状态已变更，请重新查看" }
            return b
        }
        val bytes = reread()
        val rd = repairDir(dir).also { it.mkdirs() }
        val af = archFile(dir, t.name); val cf = credFile(dir, t.name)
        if (cf.exists()) check(acceptedMatches(dir, t.name, bytes, t.kind, ignoreMarker = true)) { "已有不一致的接管凭证，已保持阻断" }
        // 1) 归档副本：临时文件 → 同步 → 回读比对 → 原子发布；已有且一致则幂等跳过，不一致则拒绝，不覆盖
        if (af.exists()) check(af.length() == bytes.size.toLong() && af.readBytes().contentEquals(bytes)) { "已有归档与原件不一致，已保持阻断" }
        else {
            val tmp = File.createTempFile("arch-", ".tmp", rd)
            try {
                FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                check(tmp.readBytes().contentEquals(bytes)) { "归档回读不一致" }
                Files.move(tmp.toPath(), af.toPath(), ATOMIC_MOVE)
                syncDir(rd)
            } finally { tmp.delete() }
        }
        // 2) 再次核对原件
        check(reread().contentEquals(bytes))
        // 3) 发布凭证（唯一生效点）。先置“未同步”标记：目录同步成功前凭证不生效；中途死亡或同步失败继续阻断，再点一次可幂等补完。
        val mk = markFile(dir, t.name)
        if (!mk.exists()) { FileOutputStream(mk).use { it.write(1); it.fd.sync() }; syncDir(rd) }
        if (!cf.exists()) {
            val cred = buildJsonObject {
                put("schema", 1); put("journal", t.name); put("sha256", t.sha256); put("length", t.length)
                put("kind", t.kind); put("archive", af.name); put("at", System.currentTimeMillis())
                put("by", "user"); put("result", "accepted_unknown")
            }.toString()
            val tmp = File.createTempFile("cred-", ".tmp", rd)
            try {
                FileOutputStream(tmp).use { it.write(cred.toByteArray()); it.fd.sync() }
                Files.move(tmp.toPath(), cf.toPath(), ATOMIC_MOVE)
                syncDir(rd)
            } finally { tmp.delete() }
        }
        syncDir(rd)   // 凭证目录项落盘；失败抛出，标记留着
        check(mk.delete()) { "未能清除未同步标记，已保持阻断" }
        syncDir(rd)
        // 4) 重扫确认生效
        check(acceptedMatches(dir, t.name, reread(), t.kind)) { "接管凭证没有生效，已保持阻断" }
    }

    /** 这本账本是否是“用户已接管的损坏记录”（不能撤回）。 */
    @Synchronized fun isAcceptedCorrupt(dir: File, f: File): Boolean {
        val (b, _) = readTrusted(dir, f)
        if (b == null) return false
        val kind = corruptKind(b) ?: return false
        return acceptedMatches(dir, f.name, b, kind)
    }
    fun anyUnknown(dir: File) = try { unresolved(dir).isNotEmpty() } catch (_: Exception) { true }

    @Synchronized fun resolveByUser(item: Item) {
        val f = requireNotNull(item.journal)
        check(item.i >= 0 && item in scan(f)) { "记录已变化或损坏，请重新核对" }
        val original = f.readBytes()
        check(digest(original) == item.snapshot)
        val prefix = if (original.lastOrNull() == 10.toByte()) original else original + 10.toByte()
        val rec = buildJsonObject {
            put("state","resolved"); put("by","user"); put("at",System.currentTimeMillis())
            put("fingerprint",item.fingerprint); put("i",item.i); put("prior",digest(prefix))
        }
        val tmp = File.createTempFile("review-", ".tmp", f.parentFile)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(prefix); out.write((rec.toString() + "\n").toByteArray()); out.fd.sync()
            }
            check(scan(tmp).none { it.i == item.i } && item in scan(f))
            Files.move(tmp.toPath(), f.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            check(scan(f).none { it.i == item.i })
        } finally { tmp.delete() }
    }
    fun conflicts(item: Item, paths: Collection<String>): Boolean {
        if (item.i < 0) return true
        return listOf(item.path,item.to).filter { it.isNotEmpty() }.any { old ->
            paths.any { old.substringBefore('/').equals(it.substringBefore('/'), ignoreCase = true) }
        }
    }
}
