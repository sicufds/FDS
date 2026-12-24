package app.fds

import java.io.File

/** Only an explicit policy skip may fall back to recycle. A failed backup vetoes the write. */
internal object PhoneOverwrite {
    val tools = setOf("fs.write", "fs.edit", "ws.export")

    fun run(file: File, skip: Boolean, capture: () -> Unit, recycle: () -> Unit,
            write: () -> Unit): String {
        val existing = file.exists()
        check(!existing || file.isFile) { "目标不是普通文件" }
        val fallback = existing && skip
        if (fallback) recycle() else capture()
        write()
        return when {
            fallback -> "旧版本在回收站里"
            existing -> "旧版本可在「撤回改动」中恢复"
            else -> "新建文件，可在「撤回改动」中撤回"
        }
    }
}

internal object UndoRetention {
    fun drop(rows: List<Pair<Int, Int>>, sizes: Map<Int, Long>, keep: Set<Int>,
             count: Int, bytes: Long): Set<Int> {
        val groups = rows.groupBy({ it.second }, { it.first })
        val current = rows.last().second
        var used = sizes.values.sum()
        val removed = mutableSetOf<Int>()
        for ((group, ids) in groups) {
            if (rows.size - removed.size <= count && used <= bytes) break
            if (group == current || ids.any { it in keep }) continue
            removed.addAll(ids)
            used -= ids.sumOf { sizes.getValue(it) }
        }
        check(rows.size - removed.size <= count && used <= bytes) { "撤回备份额度不足，已停止" }
        return removed
    }
}
