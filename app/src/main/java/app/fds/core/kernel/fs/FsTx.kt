package app.fds.core.kernel.fs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 程序即行动·文件地基：事务。
 * 程序在预演里只能产生一份变更清单；内核验证清单、自己生成给人看的说明、批准后只执行清单（不再运行程序）。
 *
 * 1.9.138 按 GPT 审计修正：
 * - 提交必须带「已批准的指纹」，并在提交时重新验证整份清单和每条路径的授权范围（A02/B04）。
 * - 指纹不再截断；清单不可变；不相干的字段一律丢弃（B05/C02）。
 * - 本来就存在的文件夹 mkdir 记为 noop，撤回不删（C01）。
 * - 做完记下「做完时的样子」（post），撤回前核对；后来被人改过就不动，报冲突（C03）。
 * - 回收站位置在动手前就写进账本；跨盘移动先复制、核对、再删源（C04/C05）。
 * - 撤回逐条记账，只有全部撤成才结束；可以再次撤回剩下的（C06）。
 * - 做到一半崩溃的条目（只有 pending）撤回时先看现实，确定不了就报「不确定」，不硬做。
 * 不依赖 Android，可以直接单元测试。
 */
object FsTx {
    const val MAX_OPS = 500
    const val MAX_TEXT = 200_000
    val OPS = setOf("mkdir", "move", "copy", "write_text", "trash")

    data class Op(val op: String, val path: String, val to: String = "", val text: String = "")

    class Manifest(ops: List<Op>) {
        val ops: List<Op> = java.util.Collections.unmodifiableList(ArrayList(ops))   // 防御性复制，JVM 层也不可改
        val fingerprint: String by lazy {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            for (o in this.ops) {
                for (part in listOf(o.op, o.path, o.to, o.text)) { md.update(part.length.toString().toByteArray()); md.update(':'.code.toByte()); md.update(part.toByteArray()) }
                md.update(';'.code.toByte())
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""

    /** 只保留每种操作用得到的字段；不是对象的条目变成无效操作，由 validate 拒绝（不再悄悄忽略）。 */
    fun parse(ops: JsonArray): Manifest = Manifest(ops.map { e ->
        val o = e as? JsonObject ?: return@map Op("(不是对象)", "")
        val op = s(o, "op")
        Op(op, norm(s(o, "path")),
            if (op == "move" || op == "copy") norm(s(o, "to")) else "",
            if (op == "write_text") s(o, "text") else "")
    })

    /** 统一成「相对手机存储根目录」的写法：Download/a.pdf。 */
    fun norm(p: String): String {
        var t = p.removePrefix("手机:").replace('\\', '/')
        for (pre in listOf("/storage/emulated/0", "/sdcard")) if (t == pre || t.startsWith("$pre/")) t = t.removePrefix(pre)
        return t.trim('/').split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }

    /** 内核的硬边界：哪些路径程序碰不得（返回原因）。 */
    fun forbidden(rel: String): String? {
        if (rel.isEmpty()) return "不能动存储根目录本身"
        val parts = rel.split('/')
        if (parts.any { it == ".." }) return "路径里不能有 .."
        val top = parts[0]
        if (top.equals("Android", true)) return "不能动 Android 文件夹（其他应用的数据）"
        if (top.startsWith(".")) return "不能动隐藏的系统文件夹"
        return null
    }

    /** 严格的目录边界：真实路径必须在 root 里面（不是前缀相同的兄弟目录）。 */
    fun inside(root: File, rel: String): Boolean {
        val r = root.canonicalPath
        val c = File(root, rel).canonicalPath
        return c.startsWith("$r/")
    }

    /**
     * 执行前验证：按顺序在「虚拟状态」上走一遍，确认每条都能做、不会覆盖、不出边界、在授权范围内。
     * [scope] 返回非空就是这个路径不在用户授权的范围里。返回问题列表，空 = 合格。
     */
    fun validate(m: Manifest, root: File, scope: (String) -> String? = { null }): List<String> {
        val p = ArrayList<String>()
        if (m.ops.isEmpty()) return listOf("清单为空，没有需要改动的内容")
        if (m.ops.size > MAX_OPS) p.add("一次最多 $MAX_OPS 条变更，这份有 " + m.ops.size + " 条")
        val exists = HashMap<String, Boolean>()   // 虚拟状态：路径 -> 是否存在
        fun real(rel: String) = File(root, rel)
        fun ex(rel: String): Boolean {
            exists[rel]?.let { return it }
            // 祖先被挪走/删掉了，它也就不在了
            var a = rel
            while (a.contains('/')) { a = a.substringBeforeLast('/'); if (exists[a] == false) return false }
            return real(rel).exists()
        }
        fun gone(rel: String) { exists[rel] = false; exists.keys.filter { it.startsWith("$rel/") }.forEach { exists[it] = false } }
        for ((i, o) in m.ops.withIndex()) {
            val n = "第 ${i + 1} 条（${o.op} ${o.path}）"
            if (o.op !in OPS) { p.add("$n：不认识的操作"); continue }
            val paths = listOf(o.path) + (if (o.op == "move" || o.op == "copy") listOf(o.to) else emptyList())
            var bad = false
            for (x in paths) {
                if (x.isEmpty()) { p.add("$n：缺少路径"); bad = true; continue }
                forbidden(x)?.let { p.add("$n：$it"); bad = true }
                if (!bad && !inside(root, x)) { p.add("$n：路径超出手机存储范围"); bad = true }
                if (!bad) scope(x)?.let { p.add("$n：$it"); bad = true }
            }
            if (bad) continue
            if ((o.op == "move" || o.op == "copy") && (o.to == o.path || o.to.startsWith(o.path + "/"))) { p.add("$n：不能移动到自身内部"); continue }
            when (o.op) {
                "mkdir" -> if (ex(o.path)) { if (!(real(o.path).isDirectory || exists[o.path] == true)) p.add("$n：同名文件已存在") } else exists[o.path] = true
                "move", "copy" -> {
                    if (!ex(o.path)) p.add("$n：源文件不存在")
                    else if (ex(o.to)) p.add("$n：目标 ${o.to} 已存在，不覆盖")
                    else if (o.to.contains('/') && !ex(o.to.substringBeforeLast('/'))) p.add("$n：目标文件夹 " + o.to.substringBeforeLast('/') + " 不存在（先 mkdir）")
                    else { exists[o.to] = true; if (o.op == "move") gone(o.path) }
                }
                "write_text" -> {
                    if (ex(o.path)) p.add("$n：文件已存在，不覆盖")
                    else if (o.text.length > MAX_TEXT) p.add("$n：内容过长")
                    else if (o.path.contains('/') && !ex(o.path.substringBeforeLast('/'))) p.add("$n：文件夹不存在（先 mkdir）")
                    else exists[o.path] = true
                }
                "trash" -> if (!ex(o.path)) p.add("$n：要移入回收站的文件不存在") else gone(o.path)
            }
        }
        return p
    }

    /** 给人看的说明：由内核根据真实清单生成，不用 AI 写的描述。 */
    fun card(m: Manifest): String {
        val by = m.ops.groupBy { it.op }
        val sb = StringBuilder()
        sb.append("将要改动你手机上的文件（共 ").append(m.ops.size).append(" 条，指纹 ").append(m.fingerprint.take(8)).append("）：\n")
        fun show(op: String, title: String, line: (Op) -> String) {
            val l = by[op] ?: return
            sb.append("• ").append(title).append(" ").append(l.size).append(" 个\n")
            l.take(8).forEach { sb.append("   ").append(line(it)).append('\n') }
            if (l.size > 8) sb.append("   …还有 ").append(l.size - 8).append(" 个（完整清单在执行记录里）\n")
        }
        show("trash", "移入回收站（30 天内可恢复）") { it.path }
        show("move", "移动") { it.path + " → " + it.to }
        show("copy", "复制") { it.path + " → " + it.to }
        show("write_text", "新建文件") { it.path + "（" + it.text.length + " 字）" }
        show("mkdir", "新建文件夹") { it.path }
        sb.append("不会覆盖已有文件；执行后通常可以撤回（之后被你改过的文件撤回时会跳过并告诉你）。")
        return sb.toString()
    }

    /** 文件或文件夹做完时的样子：撤回前用它核对「还是不是我们放在那里的那个」。 */
    fun stamp(f: File): String {
        if (!f.exists()) return "none"
        if (f.isFile) {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n <= 0) break; md.update(b, 0, n) } }
            return "f:" + f.length() + ":" + md.digest().joinToString("") { "%02x".format(it) }.take(32)
        }
        // 每个文件的内容、每个空文件夹都算进去：以前只看个数、总大小和名字，等长的改动看不出来
        val md = java.security.MessageDigest.getInstance("SHA-256"); var n = 0; var size = 0L
        for (x in f.walkTopDown().onFail { _, e -> throw e }.sortedBy { it.relativeTo(f).path }) {
            val rel = x.relativeTo(f).path
            if (x.isDirectory) { md.update("d $rel\u0000".toByteArray()); continue }
            n++; size += x.length(); md.update(("f " + rel + "\u0000" + stamp(x) + "\u0000").toByteArray())
        }
        return "D:" + n + ":" + size + ":" + md.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    /** 还是不是当时的样子。旧账本里的文件夹只记了个数、大小和名字（d: 开头），按旧办法核对。 */
    private fun same(f: File, post: String): Boolean = try {
        if (!post.startsWith("d:")) stamp(f) == post
        else f.isDirectory && f.walkTopDown().filter { it.isFile }.toList().let { l -> "d:" + l.size + ":" + l.sumOf { it.length() } + ":" + l.map { it.relativeTo(f).path }.sorted().hashCode() == post }
    } catch (e: Exception) { false }

    class Result(val done: Int, val stoppedAt: Int, val why: String, val uncertain: Boolean = false) { val ok get() = stoppedAt < 0 }

    /**
     * 执行清单。只接受与 [approved] 指纹一致、并且此刻重新验证仍然合格的清单。
     * 每条先写账本（pending，含回收站位置）再动手，做完记 done + 做完时的样子；现实和预演对不上就停。
     * [trashDest] 给出这个文件在回收站里的位置（只算位置，不动手）。
     */
    /** 这条行动要的授权范围键（写哪个顶层文件夹）。 */
    // 1.9.142：按实际动作区分读写：copy 的源只读，其余都是写
    fun writeKeys(o: Op): List<String> {
        fun top(p: String) = p.substringBefore('/')
        return when (o.op) {
            "copy" -> listOf("file.read:" + top(o.path), "file.write:" + top(o.to))
            "move" -> listOf("file.write:" + top(o.path), "file.write:" + top(o.to))
            else -> listOf("file.write:" + top(o.path))
        }
    }
    fun writeKeys(m: Manifest): Set<String> = m.ops.flatMap { writeKeys(it) }.toSet()

    /**
     * 1.9.142：只接受统一授权库签发的提交许可，按 UNIFIED_GRANT §9 走 start → 每条 check → finally close。
     * start 原子成功才写账本；start 失败的调用方不关别人的许可；失败/未知不重试。
     */
    interface Gate {
        fun start(): Boolean
        fun check(resourceKey: String): Boolean
        fun close(outcome: app.fds.core.kernel.grant.Outcome)
    }

    fun apply(m: Manifest, permit: app.fds.core.kernel.grant.CommitPermit, gate: Gate,
              root: File, journal: File, trashDest: (File) -> File,
              scope: (String) -> String? = { null }, isCancelled: () -> Boolean = { false }): Result {
        // 1.9.143：前置检查失败是终结的——这张许可作废，不允许自动重试，要重新预演、重新审批。
        // 只作废仍是 READY 的：用 start 原子拿下再 close；start 失败说明别人在用或已失效，不碰。
        fun refuse(why: String): Result { if (gate.start()) gate.close(app.fds.core.kernel.grant.Outcome.FAILED); return Result(0, 0, why) }
        if (permit.manifestHash != m.fingerprint) return refuse("清单和你批准的不是同一份，未执行")
        if (!permit.scope.keys.containsAll(writeKeys(m))) return refuse("许可范围和清单不符，未执行")
        val problems = validate(m, root, scope)
        if (problems.isNotEmpty()) return refuse("执行前复查未通过，未执行：" + problems.first())
        if (!journal.exists() && !journalRoom(journal)) return refuse("文件操作记录已达上限或目录不可读，已保留原记录，本次未执行")
        if (!gate.start()) return Result(0, 0, "授权已失效或已被用过（任务结束、超时或被停止），未执行")
        var outcome = app.fds.core.kernel.grant.Outcome.UNKNOWN
        try {
            val r = applyStarted(m, gate, root, journal, trashDest, scope, isCancelled)
            outcome = when {
                r.ok -> app.fds.core.kernel.grant.Outcome.DONE
                r.uncertain || r.done > 0 -> app.fds.core.kernel.grant.Outcome.UNKNOWN
                else -> app.fds.core.kernel.grant.Outcome.FAILED
            }
            return r
        } finally {
            gate.close(outcome)
        }
    }

    // 16 MiB per journal (scanner limit). Reserve space before opening another
    // transaction. Never age out an unknown result, undo history or repair proof.
    internal fun journalRoom(journal: File): Boolean = try {
        val dir = journal.absoluteFile.parentFile!!
        !journal.exists() && (java.nio.file.Files.notExists(dir.toPath()) || run {
            val files = checkNotNull(dir.listFiles())
            files.size < 4096 && files.asSequence().filter { it.isFile }.sumOf { it.length() } <= 240L * 1024 * 1024
        })
    } catch (_: Exception) { false }

    private fun applyStarted(m: Manifest, gate: Gate, root: File, journal: File, trashDest: (File) -> File,
                             scope: (String) -> String?, isCancelled: () -> Boolean): Result {
        journal.parentFile?.mkdirs()
        check(journal.createNewFile()) { "文件操作记录已存在" }
        journal.writeText(buildJsonObject { put("state", "begin"); put("fingerprint", m.fingerprint) }.toString() + "\n")
        var done = 0
        for ((i, o) in m.ops.withIndex()) {
            if (isCancelled()) return Result(done, i, "你按了停止")
            if (writeKeys(o).any { !gate.check(it) }) return Result(done, i, "授权已失效或不在范围内（任务结束、超时或被停止），已停下")
            val src = File(root, o.path)
            val dst = if (o.to.isNotEmpty()) File(root, o.to) else null
            // 提交前再核对一次现实（预演之后文件可能被动过）和授权范围
            val mismatch = scope(o.path) ?: dst?.let { scope(o.to) } ?: when (o.op) {
                "move", "copy" -> if (!src.exists()) "源文件已不存在" else if (dst!!.exists()) "目标位置已有文件" else null
                "trash" -> if (!src.exists()) "文件已不存在" else null
                "write_text" -> if (src.exists()) "文件已存在" else null
                "mkdir" -> if (src.exists() && !src.isDirectory) "同名文件已存在" else null
                else -> null
            }
            if (mismatch != null) return Result(done, i, "第 ${i + 1} 条：" + mismatch + "（和预演时不一样，已停下）")
            if (o.op == "mkdir" && src.isDirectory) { journal.appendText(line(i, o, "noop", "", "") + "\n"); continue }   // C01
            val bin = try { if (o.op == "trash") trashDest(src) else null }
                catch (e: Exception) { return Result(done, i, e.message ?: "回收站不可用") }
            // Reserve both rows and later review/undo markers before touching this file.
            val pending = (line(i, o, "pending", bin?.path ?: "", "") + "\n").toByteArray()
            if (journal.length() + 2L * pending.size + 512 > 15L * 1024 * 1024)
                return Result(done, i, "操作记录过大，已停止，请拆分清单")
            // The intent must reach stable storage before any filesystem mutation.
            java.io.FileOutputStream(journal, true).use { out ->
                out.write(pending)
                out.fd.sync()
            }
            try {
                when (o.op) {
                    "mkdir" -> if (!src.mkdirs()) throw IllegalStateException("无法新建文件夹")
                    "move" -> moveSafely(src, dst!!)
                    "copy" -> { src.copyRecursively(dst!!); if (stamp(dst) != stamp(src)) throw IllegalStateException("复制后核对不一致") }
                    "write_text" -> { src.writeText(o.text); if (src.readText() != o.text) throw IllegalStateException("写入后核对不一致") }
                    "trash" -> moveSafely(src, bin!!)
                }
            } catch (e: Exception) {
                // A failed mutation may have created parent directories or changed content.
                journal.appendText(line(i, o, "unknown", bin?.path ?: "", "") + "\n")
                return Result(done, i, "第 ${i + 1} 条结果不明，请在「本机」里核对：" +
                    (e.message ?: e.javaClass.simpleName).take(80), uncertain = true)
            }
            val post = when (o.op) { "move", "copy" -> stamp(dst!!); "trash" -> stamp(bin!!); else -> stamp(src) }
            journal.appendText(line(i, o, "done", bin?.path ?: "", post) + "\n")
            done++
        }
        journal.appendText(buildJsonObject { put("state", "committed"); put("count", done) }.toString() + "\n")
        return Result(done, -1, "")
    }

    /** 移动：能改名就改名；跨盘时先复制、核对一致，再删源（复制中断不会丢源文件）。 */
    fun moveSafely(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return
        val before = stamp(src)
        try { src.copyRecursively(dst) } catch (e: Exception) { dst.deleteRecursively(); throw e }
        if (stamp(dst) != before) { dst.deleteRecursively(); throw IllegalStateException("复制后校验不一致，源文件未改动") }
        if (!src.deleteRecursively()) throw IllegalStateException("已复制，但删不掉源文件")
    }

    private fun line(i: Int, o: Op, state: String, bin: String, post: String): String = buildJsonObject {
        put("i", i); put("op", o.op); put("path", o.path); put("to", o.to); put("state", state); put("extra", bin); put("post", post)
    }.toString()

    private fun entries(journal: File): List<JsonObject> =
        journal.readLines().mapNotNull { try { Json.parseToJsonElement(it) as? JsonObject } catch (e: Exception) { null } }

    /** 账本是否已经全部撤回完。 */
    fun fullyUndone(journal: File): Boolean = journal.exists() && entries(journal).any { s(it, "state") == "undone" }

    /**
     * 按账本反向撤回。逐条记账（reverted），可以重复执行继续撤回剩下的；只有全部撤成才写 undone。
     * 每条先核对「还是不是我们放在那里的那个」，被人改过就跳过并报冲突。返回撤回了几条和没撤成的原因。
     */
    fun undo(root: File, journal: File): Pair<Int, List<String>> {
        if (!journal.exists()) return 0 to listOf("没有账本")
        val review = app.fds.update.JournalScan.items(journal.readLines())
        if (review == null || review.isNotEmpty()) return 0 to listOf("操作记录损坏或结果不明，未撤回")
        val all = entries(journal)
        if (all.any { s(it, "op") in setOf("replace_text", "restore_text") })
            return 0 to listOf("请在手机文件原位操作中核对权限并撤回")
        val reverted = all.filter { s(it, "state") in setOf("reverted", "resolved") }.map { s(it, "i") }.toSet()
        val byI = LinkedHashMap<String, JsonObject>()
        for (e in all) { val i = s(e, "i"); if (i.isNotEmpty() && s(e, "state") in setOf("pending", "done", "failed", "failed_clean", "unknown", "noop")) byI[i] = e }   // 每条取最后状态
        var n = 0
        val problems = ArrayList<String>()
        for ((i, e) in byI.entries.reversed()) {
            if (i in reverted) continue
            val st = s(e, "state")
            if (st == "noop") continue
            val op = s(e, "op")
            val src = File(root, s(e, "path")); val to = s(e, "to"); val dst = if (to.isNotEmpty()) File(root, to) else null
            val bin = s(e, "extra").takeIf { it.isNotEmpty() }?.let { File(it) }
            val placed: File? = when (op) { "move", "copy" -> dst; "trash" -> bin; else -> src }
            try {
                val post = s(e, "post")
                if (st == "failed_clean") continue
                if (st != "done" || placed == null || post.isEmpty() || !same(placed, post)) {
                    problems.add((placed?.name ?: src.name) + "：整理后已被修改或移除，未撤回，以免丢失后续改动")
                    continue
                }
                // 旧记录看不出文件夹里有没有等长的改动，删副本会丢东西：留着，由用户自己决定
                if (op == "copy" && post.startsWith("d:")) { problems.add(placed.name + "：旧版本的操作记录无法核对副本内容，已保留副本"); continue }
                when (op) {
                    "mkdir" -> if (src.isDirectory && src.list()?.isEmpty() == true && src.delete()) Unit else { problems.add(src.name + " 文件夹非空，未删除"); continue }
                    "move" -> { if (src.exists()) throw IllegalStateException("原位置已有文件"); moveSafely(dst!!, src) }
                    "copy" -> check(dst!!.deleteRecursively()) { "删除副本失败" }
                    "write_text" -> check(src.delete()) { "删除文件失败" }
                    "trash" -> { if (src.exists()) throw IllegalStateException("原位置已有文件"); moveSafely(bin!!, src) }
                }
                journal.appendText(rev(i.toInt()))
                n++
            } catch (x: Exception) { problems.add(src.name + "：" + (x.message ?: "").take(60)) }
        }
        if (problems.isEmpty()) journal.appendText(buildJsonObject { put("state", "undone") }.toString() + "\n")
        return n to problems
    }

    private fun rev(i: Int) = buildJsonObject { put("state", "reverted"); put("i", i) }.toString() + "\n"
}
