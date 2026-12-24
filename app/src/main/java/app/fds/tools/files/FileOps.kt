package app.fds.tools.files

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 文件管理页和 AI 工具共用的文件操作。失败时抛 IllegalStateException，消息可直接给用户看。 */
object FileOps {
    private val TEXT_EXT = setOf("txt", "md", "json", "xml", "csv", "log", "ini", "conf", "properties", "html", "htm", "css", "js", "kt", "java", "py", "sh", "yml", "yaml", "srt", "lrc", "gradle", "toml")
    const val MAX_EDIT_BYTES = 1_000_000L

    fun isTextFile(f: File): Boolean = f.isFile && f.extension.lowercase() in TEXT_EXT

    fun list(dir: File): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { !(dir.path == FsGuard.root().path && it.name == "Android") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))

    /** 在 dir 下找一个不重名的名字：a.txt → a (1).txt */
    fun uniqueIn(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (true) {
            f = File(dir, "$base ($i)$ext")
            if (!f.exists()) return f
            i++
        }
    }

    fun checkName(name: String): String {
        val n = name.trim()
        if (n.isEmpty() || n == "." || n == ".." || n.contains('/') || n.contains('\u0000')) throw IllegalStateException("名字不能为空，也不能含 /")
        return n
    }

    fun mkdir(parent: File, name: String): File {
        val f = File(parent, checkName(name))
        if (f.exists()) throw IllegalStateException("已经有同名的了")
        if (!f.mkdirs()) throw IllegalStateException("创建失败")
        return f
    }

    fun newText(parent: File, name: String): File {
        val f = File(parent, checkName(name))
        if (f.exists()) throw IllegalStateException("已经有同名的了")
        f.writeText("")
        return f
    }

    fun rename(src: File, newName: String): File {
        guardTop(src)
        val dst = File(src.parentFile, checkName(newName))
        if (dst.exists()) throw IllegalStateException("已经有同名的了")
        if (!src.renameTo(dst)) throw IllegalStateException("重命名失败")
        return dst
    }

    /** 复制或移动 src 到文件夹 dir 里，重名自动加序号。 */
    fun paste(src: File, dir: File, move: Boolean): File {
        if (!src.exists()) throw IllegalStateException("原文件不见了")
        if (!dir.isDirectory) throw IllegalStateException("目标不是文件夹")
        val sp = src.canonicalPath
        val dp = dir.canonicalPath
        if (src.isDirectory && (dp == sp || dp.startsWith("$sp/"))) throw IllegalStateException("不能把文件夹放进它自己里面")
        if (move) guardTop(src)
        val dst = uniqueIn(dir, src.name)
        if (move) {
            if (!src.renameTo(dst)) {
                src.copyRecursively(dst, overwrite = false)
                src.deleteRecursively()
            }
        } else {
            src.copyRecursively(dst, overwrite = false)
        }
        return dst
    }

    fun delete(context: Context, f: File) {
        guardTop(f)
        moveToRecycle(context, f)
    }

    /** 压缩成同目录下的 zip，返回 zip 文件。 */
    fun zip(src: File): File {
        if (!src.exists()) throw IllegalStateException("文件不存在")
        val out = uniqueIn(src.parentFile ?: FsGuard.root(), src.nameWithoutExtension.ifEmpty { src.name } + ".zip")
        try {
            ZipOutputStream(out.outputStream().buffered()).use { z ->
                val base = src.parentFile?.path ?: ""
                val files = if (src.isDirectory) src.walkTopDown().filter { it.isFile }.toList() else listOf(src)
                for (f in files) {
                    z.putNextEntry(ZipEntry(f.path.removePrefix(base).trimStart('/')))
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
            }
        } catch (e: Exception) {
            out.delete()
            throw IllegalStateException("压缩失败：" + (e.message ?: ""))
        }
        return out
    }

    fun readText(f: File): String {
        if (f.length() > MAX_EDIT_BYTES) throw IllegalStateException("文件太大（超过 1MB），不适合在这里编辑")
        return f.readText()
    }

    /** 保存文本；旧版本先复制一份进回收站，改错了能找回。 */
    fun saveText(context: Context, f: File, text: String) {
        if (f.exists()) moveToRecycle(context, f, true)
        f.writeText(text)
    }

    /** 顶层文件夹（Download、DCIM…）本身不让改名、移动、删除。 */
    private fun guardTop(f: File) {
        val root = FsGuard.root().canonicalPath
        val p = f.canonicalPath
        if (p == root) throw IllegalStateException("不能动存储根目录")
        val rel = p.removePrefix(root).trimStart('/')
        if (!rel.contains('/') && f.isDirectory) throw IllegalStateException("顶层文件夹不能改名、移动或删除，请动里面的文件")
        if (rel.substringBefore('/') == "Android") throw IllegalStateException("Android 文件夹是其他应用的数据，不能动")
    }

    fun sizeText(n: Long): String = when {
        n >= 1L shl 30 -> String.format("%.2f GB", n / 1073741824.0)
        n >= 1L shl 20 -> String.format("%.1f MB", n / 1048576.0)
        n >= 1024 -> "${n / 1024} KB"
        else -> "$n B"
    }
}
