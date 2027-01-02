package app.fds.linux

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants

/** 环境的文件进出。环境里的内容不可信：FDS 从不直接打开环境文件夹里的路径，要拿什么都让环境自己打成包送出来，在这里逐项核对。 */
internal object LinuxFiles {
    /** 包里的路径是否规矩：不以 / 开头，没有「..」。返回去掉多余部分的样子；空 = 就是顶层。 */
    fun clean(name: String): String? {
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        return if (name.startsWith("/") || parts.any { it == ".." } || name.any { it < ' ' || it == '\u007f' }) null else parts.joinToString("/")
    }

    /** 展开系统镜像。内容已经按校验值核对过；仍然不许写到 to 以外。返回写出的字节数。 */
    fun unpackImage(from: InputStream, to: File, step: (Long) -> Unit = {}): Long {
        val root = to.canonicalFile.toPath(); var total = 0L; val later = ArrayList<Pair<Path, Path>>(); val modes = ArrayList<Pair<Path, Int>>()
        fun place(name: String): Path { val p = root.resolve(clean(name) ?: throw IOException("镜像中的路径不正确：$name")); val up = p.parent
            // 上级是链接的话要落在 root 里面才行
            if (p != root) { Files.createDirectories(up.toRealPathOr()); if (!up.toRealPath().startsWith(root)) throw IOException("镜像中的路径不正确：$name") }; return p }
        TarArchiveInputStream(java.util.zip.GZIPInputStream(from, 1 shl 16), "UTF-8").use { t ->
            while (true) { val e = t.nextEntry ?: break; val p = place(e.name)
                when {
                    e.isDirectory -> { if (!Files.isDirectory(p)) Files.createDirectory(p); modes.add(p to e.mode) }
                    e.isSymbolicLink -> { Files.deleteIfExists(p); Files.createSymbolicLink(p, java.nio.file.Paths.get(e.linkName)) }
                    e.isLink -> later.add(p to place(e.linkName))   // 安卓不允许硬链接，最后改成复制
                    plain(e) -> { Files.newOutputStream(p).use { total += t.copyTo(it, 1 shl 16) }; mode(p, e.mode); step(total) }
                    else -> {}   // 设备文件用不上
                } }
        }
        for ((p, src) in later) { if (!Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) throw IOException("镜像不完整：${p.fileName}"); Files.copy(src, p, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        // 文件夹的权限最后再设，免得先变成不可写
        for ((p, m) in modes) mode(p, m or 448)
        return total
    }
    private fun Path.toRealPathOr(): Path = try { toRealPath() } catch (_: IOException) { this }
    private val BITS = PosixFilePermission.values()   // 顺序正好是 rwxrwxrwx
    private fun mode(p: Path, m: Int) { Files.setPosixFilePermissions(p, BITS.filterIndexed { i, _ -> m shr (8 - i) and 1 == 1 }.toSet() + PosixFilePermission.OWNER_READ + PosixFilePermission.OWNER_WRITE) }

    /** 库里的 isFile 把管道也算成文件，所以按类型字符认。 */
    private fun plain(e: TarArchiveEntry) = (e.linkFlag == TarConstants.LF_NORMAL || e.linkFlag == TarConstants.LF_OLDNORM || e.linkFlag == TarConstants.LF_CONTIG) && !e.isSparse && !e.isDirectory

    class Taken(val files: Int, val bytes: Long, val skipped: Int)

    /** 收下环境送出来的包：只收普通文件和文件夹，写进一个新建的空文件夹。超出 room 就中止。 */
    fun take(from: InputStream, to: File, room: Long, most: Int = 20_000): Taken {
        val root = to.canonicalFile; if (root.list()?.isNotEmpty() != false) throw IOException("目标文件夹不是空的"); var n = 0; var bytes = 0L; var skipped = 0
        TarArchiveInputStream(from, "UTF-8").use { t ->
            while (true) { val e = t.nextEntry ?: break; val name = clean(e.name); if (name == null || name.count { it == '/' } > 40) { skipped++; continue }; if (name.isEmpty()) continue
                if (++n > most) throw IOException("文件超过 $most 个，请先在环境中打包成一个文件"); val f = File(root, name)
                when {
                    e.isDirectory -> if (!f.isDirectory && !f.mkdirs()) throw IOException("无法创建文件夹：$name")
                    // 链接可能指向别处，设备和管道会卡住读的人：都不收
                    !plain(e) -> { n--; skipped++ }
                    else -> { f.parentFile!!.mkdirs(); if (f.exists()) throw IOException("包中有同名文件：$name")
                        f.outputStream().use { o -> val b = ByteArray(1 shl 16); while (true) { val k = t.read(b); if (k < 0) break; bytes += k; if (bytes > room) throw IOException("内容超过可用空间"); o.write(b, 0, k) } } }
                } }
        }
        return Taken(n, bytes, skipped)
    }

    /** 把 FDS 这边的文件或文件夹打成包送进环境。符号链接不送。返回送出的文件数和字节数。 */
    fun send(f: File, name: String, to: OutputStream): Pair<Int, Long> {
        var n = 0; var bytes = 0L; val base = f.toPath()
        TarArchiveOutputStream(to, "UTF-8").use { t -> t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX); t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            fun one(p: Path, a: BasicFileAttributes) { val rel = base.relativize(p).toString(); val at = if (rel.isEmpty()) name else "$name/$rel"; if (!a.isDirectory && !a.isRegularFile) return
                val e = TarArchiveEntry(at + if (a.isDirectory) "/" else ""); e.setModTime(a.lastModifiedTime().toMillis()); e.mode = if (a.isDirectory) 493 else 420; if (a.isRegularFile) e.size = a.size()
                t.putArchiveEntry(e); if (a.isRegularFile) { Files.newInputStream(p).use { i -> val b = ByteArray(1 shl 16); var left = a.size(); while (left > 0) { val k = i.read(b, 0, minOf(b.size.toLong(), left).toInt()); if (k < 0) throw IOException("读取时文件发生变化：$at"); t.write(b, 0, k); left -= k } }; n++; bytes += a.size() }; t.closeArchiveEntry() }
            Files.walkFileTree(base, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(d: Path, a: BasicFileAttributes): FileVisitResult { one(d, a); return FileVisitResult.CONTINUE }
                override fun visitFile(p: Path, a: BasicFileAttributes): FileVisitResult { one(p, a); return FileVisitResult.CONTINUE } })
        }
        return n to bytes
    }

    /** 占用的空间。不跟着链接走。 */
    fun size(f: File): Long { var n = 0L; if (f.exists()) Files.walkFileTree(f.toPath(), object : SimpleFileVisitor<Path>() {
        override fun visitFile(p: Path, a: BasicFileAttributes): FileVisitResult { if (a.isRegularFile) n += a.size(); return FileVisitResult.CONTINUE }
        override fun visitFileFailed(p: Path, e: IOException) = FileVisitResult.CONTINUE }); return n }

    /** 连同里面的一切删掉；碰到链接只删链接本身。 */
    fun wipe(f: File) { val p = f.toPath(); if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(d: Path, a: BasicFileAttributes): FileVisitResult { try { Files.setPosixFilePermissions(d, BITS.take(3).toSet()) } catch (_: IOException) { }; return FileVisitResult.CONTINUE }
            override fun visitFile(x: Path, a: BasicFileAttributes): FileVisitResult { Files.delete(x); return FileVisitResult.CONTINUE }
            override fun visitFileFailed(x: Path, e: IOException): FileVisitResult { Files.delete(x); return FileVisitResult.CONTINUE }
            override fun postVisitDirectory(d: Path, e: IOException?): FileVisitResult { Files.delete(d); return FileVisitResult.CONTINUE } }) }

    private val ESCAPE = Regex("\u001b\\[[0-9;?]*[ -/]*[@-~]|\u001b\\][^\u0007\u001b]*(\u0007|\u001b\\\\)|\u001b[()][A-Za-z0-9]|\u001b[=>78cDEHM]")
    /** 命令输出整理成能直接看的文字：去掉颜色等控制符；用回车反复改写的一行（进度条）只留最后的样子。 */
    fun readable(s: String): String = ESCAPE.replace(s, "").replace("\r\n", "\n").split('\n').joinToString("\n") { l -> l.trimEnd('\r').substringAfterLast('\r') }.filter { it == '\n' || it == '\t' || it >= ' ' }
}
