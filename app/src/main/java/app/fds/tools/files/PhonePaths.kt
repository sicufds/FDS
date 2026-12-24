package app.fds.tools.files

import java.io.File
import java.nio.file.Files

/** 手机路径按实际名字授权。trim 仅用于拒绝保留名和识别旧版歧义。 */
internal object PhonePaths {
    fun visible(name: String): Boolean = name.isNotBlank() && !name.trimStart().startsWith('.') &&
        name.none { it.isISOControl() || it == '/' || it == '\\' }

    fun top(name: String): Boolean = visible(name) && !name.trim().equals("Android", true)

    fun allowed(saved: Set<String>, real: List<String>, exact: Boolean): Set<String> {
        val names = real.filter(::top)
        val counts = if (exact) emptyMap() else names.groupingBy { it.trim() }.eachCount()
        return names.filterTo(linkedSetOf()) { it in saved && (exact || counts[it.trim()] == 1) }
    }

    fun directories(root: File): List<String> = root.listFiles().orEmpty()
        .filter { top(it.name) && !Files.isSymbolicLink(it.toPath()) && it.isDirectory }
        .map { it.name }

    fun resolve(root: File, path: String, mode: String, allowed: Set<String>, allowRoot: Boolean = false): File {
        require(mode == "folders" || mode == "all") { "文件权限未开启" }
        require(path.isNotBlank()) { "缺少路径" }
        val base = root.canonicalFile
        val prefix = listOf(base.path, root.absolutePath, "/sdcard").firstOrNull {
            path == it || path.startsWith(it + "/")
        }
        require(prefix != null || path != "/storage" && !path.startsWith("/storage/")) { "不是当前手机存储" }
        val rel = (if (prefix == null) path else path.removePrefix(prefix)).trim('/')
        if (rel.isEmpty()) {
            require(allowRoot) { "根目录仅允许列出或搜索已授权的内容" }
            return base
        }
        val parts = rel.split('/')
        require(top(parts.first()) && parts.all(::visible)) { "不能访问 Android、隐藏目录或非法路径" }
        if (mode == "folders") {
            require(parts.first() in allowed) { "该文件夹不在你允许 AI 使用的范围里，请按真实名称选择" }
        }
        var file = base
        for (part in parts) {
            file = File(file, part)
            require(!Files.isSymbolicLink(file.toPath())) { "路径经过链接" }
        }
        require(file.canonicalFile == file) { "路径已改变" }
        if (mode == "folders") require(File(base, parts.first()).isDirectory) { "已授权文件夹不存在" }
        return file
    }
}
