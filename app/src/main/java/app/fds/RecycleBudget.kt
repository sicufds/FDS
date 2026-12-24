package app.fds

import java.io.File

/** All callers hold the journal monitor. Do not evict an older recovery source for a new write. */
internal object RecycleBudget {
    fun destination(dir: File, source: File, relative: String, cap: Long, now: Long = System.currentTimeMillis()): File {
        var left = cap
        fun charge(file: File) {
            for (f in file.walkTopDown().onFail { _, error -> throw error }) {
                if (f.isFile) {
                    val n = f.length()
                    check(n <= left) { "回收站容量不足，请先核对并清理旧文件" }
                    left -= n
                }
            }
        }
        check(dir.isDirectory && source.exists())
        charge(source)
        charge(dir)
        val suffix = "__" + relative.replace('/', '｜')
        var stamp = now
        while (File(dir, stamp.toString() + suffix).exists()) stamp++
        return File(dir, stamp.toString() + suffix)
    }
}
