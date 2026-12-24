package app.fds

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*

/** Diagnostic logs only. Never truncate transaction evidence or audit files here. */
internal object BoundedLogs {
    const val ACTIVITY = 600_000
    const val DAY = 2 * 1024 * 1024
    private val daily = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}\.log""")

    @Synchronized fun export(file: File, text: String) {
        require(text.length <= DAY)
        val data = text.toByteArray()
        require(data.size <= DAY)
        val other = checkNotNull(file.parentFile!!.listFiles { f -> f != file && f.isFile && f.extension == "txt" })
            .sortedByDescending { it.lastModified() }
        var used = data.size.toLong()
        for ((i, old) in other.withIndex()) {
            if (i >= 15 || old.length() > 8L * 1024 * 1024 - used) check(old.delete())
            else used += old.length()
        }
        file.writeBytes(data)
    }

    fun terminal(file: File, text: String) {
        require(daily.matches(file.name))
        val days = checkNotNull(file.parentFile!!.listFiles { f -> daily.matches(f.name) && f != file })
        for (old in days.sortedByDescending { it.name }.drop(6)) check(old.delete())
        append(file, text, DAY)
    }

    fun tail(file: File, max: Int): ByteArray = RandomAccessFile(file, "r").use { input ->
        val n = input.length()
        val bytes = ByteArray(minOf(max.toLong(), n).toInt())
        input.seek(n - bytes.size)
        input.readFully(bytes)
        if (n <= max) bytes else {
            val end = bytes.indexOf(10.toByte())
            if (end < 0) byteArrayOf() else bytes.copyOfRange(end + 1, bytes.size)
        }
    }

    fun append(file: File, text: String, max: Int) {
        val bytes = text.toByteArray()
        require(bytes.size <= max)
        if (file.length() <= max - bytes.size) {
            file.appendBytes(bytes)
            return
        }
        val tmp = File(file.parentFile, file.name + ".rotate")
        try {
            tmp.outputStream().use {
                it.write(tail(file, minOf(max / 2, max - bytes.size)))
                it.write(bytes)
            }
            Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
}
