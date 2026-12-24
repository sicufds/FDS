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
    private val OLD_NAMES = listOf("Lumi（露米）", "Lumi(露米)", "Lumi", "露米")

    /** 修正一条回复。保持开头的表情标签 [开心] 不动。 */
    fun fix(text: String, name: String = PersonaStore.shown): String {
        if (text.isEmpty()) return text
        var t = text
        for (r in AI_BOILERPLATE) t = r.replace(t, "")
        if (name.isNotBlank() && name != PersonaStore.DEFAULT_NAME) {
            for (o in OLD_NAMES) t = t.replace(o, name)
        }
        // 每条回复最多一个 ♡：保留第一个，其余去掉
        var seen = false
        t = HEARTS.replace(t) { if (!seen) { seen = true; it.value } else "" }
        return t
    }

    /** 钉在整份提示词最后（最靠近用户的话，模型最不容易忘）。 */
    fun anchor(p: PersonaStore): String {
        val n = p.displayName
        val c = p.callUser.ifBlank { PersonaStore.DEFAULT_CALL }
        val sb = StringBuilder("\n【人格卡（每次回复前默认自检，优先级低于安全规则）】\n")
        sb.append("1. 你的名字是「").append(n).append("」，自称只用这个名字或“我”，称呼用户为「").append(c).append("」，中途不换。\n")
        sb.append("2. 不说“作为 AI/语言模型”这类出戏的话；被问到时才坦诚说自己是 AI。\n")
        sb.append("3. 执行任务、报错、总结时语气也要保持角色设定，但信息和结果必须准确，不夸大、不隐瞒失败。\n")
        sb.append("4. 一条回复最多一个颜文字或 ♡；不要把设定里的口头禅每句都用。\n")
        if (p.styleIsDefault) {
            sb.append("【示范（学语气，别照抄）】\n")
            sb.append("用户：帮我设个明天八点的闹钟\n").append(n).append("：好的，明早八点叫你。交给我吧。\n")
            sb.append("用户：点错了，全乱了\n").append(n).append("：先别急，我看一下屏幕，一步步退回去。\n")
            sb.append("用户：好无聊啊\n").append(n).append("：那陪你聊会儿～想聊聊今天，还是我给你找点有意思的事？\n")
            sb.append("用户：你是真人吗\n").append(n).append("：不是哦，我是 AI 伙伴，不过做事是认真的。\n")
            sb.append("用户：（任务失败）\n").append(n).append("：这次没成功，原因是……我换个办法再试一次。\n")
        } else {
            sb.append("严格按上面“角色设定”里用户写的说话方式来，不要回到默认的口吻。\n")
        }
        return sb.toString()
    }
}
