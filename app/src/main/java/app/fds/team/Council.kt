package app.fds.team

/**
 * AI 议会：好几家 AI 先各自出方案（互相看不到），再匿名互评投票，票最多的方案连同大家的补充交给执行员做。
 * 这里只有纯逻辑（提示词、解析投票、计票、写决议），方便测试；真正去问 AI 的在 AgentRunner.council。
 */
object Council {
    const val PREF_ON = "council_on"
    /** 只这一次开议会（项目里就一个重大决定开会），用完就清掉。 */
    const val PREF_ONCE = "council_once"
    const val PREF_LAST = "council_last"
    const val MAX_MEMBERS = 4
    const val MIN_TASK_CHARS = 8

    /** kind：cloud = 用钥匙；web = 网页版（用户自己的账号）。 */
    class Member(val id: String, val name: String, val kind: String = "cloud")
    class Vote(val voter: Int, val choice: Int, val reason: String, val addon: String)
    class Result(val winner: Int, val counts: IntArray, val resolution: String, val minutes: String)

    fun letter(i: Int) = ('A' + i).toString()

    val PROPOSE_SYSTEM = "你是 AI 议会的一名议员。几家不同公司的 AI 会各自独立给同一个任务出方案，然后匿名互相投票，" +
        "票最多的方案交给执行员在用户手机上照着做。你现在不能用任何工具，只写方案。\n" +
        "要求：不超过 180 字；分 3～6 步写清楚先做什么、用哪个应用或工具、怎么确认做成了；写出你认为最容易出错的一点。" +
        "不要客套，不要重复任务。"

    fun proposePrompt(task: String) = "任务：\n" + task.take(1500) + "\n\n请写你的方案。"

    val VOTE_SYSTEM = "你是 AI 议会的一名议员，现在匿名投票。方案的作者是谁你不知道，其中可能也有你自己的。" +
        "只看哪个方案最可能一次做成、最省步骤、风险最小。你不能用任何工具。\n" +
        "严格按这个格式回答三行：\n投票：字母\n理由：一句话\n补充：给获胜方案补一条最重要的改进（没有就写“无”）"

    fun votePrompt(task: String, proposals: List<String>): String {
        val sb = StringBuilder("任务：\n").append(task.take(1000)).append("\n\n")
        proposals.forEachIndexed { i, p -> sb.append("【方案 ").append(letter(i)).append("】\n").append(p.trim().take(600)).append("\n\n") }
        return sb.append("请投票。").toString()
    }

    private val voteRe = Regex("投票\\s*[:：]\\s*(?:方案\\s*)?([A-Za-z])")
    private val reasonRe = Regex("理由\\s*[:：]\\s*(.+)")
    private val addonRe = Regex("补充\\s*[:：]\\s*(.+)")

    /** 解析一张票。看不懂或投了不存在的方案 → choice = -1（弃权）。 */
    fun parseVote(voter: Int, text: String, n: Int): Vote {
        val c = voteRe.find(text)?.groupValues?.get(1)?.uppercase()?.firstOrNull()
        val idx = if (c == null) -1 else (c - 'A').takeIf { it in 0 until n } ?: -1
        val reason = reasonRe.find(text)?.groupValues?.get(1)?.trim()?.take(80).orEmpty()
        val addon = addonRe.find(text)?.groupValues?.get(1)?.trim()?.take(120).orEmpty()
            .let { if (it == "无" || it == "没有" || it.equals("none", true)) "" else it }
        return Vote(voter, idx, reason, addon)
    }

    /** 计票。平票时选排在前面的（成员按“聪明”程度排过序）；没人投出有效票 → 0 号。 */
    fun tally(votes: List<Vote>, n: Int): Pair<Int, IntArray> {
        val counts = IntArray(n)
        for (v in votes) if (v.choice in 0 until n) counts[v.choice]++
        var best = 0
        for (i in 1 until n) if (counts[i] > counts[best]) best = i
        return best to counts
    }

    /** 交给执行员的决议，以及给用户看的会议记录。proposals 里空的表示这位议员没交方案。 */
    fun decide(members: List<Member>, proposals: List<String>, votes: List<Vote>): Result? {
        val valid = proposals.indices.filter { proposals[it].isNotBlank() }
        if (valid.isEmpty()) return null
        // 只在交了方案的人之间编号
        val shown = valid.map { proposals[it] }
        val (w, counts) = tally(votes, shown.size)
        val addons = votes.filter { it.choice == w && it.addon.isNotBlank() }.map { it.addon }.distinct().take(3)
        val winnerName = members[valid[w]].name
        val resolution = buildString {
            append("【AI 议会决议：").append(members.size).append(" 家 AI 各出方案后匿名投票，下面这个方案得票最多（")
            append(counts[w]).append(" 票），请按它执行；遇到方案没覆盖的情况自己判断】\n")
            append(shown[w].trim())
            if (addons.isNotEmpty()) {
                append("\n【其他议员的补充，尽量照顾到】\n")
                addons.forEach { append("- ").append(it).append('\n') }
            }
        }.trim()
        val minutes = buildString {
            shown.forEachIndexed { i, p ->
                append("方案 ").append(letter(i)).append("（").append(members[valid[i]].name).append("）· ").append(counts[i]).append(" 票")
                if (i == w) append(" ✓ 通过")
                append("\n").append(p.trim().take(300)).append("\n\n")
            }
            val said = votes.filter { it.choice >= 0 && it.reason.isNotBlank() }
            if (said.isNotEmpty()) {
                append("投票理由：\n")
                said.forEach { append("- ").append(members.getOrNull(it.voter)?.name ?: "?").append(" 投 ").append(letter(it.choice)).append("：").append(it.reason).append('\n') }
            }
        }.trim()
        return Result(w, counts, resolution, "执行：$winnerName 的方案\n\n$minutes")
    }

    private val SMART = listOf("anthropic", "openai", "gemini", "deepseek", "qwen", "kimi", "zhipu", "doubao", "siliconflow")

    /** 网页版对应的是哪一家（同一家用钥匙接了，就不重复请它的网页版）。 */
    val WEB_FAMILY = mapOf("chatgpt" to "openai", "claude" to "anthropic", "deepseek" to "deepseek",
        "kimi" to "kimi", "qwen" to "qwen", "doubao" to "doubao")

    private fun rank(id: String) = SMART.indexOf(id).let { if (it < 0) 99 else it }

    /**
     * 选议员：先用钥匙接入的（快、稳），再补网页版（不花钱）；同一家只请一次；按“聪明”程度排，最多 MAX_MEMBERS 家。
     */
    fun pick(connected: List<Member>): List<Member> {
        val cloud = connected.filter { it.kind != "web" }.sortedBy { rank(it.id) }
        val have = cloud.map { it.id }.toMutableSet()
        val web = connected.filter { it.kind == "web" }.sortedBy { rank(WEB_FAMILY[it.id] ?: it.id) }
            .filter { have.add(WEB_FAMILY[it.id] ?: ("web:" + it.id)) }
        return (cloud + web).take(MAX_MEMBERS)
    }
}
