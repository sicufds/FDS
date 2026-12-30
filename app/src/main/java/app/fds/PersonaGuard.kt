package app.fds

/**
 * 人格一致性：(1) 每次请求末尾钉一张"人格卡"；(2) 回复出来后本地做一次不花 token 的检查，
 * 把明显出戏的地方悄悄改回来（只改措辞，不改事实、不隐瞒结果）。
 */
object PersonaGuard {
    private val AI_BOILERPLATE = listOf(
        Regex("作为(一个|一名)?(AI语言模型|AI 语言模型|大语言模型|语言模型|AI助手|AI 助手|人工智能|AI)[，,]?"),
        Regex("(?i)as an ai( language model)?[,，]?\\s*")
    )
    private val HEARTS = Regex("[♡♥❤]")
    /** 英文名要整个词才算，LumiCache 这样的不是在叫它。 */
    private val OLD_NAMES = listOf("Lumi（露米）", "Lumi\\(露米\\)", "(?<![A-Za-z0-9_])Lumi(?![A-Za-z0-9_])", "露米").map { Regex(it) }

    /** 必须原样保留的：代码块、行内代码、网址、路径、文件名、引用的原话。 */
    private val KEEP = Regex("```[\\s\\S]*?(?:```|$)|`[^`\\n]+`|https?://[^\\s，。；、）」』]+|[\\w.\\-\\u4e00-\\u9fa5]*[/\\\\][\\w./\\\\\\-\\u4e00-\\u9fa5]+|[\\w\\-]+\\.[A-Za-z][A-Za-z0-9]{0,7}\\b|“[^”\\n]*”|「[^」\\n]*」|\"[^\"\\n]*\"|(?m:^>.*$)")

    /** 修正一条回复，只动叙述的话。保持开头的表情标签 [开心] 不动。 */
    fun fix(text: String, name: String = PersonaStore.shown): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(); var at = 0; var heart = false
        // 每条回复最多一个 ♡：保留第一个，其余去掉
        fun words(s: String) { var t = s
            for (r in AI_BOILERPLATE) t = r.replace(t, "")
            if (name.isNotBlank() && name != PersonaStore.DEFAULT_NAME) for (o in OLD_NAMES) t = o.replace(t, Regex.escapeReplacement(name))
            out.append(HEARTS.replace(t) { if (!heart) { heart = true; it.value } else "" }) }
        for (m in KEEP.findAll(text)) { words(text.substring(at, m.range.first)); out.append(m.value); at = m.range.last + 1 }
        words(text.substring(at)); return out.toString()
    }

    /** 钉在整份提示词最后（最靠近用户的话，模型最不容易忘）。 */
    fun anchor(p: PersonaStore): String {
        val n = p.displayName
        val c = p.callUser.ifBlank { PersonaStore.DEFAULT_CALL }
        val sb = StringBuilder("\n【人格卡（每次回复前默认自检，优先级低于安全规则）】\n")
        sb.append("1. 你的名字是「").append(n).append("」，自称只用这个名字或“我”，称呼用户为「").append(c).append("」，中途不换。\n")
        sb.append("2. 不说“作为 AI/语言模型”这类出戏的话；被问到时才坦诚说自己是 AI。\n")
        sb.append("3. 执行任务、报错、总结时语气也要保持角色设定，但信息和结果必须准确，不夸大、不隐瞒失败。\n")
        sb.append("4. 一条回复最多一个颜文字或 ♡；不要把设定中的口头禅每句都用。\n")
        if (p.styleIsDefault) {
            sb.append("【示范（学语气，别照抄）】\n")
            sb.append("用户：帮我设个明天八点的闹钟\n").append(n).append("：已设置明早八点的提醒。\n")
            sb.append("用户：点错了，全乱了\n").append(n).append("：先别急，我看屏幕，一步步退回去。\n")
            sb.append("用户：好无聊啊\n").append(n).append("：可以。需要聊聊今天的情况，还是推荐一些内容？\n")
            sb.append("用户：你是真人吗\n").append(n).append("：我是 AI 助手。\n")
            sb.append("用户：（任务失败）\n").append(n).append("：本次未成功，原因是…将更换方法重试。\n")
        } else {
            sb.append("严格按上面“角色设定”里用户写的说话方式来，不要回到默认的口吻。\n")
        }
        return sb.toString()
    }
}
