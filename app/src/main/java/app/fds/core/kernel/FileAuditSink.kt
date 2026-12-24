package app.fds.core.kernel

import app.fds.core.execution.AuditEvent
import app.fds.core.execution.AuditSink
import java.io.File

/**
 * 1.9.125：操作记录落盘（纲领「Ledger」）。和内存里的一样只记时间、请求号、工具、结果，不记参数和内容正文。
 * 一行一条，超过 512KB 轮换成 .1（只留两份）。写不进去时 healthy=false，硬禁令会停用删除类操作。
 */
class FileAuditSink(private val dir: () -> File?) : AuditSink {
    @Volatile var healthy = true
        private set

    @Synchronized
    override fun record(event: AuditEvent) {
        try {
            val d = dir() ?: throw IllegalStateException("no dir")
            d.mkdirs()
            val f = File(d, "audit.log")
            val bytes = line(event).toByteArray()
            if (f.length() > MAX - bytes.size) {
                val old = File(d, "audit.log.1")
                java.nio.file.Files.move(f.toPath(), old.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            f.appendBytes(bytes)
            healthy = true
        } catch (e: Throwable) {
            healthy = false
        }
    }

    companion object {
        const val MAX = 512 * 1024L
        fun line(e: AuditEvent): String =
            e.timestampMs.toString() + "\t" + clean(e.requestId) + "\t" + clean(e.toolId) + "\t" + clean(e.outcome) + "\n"
        private fun clean(s: String) = s.take(200).replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    }
}

/** 同时记到几个地方（内存里的给界面用，文件里的留底）。 */
class TeeAuditSink(private vararg val sinks: AuditSink) : AuditSink {
    override fun record(event: AuditEvent) {
        for (s in sinks) try { s.record(event) } catch (e: Throwable) { }
    }
}
