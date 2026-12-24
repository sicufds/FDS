package app.fds.core.kernel.fs

import app.fds.UndoStore
import app.fds.update.JournalScan
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.*
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.*

/** 仅宿主构造的单文件替换，不向脚本开放新操作码。 */
internal class PhoneSwap(
    val id: String, val path: String, val before: String, val restore: Boolean, bytes: ByteArray
) {
    private val payload = bytes.copyOf()
    val size = payload.size.toLong()
    val after = hash(payload)
    val op = if (restore) "restore_text" else "replace_text"
    val fingerprint = FsTx.Manifest(listOf(FsTx.Op(op, path, id, "$before:$after"))).fingerprint

    init {
        require(id.startsWith("phone:") && id.length <= 256 && before.matches(Regex("[0-9a-f]{64}")))
        require(FsTx.norm(path) == path && FsTx.forbidden(path) == null && path.length <= 4096)
        require(path.none { Character.getType(it) == Character.FORMAT.toInt() || it == '\u2028' || it == '\u2029' })
        require(payload.size <= LIMIT && after != before) { "内容相同或超过 1 MiB" }
        checkText(payload)
    }

    fun stage(file: File) {
        FileOutputStream(file).use { it.write(payload); it.fd.sync() }
    }

    companion object {
        const val LIMIT = 1024 * 1024
        fun hash(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it) }
        private fun checkText(data: ByteArray) {
            require(0.toByte() !in data) { "仅支持 UTF-8 文本" }
            data.decodeToString(throwOnInvalidSequence = true)
        }
        fun read(file: File): ByteArray {
            check(file.canonicalFile == file && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
            require(file.length() <= LIMIT) { "本批仅支持 1 MiB 以内的文件" }
            val data = Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    check(n > 0 && out.size() + n <= LIMIT)
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            checkText(data)
            return data
        }
    }
}

/** 与普通 FsTx 共用目录、执行互斥、容量和未决冲突检查。调用方提供每次都重新解析权限的闭包。 */
internal fun FsTx.replacePhone(
    tx: PhoneSwap, approved: String, root: File, dir: File, store: UndoStore,
    authorize: () -> File
) = synchronized(JournalScan) {
    check(approved == tx.fingerprint) { "确认内容已变化" }
    val target = File(root.canonicalFile, tx.path)
    fun recheck() {
        check(authorize() == target && target.canonicalFile == target)
        check(PhoneSwap.hash(PhoneSwap.read(target)) == tx.before) { "文件已变化，请重新预览" }
    }
    recheck()
    check(dir.isDirectory && JournalScan.unresolved(dir).none { JournalScan.conflicts(it, listOf(tx.path)) }) {
        "有未核实的文件操作，已停止"
    }
    val journal = File(dir, "phone-" + UUID.randomUUID() + ".jsonl")
    check(journalRoom(journal) && journal.createNewFile()) { "操作记录不可用" }
    fun append(state: String) {
        val row = buildJsonObject {
            put("state", state)
            if (state == "begin") put("fingerprint", tx.fingerprint)
            else if (state == "committed") put("count", 1)
            else {
                put("i", 0); put("op", tx.op); put("path", tx.path); put("to", "")
                put("backup", tx.id); put("before", tx.before); put("after", tx.after)
                if (state == "done") put("post", "file:" + tx.after)
            }
        }
        FileOutputStream(journal, true).use { it.write((row.toString() + "\n").toByteArray()); it.fd.sync() }
    }
    append("begin")
    append("pending")
    JournalScan.dirSync(dir)
    val parent = checkNotNull(target.parentFile)
    var attempted = false
    var staged: File? = null
    try {
        val tmp = File.createTempFile(".fds-", ".tmp", parent)
        staged = tmp
        tx.stage(tmp)
        check(PhoneSwap.hash(PhoneSwap.read(tmp)) == tx.after)
        recheck()
        store.phoneTransaction(tx.id, target, tx.before, tx.after, tx.restore, JournalScan.dirSync) { entering ->
            check(PhoneSwap.hash(PhoneSwap.read(tmp)) == tx.after)
            recheck()
            check(authorize() == target) { "提交前权限已变化" }
            entering()
            attempted = true
            Files.move(tmp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            JournalScan.dirSync(parent)
        }
        append("done")
        append("committed")
    } catch (e: Exception) {
        // 替换之前的已知失败可安全重试。进入原子移动以后，失败一律保留未决。
        if (!attempted) append("failed_clean")
        throw e
    } finally { staged?.delete() }
}
