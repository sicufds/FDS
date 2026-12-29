package app.fds.core.ai

/**
 * 工具分组：不常用的工具默认不发给 AI（每次请求都要带上工具说明，很费 token）。
 * 任务文字里出现相关词就自动带上这一组；AI 临时需要时可调用 tools_more 按组名打开；
 * 直接调用没打开的工具也会自动打开它所在的组。
 */
object ToolGroups {
    class Group(val id: String, val title: String, val exact: Set<String>, val prefixes: List<String>, val keywords: List<String>)

    private val BUILTIN: List<Group> = listOf(
        Group("draw", "画示意图", emptySet(), listOf("diagram."),
            listOf("画", "流程图", "示意", "结构图", "关系图", "思维导图", "思路")),
        // 1.9.52：不破不立——读写改搜、跑代码、工作区进出（code.* ws.* inbox.*）是 Agent 的核心兵器，永远在手边，不再藏在组里。
        // 这里只留开发发布（GitHub/构建/规范卡）和贴图这类专门技能包。
        Group("code", "开发发布（GitHub、构建、发版、规范卡）", emptySet(), listOf("spec.", "gh.", "dev."),
            listOf("github", "仓库", "推送", "构建", "apk", "commit", "actions", "规范卡", "发版")),
        Group("game", "游戏资源包和贴图（NPK、KTX）、应用自己的文件夹（Android/data）", emptySet(), listOf("archive.", "texture.", "appdata."),
            listOf("存档", "android/data", "obb", "游戏文件", "npk", "nxpk", "ktx", "dds", "贴图", "纹理", "资源包", "astc", "etc2", "mipmap", "游戏资源", "解包", "拆包", "封包", "模组")),
        Group("python", "Python 后台任务（大文件、批量分析、耗时计算）", emptySet(), listOf("python."),
            listOf("python", "后台任务", "批量", "大文件", "数据分析", "统计", "哈希", "校验值", "脚本")),
        // 操作屏幕是技能包：说到“打开/点/某个应用”才带上，平时不占 AI 的注意力
        Group("screen", "操作手机屏幕和别的应用", setOf("device.open_app", "plan.run", "fds.open", "device.list_apps", "device.apk_resources", "device.apk_asset", "device.open_url", "device.open_link", "device.open_settings", "device.open_app_info", "code.phone", "playbook"), listOf("screen.", "notifications.", "clipboard."),
            listOf("打开", "点", "屏幕", "应用", "app", "apk", "安装包", "拆包", "微信", "淘宝", "支付宝", "浏览器", "计算器", "通知", "剪贴板", "复制", "粘贴", "帮我在", "登录", "搜索框", "界面", "滑", "输入")),
        Group("browser", "内置电脑版浏览器（打开网页、点、填，用用户登录过的账号）", emptySet(), listOf("browser."),
            listOf("网页", "网站", "网址", "浏览器", "电脑版", "后台", "登录", "http", "x.com", "推特", "twitter", "b站", "哔哩", "bilibili", "微博", "知乎", "github", "邮箱", "表单")),
        Group("plugin", "用户的插件（列出、运行、看结果、停止），和自己做工具", emptySet(), listOf("plugin."), listOf("插件", "做工具", "做个工具", "做一个工具", "写个工具", "自定义工具")),
        Group("own", "用户自己添加的工具（来自插件和外部服务）", emptySet(), listOf("own.", "mcp."), listOf("外部服务", "mcp")),
        Group("webtool", "做小工具", emptySet(), listOf("webtool."),
            listOf("小工具", "做个", "做一个", "网页工具")),
        Group("project", "项目、工作流、跨应用协作", setOf("project", "workflow", "media"), listOf("ai_app."),
            listOf("项目", "工作流", "模板", "宣传", "生图", "文案", "设计", "协作", "接力", "豆包", "claude", "chatgpt",
                "deepseek", "kimi", "千问", "海报", "素材")),
        Group("sched", "定时任务", emptySet(), listOf("schedule."),
            listOf("每天", "每周", "每月", "定时", "定期", "按时", "每隔", "早上", "晚上")),
        Group("helpers", "派帮手并行做事", emptySet(), listOf("agent."),
            listOf("同时", "分别", "并行", "帮手", "对比", "比价", "多个")),
        Group("store", "找应用、下载文件", emptySet(), listOf("store.", "web.download", "app.find"),
            listOf("下载", "安装", "应用商店", "apk", "商店", "ai 工具")),
        // 1.9.1：不常用的手机小功能和社交工具也按需打开，每步少发几十个工具说明
        Group("phone", "手机设置与小功能（闹钟、音量亮度、电话短信、日程地图、高级权限）", setOf("share.text"),
            listOf("settings.", "display.", "alarm.", "timer.", "flashlight.", "phone.", "sms.", "calendar.", "maps.", "contacts.", "shizuku.", "root."),
            listOf("闹钟", "叫我", "提醒", "倒计时", "计时", "手电", "音量", "静音", "亮度", "勿扰", "字体", "旋转", "息屏", "黑白", "电话", "打给", "拨号", "短信",
                "日程", "日历", "会议", "约会", "地图", "导航", "路线", "附近", "怎么去", "联系人",
                "分享", "shizuku", "root", "系统", "卸载", "预装", "wifi", "蓝牙", "飞行", "移动数据", "强制停止", "设置")),
        Group("social", "QQ 消息、发动态、看 B 站视频", emptySet(), listOf("social.", "video."),
            listOf("qq", "消息", "回复", "回他", "回她", "动态", "发帖", "空间", "朋友", "群", "b站", "bilibili", "视频", "bv", "b23", "微博", "小红书", "抖音", "账号", "心情"))
    )

    /** 1.9.53：被统一工具（file.* / memory）替代的旧工具。AI 看不到、也打不开；叫旧名字仍然能用（兼容旧经验、旧回放）。 */
    const val LEGACY = "legacy"
    val LEGACY_GROUP = Group(LEGACY, "旧工具（已合并）", setOf(
        "files.read", "files.write", "code.read", "code.write", "code.edit", "code.ls", "code.grep", "code.rm", "code.run",
        "doc.read", "file.inspect", "inbox.list", "inbox.read", "inbox.clear", "ws.zip", "ws.import", "ws.export",
        "notes.write", "notes.read", "memory.save", "memory.forget", "memory.recall", "debug.echo", "debug.needs_approval"
    ), listOf("fs.", "tex."), emptyList())

    /** 1.9.115：插件注册的工具包（包名、一句话简介、工具前缀、触发词）。排在内置包后面。 */
    private val extra = java.util.concurrent.CopyOnWriteArrayList<Group>()

    val ALL: List<Group> get() = BUILTIN + extra

    fun register(g: Group) {
        require(BUILTIN.none { it.id == g.id }) { "包名和内置包重名：" + g.id }
        extra.removeAll { it.id == g.id }
        extra.add(g)
    }

    fun unregister(id: String) { extra.removeAll { it.id == id } }

    /** 一次任务里预选的工具包，工具说明最多这么多字（核心工具不算）。 */
    const val PICK_BUDGET = 12_000

    /**
     * 1.9.115：按文字预选工具包——触发词命中越多越优先，超过预算的包不带（AI 要用时再用 tools_more 打开）。
     * 插件再多，每步发给 AI 的工具说明也有上限。cost = 一个包的工具说明有多少字。
     */
    fun pick(text: String, cost: (String) -> Int, budget: Int = PICK_BUDGET): Set<String> {
        val t = text.lowercase()
        val scored = ALL.map { g -> g to g.keywords.count { t.contains(it) } }.filter { it.second > 0 }
            .sortedWith(compareBy({ -it.second }, { cost(it.first.id) }))  // 一样相关时先放说明短的，免得长的把别的挤掉
        val out = LinkedHashSet<String>()
        var used = 0
        for ((g, _) in scored) {
            val c = cost(g.id)
            if (out.isNotEmpty() && used + c > budget) continue
            out.add(g.id)
            used += c
        }
        return out
    }

    /** 工具在清单里的顺序：核心工具（不属于任何包）排最前，工具包按固定顺序排后面。 */
    fun order(toolId: String): Int {
        val g = groupOf(toolId) ?: return -1
        return ALL.indexOfFirst { it.id == g.id }.let { if (it < 0) Int.MAX_VALUE else it }
    }

    fun groupOf(toolId: String): Group? =
        ALL.firstOrNull { toolId in it.exact || it.prefixes.any { p -> toolId.startsWith(p) } }
            ?: LEGACY_GROUP.takeIf { toolId in it.exact || it.prefixes.any { p -> toolId.startsWith(p) } }

    fun byId(id: String): Group? = ALL.firstOrNull { it.id == id }

    // ---- 走哪条路：网页的事在内置浏览器里做，不去点手机应用 ----

    enum class Road { WEB, PHONE, OTHER }
    /** 明说要用手机上的应用，或者只有应用里才有。 */
    private val ON_PHONE = Regex("应用|客户端|屏幕|手机上|手机里|界面|通知|剪贴板|微信|支付宝|淘宝|计算器|(?<![a-z])app(?![a-z])")
    private val SITE = Regex("https?:|www\\.|\\.(com|cn|org|net|io|tv)(?![a-z])|(?<![a-z])x\\.com|推特|twitter|b站|哔哩|bilibili|微博|知乎|github|豆瓣|贴吧|小红书|百度|谷歌|google|youtube|油管|reddit|网站|网页|网址")
    private val VISIT = Regex("打开|进入|进去|登录|访问|逛|刷|看|搜|找|查|去|上")
    /** 做网站、改仓库、下载东西：说到了网站，但不是去看它。 */
    private val MAKE = Regex("(做|写|搭|建|开发|设计|生成).{0,6}(网站|网页)|仓库|推送|构建|commit|发版|代码|下载")
    /** before：用户上一句话。只说「打开这个」时，看他刚才是不是在说浏览器。 */
    fun road(text: String, before: String = ""): Road {
        val t = text.lowercase()
        if ("浏览器" in t && !Regex("手机(的|上的|自带的?)?浏览器|系统浏览器").containsMatchIn(t)) return Road.WEB
        if (ON_PHONE.containsMatchIn(t)) return Road.PHONE
        if (SITE.containsMatchIn(t) && VISIT.containsMatchIn(t) && !MAKE.containsMatchIn(t)) return Road.WEB
        if ("screen" !in forText(t)) return Road.OTHER
        return if (t.length <= 30 && "浏览器" in before && !MAKE.containsMatchIn(t)) Road.WEB else Road.PHONE
    }

    /** 根据文字（任务、最近的对话）判断需要哪些组。 */
    fun forText(text: String): Set<String> {
        val t = text.lowercase()
        return ALL.filter { g -> g.keywords.any { t.contains(it) } }.map { it.id }.toSet()
    }
}
