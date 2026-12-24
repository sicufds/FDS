package app.fds.plugin.llm

import kotlin.math.exp

/** One bounded online softmax update. Only numeric features and weights cross Binder. */
internal object PreferenceTrainer {
    const val WIDTH = 512
    fun update(x: FloatArray, prior: FloatArray, label: Int): FloatArray {
        require(label in 0..3 && x.size == WIDTH && prior.size == WIDTH * 4)
        require(x.all { it.isFinite() } && x.sumOf { it.toDouble() * it } in 0.9..1.1)
        require(prior.all { it in -8f..8f })
        val logits = DoubleArray(4) { c -> x.indices.sumOf { x[it].toDouble() * prior[c * WIDTH + it] } }
        val high = logits.maxOrNull()!!
        val p = logits.map { exp(it - high) }
        val sum = p.sum()
        return FloatArray(prior.size) { i ->
            val c = i / WIDTH
            val error = (if (c == label) 1.0 else 0.0) - p[c] / sum
            (prior[i] * 0.999f + (0.85 * error * x[i % WIDTH]).toFloat()).coerceIn(-8f, 8f)
        }
    }
}