package app.fds.local

internal object StyleFeatures {
    val labels = listOf("简明结论", "逐步说明", "举例解释", "对比分析")
    fun vector(text: String): FloatArray {
        val x = FloatArray(512)
        val s = text.trim().take(512).lowercase().filter { it.isLetterOrDigit() }
        require(s.isNotEmpty()) { "请输入包含文字的问题" }
        for (i in s.indices) for (k in 1..2) if (i+k <= s.length) {
            val j = 1 + Math.floorMod(s.substring(i, i+k).hashCode(), 511)
            x[j] = if (k == 1) 0.6f else 1f
        }
        val norm = kotlin.math.sqrt(x.sumOf { it.toDouble()*it }).toFloat()
        for (i in x.indices) x[i] = x[i] / norm * 0.96f
        x[0] = 0.28f
        return x
    }
    fun predict(text: String, weights: FloatArray): String? {
        val x = runCatching { vector(text) }.getOrNull() ?: return null
        if (weights.size != 2048 || weights.any { it !in -8f..8f }) return null
        val score = labels.indices.map { c -> x.indices.sumOf { x[it].toDouble() * weights[c*512+it] } }
        val best = score.indices.maxByOrNull { score[it] } ?: return null
        return labels[best].takeIf { score[best] - score.sortedDescending()[1] > 0.12 }
    }
}