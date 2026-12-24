package app.fds

internal data class RollbackResult(val complete: Boolean, val message: String)

internal object TaskRollback {
    // IDs are newest first. Each callback restores an entire group, once.
    fun run(entries: List<Pair<Int, Int>>, expected: Set<Int>,
            restore: (Int, Set<Int>) -> String?): RollbackResult {
        val pending = entries.map { it.first }.toMutableSet()
        if (pending != expected || entries.size != pending.size)
            return RollbackResult(false, "文件记录已变化，请重新核对后再撤回")
        if (pending.isEmpty()) return RollbackResult(false, "没有可撤回的改动")
        for (group in entries.groupBy { it.second }.values) {
            val failure = try { restore(group.first().first, pending.toSet()) }
                catch (e: Exception) { e.message ?: "读取备份失败" }
            if (failure != null) return RollbackResult(false,
                "已确认撤回 ${entries.size - pending.size} 处，剩余 ${pending.size} 处需核对。$failure")
            pending.removeAll(group.map { it.first }.toSet())
        }
        return RollbackResult(true, "已撤回 ${entries.size} 处改动")
    }
}