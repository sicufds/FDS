package app.fds.core.runtime

import java.io.File
import java.nio.file.Files

internal object DirectoryBoundary {
    /** 按目录层级比较，允许根路径的系统别名，排除根本身及同前缀的兄弟目录。 */
    fun contains(root: File, file: File): Boolean = runCatching {
        val base = root.canonicalFile.toPath()
        val target = file.canonicalFile.toPath()
        target != base && target.startsWith(base)
    }.getOrDefault(false)

    /** 解压写入不跟随工作区内的链接，包括目标尚不存在的断链。 */
    fun extractionFile(workspace: File, folder: String, entry: String): File? {
        if (folder.isBlank() || '/' in folder || entry.isBlank()) return null
        var target = workspace
        for (part in listOf("files", "unz", folder) + entry.split('/')) {
            if (part.isEmpty() || part == "." || part == ".." || '\\' in part || '\u0000' in part) return null
            target = File(target, part)
            if (Files.isSymbolicLink(target.toPath())) return null
        }
        return target.takeIf { contains(File(workspace, "files/unz/$folder"), it) }
    }
}
