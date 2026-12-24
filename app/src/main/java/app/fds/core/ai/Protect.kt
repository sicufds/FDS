package app.fds.core.ai

/**
 * 1.9.57 禁区：FDS 自己的 AI 改仓库（repos/…）时，约束它的规则它自己改不了。
 * 「考生不能当考官」：构建脚本、CI、依赖、签名、权限声明、测试和考试判分器一律不让写。
 * 这些要改，只能由用户自己或更高权限的审核流程来。
 */
object Protect {
    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("(^|/)\\.github/") to "自动构建配置",
        Regex("(^|/)(build|settings)\\.gradle(\\.kts)?$") to "构建脚本",
        Regex("(^|/)gradle(\\.properties|/)") to "构建配置",
        Regex("(^|/)gradlew(\\.bat)?$") to "构建脚本",
        Regex("(^|/)AndroidManifest\\.xml$") to "权限声明",
        Regex("\\.(jks|keystore|p12)$") to "签名密钥",
        Regex("(^|/)src/(test|androidTest)/") to "测试",
        Regex("(^|/)(WorkExam|Bench|Protect)\\.kt$") to "考试判分和禁区规则"
    )

    /** 返回禁区名字；不在禁区返回 null。只管工作区 repos/ 里的仓库。 */
    fun blocked(path: String?): String? {
        val p = path.orEmpty().trim().replace('\\', '/').trimStart('/')
        if (!p.startsWith("repos/")) return null
        return RULES.firstOrNull { it.first.containsMatchIn(p) }?.second
    }
}
