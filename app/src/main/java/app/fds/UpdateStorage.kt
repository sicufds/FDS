package app.fds

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal object UpdateStorage {
    const val MAX = 512L * 1024 * 1024
    class Full : IOException("安装包超过 512 MiB，已停止下载")
    fun checkSize(base: Long, extra: Long) {
        if (base !in 0..MAX || extra < 0 || extra > MAX - base) throw Full()
    }

    fun rangeTotal(have: Long, length: Long, header: String?): Long {
        val range = Regex("""bytes ([0-9]+)-([0-9]+)/([0-9]+)""")
            .matchEntire(header.orEmpty()) ?: throw IOException("续传范围缺失")
        val (start, end, size) = range.groupValues.drop(1).map { it.toLong() }
        checkSize(0, size)
        if (start != have || end !in start until size || (length >= 0 && length != end - start + 1))
            throw IOException("续传范围不符")
        return size
    }

    fun copy(input: InputStream, output: OutputStream, base: Long, progress: (Long) -> Unit = {}) {
        var count = base
        checkSize(base, 0)
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            checkSize(count, n.toLong())
            output.write(buffer, 0, n)
            count += n
            progress(count)
        }
    }

    fun validateVersion(v: String): String {
        require(v.matches(Regex("[0-9A-Za-z][0-9A-Za-z._+-]{0,95}"))) { "更新版本名无效" }
        return v
    }

    // Only the FDS downloader's versioned files, never unrelated APKs or pair state.
    fun prune(apk: File) {
        val dir = checkNotNull(apk.parentFile)
        val owned = Regex("""FDS-[0-9][0-9A-Za-z._+-]{0,95}\.apk(?:\.part)?""")
        for (f in checkNotNull(dir.listFiles())) {
            if (f == apk || f.path == apk.path + ".part" || !owned.matches(f.name) || !f.isFile) continue
            check(f.delete()) { "旧更新缓存清理失败" }
        }
    }
}
