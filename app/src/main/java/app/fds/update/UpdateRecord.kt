package app.fds.update

import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/** Validate the existing wire format independently of its checksum. */
internal object UpdateRecord {
    private val hex = Regex("[0-9a-f]{64}")
    private val channels = PairRelease.Channel.values().map { it.wire }
    fun valid(p: Properties): Boolean = try {
        validate(p)
        true
    } catch (_: IllegalArgumentException) { false }

    private fun validate(p: Properties) {
        val remaining = p.stringPropertyNames().toMutableSet()
        remaining.remove("sum")
        fun field(k: String): String {
            require(remaining.remove(k))
            return requireNotNull(p.getProperty(k))
        }
        fun number(k: String, min: Long = 1): Long {
            val value = field(k)
            return value.toLong().also { require(it >= min && value == it.toString()) }
        }
        fun hash(k: String) = require(hex.matches(field(k)))
        val highHost = if ("high.host" in remaining) number("high.host",0) else 0
        val highWorker = if ("high.worker" in remaining) number("high.worker",0) else 0
        for (ch in channels) {
            val k = "floor.$ch."
            if (remaining.none { it.startsWith(k) }) continue
            number(k+"sequence")
            hash(k+"digest")
            require(number(k+"host") <= highHost && number(k+"worker") <= highWorker)
        }
        if (remaining.isEmpty()) return
        val tx = field("pending.tx")
        require(java.util.UUID.fromString(tx).toString() == tx)
        val stage = field("pending.status")
        require(stage in setOf("preparing","committing","unknown"))
        require(field("pending.channel") in channels)
        number("pending.sequence")
        number("pending.created")
        hash("pending.digest")
        val ids = field("pending.sessions").let { s ->
            if (s.isEmpty()) emptyList() else s.split(',').map { it.toInt().also { v -> require(v >= 0 && v.toString() == it) } }
        }
        require(ids.size <= 3 && ids.distinct().size == ids.size)
        var needed = 0
        for (name in listOf("host","worker")) {
            val base = field("pending.base.$name")
            val target = field("pending.target.$name")
            fun snapshot(raw: String): Long {
                val v = raw.substringBefore(':').toLong()
                require(v > 0 && raw == "$v:" + raw.substringAfter(':') && hex.matches(raw.substringAfter(':')))
                return v
            }
            val version = snapshot(target)
            require(version >= (if (name == "host") highHost else highWorker))
            if (base != "0:-") require(snapshot(base) <= version)
            if (target != base) needed++
        }
        require(needed > 0 && ids.size <= needed+1)
        if (stage != "preparing") {
            require(ids.size == needed+1 && number("pending.session",0) == ids.first().toLong())
        }
        require(remaining.isEmpty())
    }

    const val MAX_STATE = 1024L * 1024

    /** Preserve the original until the replacement succeeds. No fallback on I/O failure. */
    fun archiveCorrupt(original: File, expected: ByteArray, installer: InstallerPort): File {
        check(installer.ownSessions().isEmpty())
        check(expected.size <= MAX_STATE && original.length() == expected.size.toLong())
        check(original.readBytes().contentEquals(expected))
        val dir = original.absoluteFile.parentFile!!
        val archives = checkNotNull(dir.listFiles { f -> f.name.startsWith("state.corrupt.") && f.name.endsWith(".bak") })
        val existing = archives.firstOrNull {
            java.nio.file.Files.isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                it.length() == expected.size.toLong() && it.readBytes().contentEquals(expected)
        }
        val backup = existing ?: run {
            check(archives.size < 32 && archives.sumOf { it.length() } + expected.size <= 8L * MAX_STATE)
            val tmp = File.createTempFile("state.corrupt.", ".bak", dir)
            try {
                FileOutputStream(tmp).use { it.write(expected); it.fd.sync() }
                check(tmp.readBytes().contentEquals(expected))
                tmp
            } catch (e: Exception) { tmp.delete(); throw e }
        }
        check(installer.ownSessions().isEmpty() && original.readBytes().contentEquals(expected))
        return backup
    }
}
