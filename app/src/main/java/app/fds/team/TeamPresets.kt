package app.fds.team

import app.fds.Team

/**
 * 一键组队：按你接了哪几家 AI，自动安排谁当主管、谁干活。
 * 聪明的拍板，便宜的跑腿。纯逻辑，方便测试。
 */
object TeamPresets {
    enum class Preset(val title: String, val desc: String) {
        SOLO("一个人干", "只用主模型，不组队。最省钱。"),
        BOSS("主管 + 执行", "一个聪明的 AI 先想清楚怎么做、做完检查，另一个动手。适合大多数复杂任务。"),
        FULL("完整团队", "主管拍板、研究员先查资料、执行员动手、编辑把关回复。最稳但最费 token。"),
        COUNCIL("AI 议会", "几家 AI 先各出一个方案，再匿名互相投票，票最多的方案交给执行员做。适合拿不准怎么做的事。用钥匙的和网页版都能当议员，至少要两家。")
    }

    /** 越靠前越“聪明”（适合当主管）。 */
    private val SMART = listOf("anthropic", "openai", "gemini", "deepseek", "qwen", "kimi", "zhipu", "siliconflow")

    /** 越靠前越“便宜”（适合跑腿）。 */
    private val CHEAP = listOf("deepseek", "zhipu", "siliconflow", "qwen", "kimi", "gemini", "openai", "anthropic")

    private fun best(list: List<String>, connected: List<String>, avoid: String? = null): String {
        val c = connected.filter { it != avoid }
        return list.firstOrNull { it in c } ?: c.firstOrNull() ?: connected.firstOrNull() ?: ""
    }

    /**
     * 返回每个角色用哪家（"" = 不启用；执行 "" = 用主模型）。
     * connected：已接好钥匙的服务商；main：主模型；web：有体检通过的网页版。
     * 一家钥匙都没有、只有网页版时，主管/研究员/编辑用网页版（"web"），执行员用主模型。
     */
    fun assign(preset: Preset, connected: List<String>, main: String, web: Boolean = false): Map<String, String> {
        val none = mapOf(Team.ROLE_SUP to "", Team.ROLE_RESEARCH to "", Team.ROLE_EXEC to "", Team.ROLE_POLISH to "")
        if (preset == Preset.SOLO) return none
        if (connected.isEmpty()) {
            if (!web) return none
            return when (preset) {
                Preset.BOSS -> none + mapOf(Team.ROLE_SUP to "web")
                Preset.FULL -> none + mapOf(Team.ROLE_SUP to "web", Team.ROLE_RESEARCH to "web", Team.ROLE_POLISH to "web")
                else -> none
            }
        }
        val boss = best(SMART, connected)
        val worker = if (main in connected) main else best(CHEAP, connected, avoid = boss)
        val cheap = best(CHEAP, connected)
        return when (preset) {
            Preset.BOSS -> none + mapOf(Team.ROLE_SUP to boss, Team.ROLE_EXEC to worker)
            Preset.COUNCIL -> none + mapOf(Team.ROLE_EXEC to worker)
            Preset.FULL -> mapOf(Team.ROLE_SUP to boss, Team.ROLE_RESEARCH to cheap, Team.ROLE_EXEC to worker, Team.ROLE_POLISH to cheap)
            else -> none
        }
    }
}
