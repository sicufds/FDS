package app.fds

import android.content.SharedPreferences
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

/** 用量：这次任务、今天、累计各用了多少 token。只在本机统计，数字来自服务商返回的 usage。 */
object Usage {
    private val tIn = AtomicLong()
    private val tOut = AtomicLong()
    private val tCached = AtomicLong()

    fun resetTask() {
        tIn.set(0); tOut.set(0); tCached.set(0)
    }

    /** input = 输入总量（含缓存命中的部分），cached = 其中命中缓存的部分。 */
    fun record(input: Long, output: Long, cached: Long) {
        tIn.addAndGet(input.coerceAtLeast(0)); tOut.addAndGet(output.coerceAtLeast(0)); tCached.addAndGet(cached.coerceAtLeast(0))
    }

    private fun n(v: Long): String = java.text.NumberFormat.getIntegerInstance().format(v)

    private fun line(i: Long, o: Long, c: Long): String =
        "输入 " + n(i) + (if (c > 0) "（缓存命中 " + n(c) + "，按全价算的只有 " + n((i - c).coerceAtLeast(0)) + "）" else "") + " · 输出 " + n(o)

    /** 现在为止这次任务的（输入, 输出, 缓存命中），算每一次问 AI 花了多少用。 */
    fun snapshot(): Triple<Long, Long, Long> = Triple(tIn.get(), tOut.get(), tCached.get())

    /** 纯逻辑：一次问 AI 的用量一行字。 */
    fun stepLine(k: Int, before: Triple<Long, Long, Long>, after: Triple<Long, Long, Long>): String {
        val i = after.first - before.first
        val o = after.second - before.second
        val c = after.third - before.third
        if (i + o <= 0L) return ""
        return "第 " + k + " 次问 AI：输入 " + n(i) + (if (c > 0) "（全价 " + n((i - c).coerceAtLeast(0)) + "）" else "") + " · 输出 " + n(o)
    }

    /** 本次任务一共用了多少 token（输入 + 输出）。 */
    fun taskTokens(): Long = tIn.get() + tOut.get()

    /** 本次任务的用量；没有数据（比如用的本地模型）返回空。 */
    fun taskLine(): String {
        val i = tIn.get(); val o = tOut.get()
        return if (i + o == 0L) "" else "本次用量（token）：" + line(i, o, tCached.get())
    }

    fun saveTotals(p: SharedPreferences) {
        val i = tIn.get(); val o = tOut.get(); val c = tCached.get()
        if (i + o == 0L) return
        val today = LocalDate.now().toString()
        val e = p.edit()
        if (p.getString("usage_day", "") != today) {
            e.putString("usage_day", today).putLong("usage_day_in", 0).putLong("usage_day_out", 0).putLong("usage_day_c", 0)
            e.apply()
            return saveTotals(p)
        }
        e.putLong("usage_day_in", p.getLong("usage_day_in", 0) + i)
            .putLong("usage_day_out", p.getLong("usage_day_out", 0) + o)
            .putLong("usage_day_c", p.getLong("usage_day_c", 0) + c)
            .putLong("usage_all_in", p.getLong("usage_all_in", 0) + i)
            .putLong("usage_all_out", p.getLong("usage_all_out", 0) + o)
            .putLong("usage_all_c", p.getLong("usage_all_c", 0) + c)
            .apply()
    }

    fun summary(p: SharedPreferences): String {
        val today = LocalDate.now().toString()
        val d = if (p.getString("usage_day", "") == today)
            line(p.getLong("usage_day_in", 0), p.getLong("usage_day_out", 0), p.getLong("usage_day_c", 0)) else "还没有"
        val a = line(p.getLong("usage_all_in", 0), p.getLong("usage_all_out", 0), p.getLong("usage_all_c", 0))
        return "今天：$d\n累计：$a"
    }
}
