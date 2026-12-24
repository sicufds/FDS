package app.fds

/** 看一句任务是什么样子（纯逻辑）。 */
object TaskShape {
    private val numbered = Regex("""(?m)^\s*(\d+[.、)）]|第[一二三四五六七八九十\d]+步)""")

    /**
     * 用户自己已经写好了步骤（“A → B → C”，或者 1. 2. 分行列出来）：方案已经有了，
     * 不用再开“提问官 + 方案”和 AI 议会，直接照着做。
     */
    fun stepsGiven(task: String): Boolean {
        val t = task.take(3000)
        val arrows = Regex("→|->|➡|＞").findAll(t).count()
        return arrows >= 2 || numbered.findAll(t).count() >= 2
    }

    private val ACTION = Regex("打开|帮我|帮忙|搜索|搜一|查一|查查|下载|设置|设个|发给|发送|发个|做一|做个|写一|写个|改一|修改|找一|找找|打电话|建一|新建|删除|删掉|整理|提醒|定时|闹钟|计算|算一|翻译|画一|画个|生成|导出|安装|播放|总结|分析|比价|订一|买一|项目|代码|文件|截图|登录|复制|发版|推送")
    private val FEEL = Regex("累|难过|伤心|开心|高兴|哈哈|嘿嘿|呜|烦|无聊|孤独|寂寞|想你|在吗|在不在|早安|晚安|睡不着|困|emo|焦虑|压力|委屈|生气|害怕|紧张|郁闷|心情|陪我|聊聊|聊天|你在干嘛|你在做什么")

    /**
     * 这句话是不是在聊天（说心情、分享日常、闲聊），而不是让 AI 去办事。纯逻辑。
     * 短、没有“帮我……打开……下载……”这类办事的词，就算聊天；有办事的词但主要是在说心情（“整理了一天文件好累”）也算。
     */
    /** 1.9.10 聊天快车道里仍然给的几个只读小工具（问天气、问时间、算个数、想起以前的事还能答对）。 */
    val CHAT_TOOLS = setOf("web.search", "web.fetch", "device.get_info", "calc.eval", "memory", "life.note", "image.gen")

    /** 走不走聊天快车道：是聊天、不带附件、不是体检/出门/接着做/开发模式。 */
    fun fastChat(task: String, special: Boolean, lastAnswer: String = ""): Boolean =
        !special && !task.contains("（附件在收集箱") && !followUp(task, lastAnswer) && isChat(task)

    /**
     * 1.9.46：上一句 AI 问了“要我…吗？”这类要动手的话，用户回“试试/好/行/做吧”——这是在让它执行任务，
     * 不能走聊天快车道（快车道没有干活的工具，它只好说“我没工具”）。
     */
    fun followUp(task: String, lastAnswer: String): Boolean {
        val t = task.trim().trimEnd('。', '！', '!', '~', '～', '.')
        if (t.length > 12 || lastAnswer.isBlank()) return false
        val yes = Regex("^(试试|试一下|好|好的|好啊|行|可以|去吧|做吧|弄吧|开始|嗯|对|要|要的|继续|来|来吧|去|弄|ok|OK|好嘞|冲|开干|安排|整|画吧|画)").containsMatchIn(t)
        val offered = Regex("要不要|要我|我可以|我来|试试吗|试试？|吗？|吗\\?|需要我|帮你|我去").containsMatchIn(lastAnswer.takeLast(200))
        return yes && offered
    }

    fun isChat(task: String): Boolean {
        val t = task.trim()
        if (t.isEmpty() || t.length > 150 || t.startsWith("【") || stepsGiven(t)) return false
        // 1.9.41：点了工具名、文件路径、或者“看看/拼/做/改/查”这类动词的，是要办事，不是闲聊
        if (Regex("\\b[a-z]+\\.[a-z_]+\\b|files/|\\.rwmod|\\.ini|\\.png|拼|做个|做一|改一|查一|查查|看看.*有哪些|预览|导出|修复|翻译|汉化").containsMatchIn(t)) return false
        if (!ACTION.containsMatchIn(t)) return true
        return FEEL.containsMatchIn(t) && !Regex("打开|帮我|帮忙|下载|设置|发给|删除|安装|提醒|闹钟").containsMatchIn(t)
    }
}
