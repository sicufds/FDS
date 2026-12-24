package app.fds

/**
 * 标签分类记忆：每件往事贴上几个简短标签（话题、地点、人、物），想事情时先按标签找。
 *
 * 标签有两个来源：
 *  1. AI 自己贴：每次回复最后一行写〔标签：出行,米兰,火车票〕，FDS 收下标签、把这行从回复里去掉（用户看不到，几乎不花钱）。
 *  2. 本地词典：常见大类（出行、编程、美食……）按同义词自动贴，没网、AI 没写也能分类；
 *     “火车”和“高铁”说法不同，但都会落到 #出行，于是能互相想起来。
 */
object MemoryTags {
    const val MAX_TAGS = 6
    private const val MAX_LEN = 8

    /** 大类 → 同义词。说到任意一个词，就贴上这个大类。 */
    val CATEGORIES: Map<String, List<String>> = linkedMapOf(
        "出行" to listOf("火车", "高铁", "动车", "机票", "航班", "飞机", "车票", "打车", "地铁", "公交", "旅行", "旅游", "酒店", "导航", "路线", "trenitalia", "uber"),
        "编程" to listOf("代码", "编程", "仓库", "github", "构建", "编译", "bug", "报错", "kotlin", "python", "apk", "提交", "开发模式"),
        "FDS" to listOf("fds", "露米", "lumi", "更新包", "工作台"),
        "美食" to listOf("吃饭", "餐厅", "外卖", "菜谱", "做饭", "好吃", "咖啡", "奶茶", "披萨", "面条"),
        "购物" to listOf("买", "下单", "淘宝", "京东", "拼多多", "亚马逊", "amazon", "价格", "优惠", "快递"),
        "学习" to listOf("学习", "作业", "考试", "课程", "背单词", "论文", "复习", "老师", "学校"),
        "工作" to listOf("工作", "上班", "会议", "老板", "同事", "简历", "面试", "加班", "客户"),
        "健康" to listOf("睡觉", "失眠", "运动", "跑步", "健身", "医院", "感冒", "吃药", "体重"),
        "娱乐" to listOf("游戏", "电影", "动漫", "番剧", "视频", "b站", "哔哩", "抖音", "音乐", "小说", "直播"),
        "社交" to listOf("qq", "微信", "群聊", "朋友", "贴吧", "微博", "小红书", "推特", "x.com"),
        "家人" to listOf("妈妈", "爸爸", "家里", "老婆", "老公", "孩子", "爷爷", "奶奶", "弟弟", "妹妹", "哥哥", "姐姐"),
        "天气" to listOf("天气", "下雨", "温度", "气温", "降温", "下雪"),
        "提醒" to listOf("提醒", "闹钟", "日程", "日历", "待办", "定时"),
        "手机" to listOf("设置", "电量", "截图", "通知", "权限", "无障碍", "wifi", "蓝牙"),
        "AI" to listOf("模型", "deepseek", "gemini", "claude", "openai", "gpt", "提示词", "token"),
        "出门玩" to listOf("出门玩", "闲逛", "见闻日记")
    )

    private val trailing = Regex("\\s*[〔\\[【(（]\\s*(?:记忆)?标签\\s*[:：]\\s*([^〕\\]】)）\\n]{1,120})[〕\\]】)）]\\s*$")

    /** 把回复末尾的〔标签：…〕拿下来。返回（去掉标签行的回复，标签）。 */
    fun parse(answer: String): Pair<String, List<String>> {
        val m = trailing.find(answer) ?: return answer to emptyList()
        return answer.removeRange(m.range).trimEnd() to clean(m.groupValues[1].split(',', '，', '、', ' ', '#', '/', ';', '；'))
    }

    fun clean(raw: List<String>): List<String> =
        raw.map { it.trim().trim('#', '"', '“', '”').take(MAX_LEN) }
            .filter { it.isNotEmpty() && !MemoryStore.looksSensitive(it) }
            .distinctBy { it.lowercase() }
            .take(MAX_TAGS)

    /** 本地词典自动贴的大类标签。 */
    fun auto(text: String): List<String> {
        val t = text.lowercase()
        return CATEGORIES.filter { (cat, words) -> t.contains(cat.lowercase()) || words.any { t.contains(it) } }.keys.toList()
    }

    /** 一句话里提到了哪些标签：词典大类 + 已有标签里被直接说到的。 */
    fun inQuery(query: String, known: Collection<String>): Set<String> {
        val q = query.lowercase()
        val out = LinkedHashSet<String>(auto(query))
        for (k in known) if (k.length >= 2 && q.contains(k.lowercase())) out.add(k)
        return out
    }

    /** 合并：AI 贴的在前，词典大类补在后。 */
    fun merge(ai: List<String>, text: String): List<String> =
        (clean(ai) + auto(text)).distinctBy { it.lowercase() }.take(MAX_TAGS + 2)
}
