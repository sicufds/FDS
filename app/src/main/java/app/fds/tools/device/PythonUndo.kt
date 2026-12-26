package app.fds.tools.device

import android.content.Context
import app.fds.UndoLog
import app.fds.UndoStore
import app.fds.core.kernel.grant.Grants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** 一次 Python 运行。跨运行的首次写入判断由同一任务的 UndoStore 负责。 */
internal class PythonUndo(
    root: File,
    private val save: (File) -> Boolean,
    private val singleLink: (File) -> Boolean = { android.system.Os.lstat(it.path).st_nlink == 1L },
    private val finish: (Set<String>) -> Unit = {},
    private val live: () -> Boolean = { true }
) {
    private val base = root.canonicalFile.also { check(!Files.isSymbolicLink(root.toPath())) { "工作区是链接，不安全" } }
    private val saved = HashSet<String>()

    companion object {
        // 每次运行绑定独立的完成凭证，所有实例共享索引锁。
        @Volatile private var instance: UndoStore? = null

        @Synchronized internal fun store(ctx: Context): UndoStore =
            instance ?: UndoStore(File(ctx.applicationContext.filesDir, "undo")).also { instance = it }

        fun bind(ctx: Context): PythonUndo {
            val task = Grants.current
            val epoch = Grants.epoch()
            val taskId = task?.taskId ?: java.util.UUID.randomUUID().toString()
            // 备份在另一个线程做：在这里记下是不是外部 AI 发起的，否则外部改动会算到本机智能体的对话里
            val remote = app.fds.RemoteCaller.active; val by = app.fds.Doer.now
            val enabled = UndoLog.limitMb(ctx) != 0L
            val root = File(ctx.applicationContext.filesDir, "code_ws")
            val writer = if (enabled) store(ctx).forPython(java.util.UUID.randomUUID().toString()) else null
            fun live() = Grants.current === task && Grants.epoch() == epoch && (task == null || task.epoch == epoch)
            return PythonUndo(root, { file ->
                if (writer != null) {
                    UndoLog.cannotBackup(ctx, file.length())?.let { throw IllegalStateException("不能备份：$it") }
                    app.fds.RemoteCaller.carry(remote) { app.fds.Doer.run(by) { writer.beforeChange(taskId, "Python", file) } }
                }
                true
            }, finish = { writer?.finishPython(taskId, it) }, live = ::live)
        }
    }

    @Synchronized fun complete() {
        if (saved.isNotEmpty()) finish(saved.mapTo(HashSet()) { File(base, it).path })
    }

    /** 1.9.168：上一次拒绝的原因（以前只报「备份失败」，查不出是哪一步）。 */
    @Volatile var lastReason: String = ""
        private set
    private fun no(r: String): Boolean { lastReason = r; return false }

    @Synchronized fun beforeWrite(path: String): Boolean {
        if (path.isEmpty() || path.length > 4096 || path.any { it == '\u0000' } ||
            path.split('/').any { it.isEmpty() || it == "." || it == ".." }) return no("路径不合规：$path")
        return try {
            val file = File(base, path)
            // 校验每一跳，包括断开的符号链接。不能把无法读取属性当作新建。
            var part = base
            for (name in path.split('/')) {
                part = File(part, name)
                val attr = try {
                    Files.readAttributes(part.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                } catch (_: NoSuchFileException) { break }
                if (part == file) {
                    if (!attr.isRegularFile) return no("不是普通文件：$path")
                    if (!singleLink(file)) return no("文件有多个硬链接：$path")
                } else if (!attr.isDirectory) return no("路径中间不是文件夹：$path")
            }
            if (file.canonicalFile != file) return no("路径经过链接：" + file.path + " → " + file.canonicalFile.path)
            if (!live()) return no("任务已结束或被停止")
            if (path in saved) return true
            if (!save(file)) return no("备份失败：$path")
            saved.add(path)
            live() || no("备份后任务已结束")
        } catch (e: Exception) {
            no((e.message ?: e.javaClass.simpleName).take(120))
        }
    }
}
