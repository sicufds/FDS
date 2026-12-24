package app.fds.modules

/** A finite pipeline over user-supplied lines. No host capabilities. */
internal object LineTool {
    const val HEADER = "FDS-LINES/1"
    const val SAMPLE = "FDS-LINES/1\ntrim\nnonempty\nunique\nsort"
    fun run(source: String, input: String): String {
        require(source.length <= 2048 && input.length <= 16000) { "工具或输入过长" }
        val script = source.lines()
        require(script.first() == HEADER && script.size in 2..17) { "需要 1 到 16 步" }
        var rows = input.lines()
        require(rows.size <= 2000) { "最多处理 2000 行" }
        for ((i, op) in script.drop(1).withIndex()) {
            val arg = op.substringAfter(' ', "")
            rows = when {
                op == "trim" -> rows.map { it.trim() }
                op == "nonempty" -> rows.filter { it.isNotBlank() }
                op == "unique" -> rows.distinct()
                op == "sort" -> rows.sorted()
                op == "reverse" -> rows.reversed()
                op == "count" -> listOf(rows.size.toString())
                op.startsWith("keep ") && arg.isNotEmpty() -> rows.filter { arg in it }
                op.startsWith("drop ") && arg.isNotEmpty() -> rows.filterNot { arg in it }
                op.startsWith("before ") && arg.isNotEmpty() -> rows.map { it.substringBefore(arg) }
                op.startsWith("after ") && arg.isNotEmpty() -> rows.map { it.substringAfter(arg) }
                op.startsWith("field ") && arg.toIntOrNull() in 1..64 -> {
                    val column = arg.toInt() - 1
                    rows.map { it.split(',', limit = column + 2).getOrNull(column).orEmpty() }
                }
                else -> error("第 ${i+1} 步无法识别")
            }
        }
        return rows.joinToString("\n")
    }
}
