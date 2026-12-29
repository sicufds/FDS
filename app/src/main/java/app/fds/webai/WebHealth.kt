package app.fds.webai

import android.content.Context

/** 网页版体检：连通 → 工具调用格式。结果记下来，用来给每个网站标“可用”还是“实验”。 */
object WebHealth {
    class Result(val ok: Boolean, val report: String)

    private const val PROBE = "你现在是手机助手的大脑。可用工具：calc_eval(expr:string) — 计算算式。" +
        "要用工具时，这一轮只输出一行：<tool_call>{\"name\":\"工具名\",\"arguments\":{参数}}</tool_call>，不要其他字，我会把结果发给你。" +
        "现在请用 calc_eval 算 7*6。"

    /** 纯逻辑：回复里能不能解析出 calc_eval 调用。 */
    fun probeOk(reply: String): Boolean = WebBrainBackend.parseCall(reply, setOf("calc_eval")) != null

    fun check(ctx: Context, siteId: String, s: WebAiSession): Result {
        val sb = StringBuilder()
        val r1 = s.ask("请只回复这两个字：连通", true, 60_000)
        if (r1.status != "OK") {
            sb.append("✗ 1/2 连通：").append(r1.status).append(' ').append(r1.detail.ifBlank { hint(r1.status) })
            record(ctx, siteId, false)
            return Result(false, sb.toString())
        }
        sb.append("✓ 1/2 连通：回复了「").append(r1.text.trim().take(30)).append("」\n")
        val r2 = s.ask(PROBE, false, 60_000)
        val ok2 = r2.status == "OK" && probeOk(r2.text)
        if (ok2) sb.append("✓ 2/2 工具格式：能被 FDS 读懂")
        else sb.append("✗ 2/2 工具格式：").append(if (r2.status != "OK") r2.status + " " + r2.detail else "回复里没有读到工具调用：" + r2.text.trim().take(80))
        record(ctx, siteId, ok2)
        val diag = if (ok2) "" else try { "\n\n--- 诊断（发给我）---\n" + s.diagnose().take(1800) } catch (e: Exception) { "" }
        return Result(ok2, sb.toString() + if (ok2) "\n检测通过。" else "\n未通过：该网站当前不适合作为执行 AI。" + diag)
    }

    private fun hint(st: String) = when (st) {
        "NEED_LOGIN" -> "需要先登录（点击“打开网页（登录）”）"
        "NEED_HUMAN" -> "网页要求人工验证"
        "LIMIT" -> "额度已用尽或请求过于频繁"
        else -> ""
    }

    fun record(ctx: Context, siteId: String, ok: Boolean) {
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        p.edit().putLong("web_ok_$siteId", if (ok) System.currentTimeMillis() else 0L).apply()
    }

    /** 最近一次体检通过的时间（毫秒），没通过或没测过是 0。 */
    fun lastOk(ctx: Context, siteId: String): Long =
        ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getLong("web_ok_$siteId", 0L)
}
