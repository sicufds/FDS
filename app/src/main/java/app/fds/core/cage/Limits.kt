package app.fds.core.cage

import app.fds.core.tool.Capability
import app.fds.core.tool.Target
import app.fds.core.tool.ToolBook
import app.fds.core.tool.ToolDescriptor

/** 可以单独对某个智能体关掉的功能。 */
internal enum class Feature(val label: String, private val capability: Capability) {
    READ("读取屏幕", Capability.ACCESSIBILITY_SERVICE),
    TOUCH("点击与滑动", Capability.ACCESSIBILITY_TOUCH),
    TYPE("输入文字", Capability.ACCESSIBILITY_INPUT),
    IMAGE("截图识字", Capability.SCREEN_IMAGE),
    SETTINGS("调整系统设置", Capability.SYSTEM_SETTINGS),
    CLIPBOARD("剪贴板", Capability.CLIPBOARD),
    ADVANCED("高级权限", Capability.SHIZUKU);

    companion object {
        fun of(d: ToolDescriptor): Set<Feature> = of(d.id, d.requiredCapabilities)
        /** 插件连续看屏幕没有写明要读屏，按读屏算。 */
        fun of(id: String, needs: Set<Capability>): Set<Feature> =
            values().filter { it.capability in needs || it == READ && id == "screen.watch" }.toSet()
    }
}

/** 只能用哪些手机文件夹。 */
internal object PhoneScope {
    /** 名字原样保存，但必须是存储里的正常路径。 */
    fun valid(folder: String): Boolean = folder.length in 1..300 && folder.none { it.isISOControl() } && !CageTarget.folder(folder).isNullOrEmpty()

    /** 新范围里有旧范围以外的地方。 */
    fun widens(old: Set<String>?, new: Set<String>?): Boolean = old != null && (new == null || new.any { n -> old.none { n == it || n.startsWith("$it/") } })

    /** 两份范围都允许的部分。 */
    fun both(a: Set<String>?, b: Set<String>?): Set<String>? = when { a == null -> b; b == null -> a
        else -> (a.filter { !widens(b, setOf(it)) } + b.filter { !widens(a, setOf(it)) }).toSet() }

    /** 超出范围返回理由。认不出是哪个文件夹的不在这里拦：照常询问，执行时文件工具还会再核对一次。 */
    fun refuse(id: String, e: ToolEffect, t: Targets, inside: Set<String>): String? {
        if (Cls.D2 !in e.classes) return null
        val on = ToolBook[id]?.target ?: return OUT
        // 应用自己的文件夹另按应用逐个同意，不在这份名单里；一个文件夹都不许用时才一起禁止
        if (on.app == Target.App.DATA_FOLDER) return if (inside.isEmpty()) NONE else null
        if (on.folder == Target.Folder.NONE || id in FIXED) return null
        // 这几个工具的路径也可以是工作区里的，那不算手机文件
        val phone = t.known[Kind.FOLDER].orEmpty().filterNot { id in MIXED && app.fds.tools.game.Game.inWorkspace(it) || on.folder == Target.Folder.PHONE_SIDE && it.startsWith("安装包:") }
        if (phone.isEmpty() && t.known[Kind.FOLDER].orEmpty().isNotEmpty()) return null
        if (inside.isEmpty()) return NONE
        val rules = inside.mapNotNull { CageTarget.folder(it) }
        return if (phone.all { f -> f.isEmpty() && id in LISTING || rules.any { CageTarget.within(Kind.FOLDER, f, it) } }) null else OUT
    }

    /** 列出和搜索存储根目录时，只会给出范围内的文件夹。 */
    private val LISTING = setOf("fs.list", "fs.search")
    /** 固定存进「下载/FDS」，每次都问，和原来一样不看文件夹范围。 */
    private val FIXED = setOf("web.download", "browser.download")
    private val MIXED = setOf("file.inspect", "image.view", "image.edit", "vision.look", "vision.detect")
    private const val NONE = "用户未允许该智能体使用手机文件。不要换其他方式，也不要申请重新开启。"
    private const val OUT = "这个位置不在用户允许该智能体使用的文件夹内。不要换其他方式，也不要申请扩大范围。"
}

/**
 * 旧的全局开关换算成每个智能体自己的设置。只会相同或更严：先算好，核对通过后才启用，见 LimitsTest。
 * 应用白名单已不参与判断（信任级别取代了它），不换算；黑名单换算成全局禁令。
 */
internal object OldSwitches {
    /** saved：开关保存过的值，从没设置过为 null。 */
    class Old(val files: String, val folders: Set<String>, val black: Set<String>, val saved: (String) -> Boolean?)

    private val LOCAL = mapOf("allow_read" to Feature.READ, "allow_touch" to Feature.TOUCH, "allow_type" to Feature.TYPE)
    private val ALL = mapOf("allow_ocr" to Feature.IMAGE, "allow_settings" to Feature.SETTINGS, "allow_clipboard" to Feature.CLIPBOARD, "allow_shizuku" to Feature.ADVANCED)

    /** remote：外部 AI 和另一台手机原本就不受读屏、点击、输入三项限制，保持不变。 */
    fun convert(r: CageRecord, old: Old, remote: Boolean): CageRecord = r.copy(
        off = r.off + (if (remote) ALL else LOCAL + ALL).filterKeys { old.saved(it) != true }.values,
        network = r.network && old.saved("allow_web") != false,
        readNotifications = r.readNotifications && old.saved("allow_notif") == true,
        inside = when (old.files) {
            "all" -> r.inside
            // 已经另有范围时取两者都允许的部分
            "folders" -> old.folders.filter(PhoneScope::valid).toSet().let { f -> r.inside?.let { have -> f.filterTo(HashSet()) { !PhoneScope.widens(have, setOf(it)) } } ?: f }
            else -> emptySet()
        }
    )

    /** 黑名单里认不出的包名不可能对应任何应用，略过。 */
    fun common(old: Old): Set<Ban> = old.black.mapNotNull { CageTarget.normal(Kind.APP, it) }.map { Ban(Ban.ALL, Kind.APP, it) }.toSet()
}
