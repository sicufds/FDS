package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.cage.ABILITIES
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.core.cage.Cls
import app.fds.core.cage.Feature
import app.fds.core.cage.ToolEffects
import app.fds.core.cage.ToolEffects.Rule
import app.fds.tools.files.FsGuard
import app.fds.tools.files.PhonePaths

/** 六项能力的显示和改动。纯逻辑，有测试。 */
internal object Ability {
    private val SCREEN = setOf(Feature.READ, Feature.TOUCH, Feature.TYPE, Feature.IMAGE)

    /** 页面上显示的处理方式，按记录里写的级别算。 */
    fun shown(r: CageRecord, c: Cls): Rule = if (shut(r, c)) Rule.DENY else r.mode(r.level ?: Level.CHAT, c)

    /** 因为功能全部关闭、没有可用的文件夹或整类禁令而不能用。 */
    private fun shut(r: CageRecord, c: Cls) = banned(r, c) || when (c) {
        Cls.B -> r.off.containsAll(SCREEN)
        Cls.C2 -> Feature.ADVANCED in r.off
        Cls.D2 -> r.inside?.isEmpty() == true
        else -> false
    }
    fun banned(r: CageRecord, c: Cls) = r.bans.any { it.kind == null && it.covers(c) }

    fun choices(r: CageRecord, c: Cls): List<Rule> = listOfNotNull(Rule.DIRECT, Rule.LISTED.takeIf { ToolEffects.rule(r.level ?: Level.CHAT, c) == Rule.LISTED }, Rule.ASK, Rule.DENY)

    /** 选了和级别默认相同的，就不单独记。整类禁令不在这里解除。 */
    fun set(r: CageRecord, c: Cls, m: Rule): CageRecord {
        val open = if (m == Rule.DENY) r else r.copy(off = r.off - when (c) { Cls.B -> if (shut(r, c)) SCREEN else emptySet(); Cls.C2 -> setOf(Feature.ADVANCED); else -> emptySet() },
            inside = if (c == Cls.D2 && r.inside?.isEmpty() == true) null else r.inside)
        return open.copy(modes = if (ToolEffects.rule(r.level ?: Level.CHAT, c) == m) open.modes - c else open.modes + (c to m))
    }

    /** 与级别默认不同的地方，写在级别旁边。 */
    fun changes(r: CageRecord): List<String> = buildList {
        for (c in ABILITIES) if (c in r.modes || shut(r, c) && !banned(r, c)) add(CageAccess.abilityLabel(c) + "：" + CageAccess.modeLabel(shown(r, c)))
        val parts = r.off.filterNot { it == Feature.ADVANCED || it in SCREEN && r.off.containsAll(SCREEN) }
        if (parts.isNotEmpty()) add("关闭：" + parts.sorted().joinToString("、") { it.label })
        r.inside?.takeIf { it.isNotEmpty() }?.let { add("手机文件仅限：" + it.sorted().joinToString("、")) }
    }
    fun reset(r: CageRecord) = r.copy(modes = emptyMap(), off = emptySet(), inside = null)
}

/** 系统的「所有文件访问」授权页。 */
internal fun openAllFiles(c: Context) { try { c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + c.packageName))) }
    catch (_: Exception) { try { c.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) { } } }

/** 每项能力：直接、询问或禁止；能再细分的，细分收在下面。 */
@Composable
internal fun AbilitySection(draft: CageRecord, change: (CageRecord) -> Unit) {
    val c = LocalContext.current; val skin = LocalSkin.current; val dim = Color(skin.muted)
    val changed = Ability.changes(draft)
    SkinSection("能力", "默认由信任级别决定，可逐项调整。删除、联系他人等操作始终逐次询问。") {
        for ((n, a) in ABILITIES.withIndex()) {
            if (n > 0) Spacer(Modifier.height(10.dp))
            SkinCard { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(CageAccess.abilityLabel(a), style = Type.bodyStrong)
                Text(when (a) { Cls.B -> "读取屏幕、点击、输入"; Cls.D2 -> "读取、修改、删除手机存储中的文件"; Cls.E2 -> "向网站提交内容和文件"; Cls.P2 -> "联系人、日历、剪贴板"
                    Cls.C2 -> "需要高级权限的系统操作"; else -> "拉取、推送、构建" }, style = Type.small, color = dim, modifier = Modifier.padding(bottom = 8.dp))
                val now = Ability.shown(draft, a)
                if (Ability.banned(draft, a)) Text("已由禁令禁止，请在下方「禁令」中解除。", style = Type.small, color = Color(skin.blocked))
                else SkinChips(Ability.choices(draft, a).map { it to when (it) { Rule.DIRECT -> "直接"; Rule.LISTED -> "名单内直接"; Rule.ASK -> "询问"; else -> "禁止" } }, now) { change(Ability.set(draft, a, it)) }
            }
                if (Ability.shown(draft, a) != Rule.DENY) when (a) {
                    Cls.B -> for (f in listOf(Feature.READ, Feature.TOUCH, Feature.TYPE, Feature.IMAGE)) Part(f, draft, change)
                    Cls.P2 -> Part(Feature.CLIPBOARD, draft, change)
                    Cls.D2 -> Folders(c, draft, change)
                    else -> {}
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SkinCard { SkinSwitch(Feature.SETTINGS.label, "音量、亮度、勿扰模式。谨慎级每次询问，其他级别直接执行", Feature.SETTINGS !in draft.off, true) { on -> change(draft.copy(off = if (on) draft.off - Feature.SETTINGS else draft.off + Feature.SETTINGS)) } }
        if (changed.isNotEmpty()) { Spacer(Modifier.height(10.dp)); SkinCard { SkinText("恢复为该级别的默认设置") { change(Ability.reset(draft)) } } }
    }
}

@Composable
private fun Part(f: Feature, r: CageRecord, change: (CageRecord) -> Unit) =
    SkinSwitch(f.label, when (f) { Feature.IMAGE -> "用于无法直接读取文字的界面。在本机识别，结果可能发给所用模型"; Feature.CLIPBOARD -> "关闭后不能读写剪贴板"; else -> "" }, f !in r.off) { on -> change(r.copy(off = if (on) r.off - f else r.off + f)) }

/** 手机文件的范围：不限定，或只限所选的文件夹。以外一律禁止。 */
@Composable
private fun Folders(c: Context, r: CageRecord, change: (CageRecord) -> Unit) {
    val skin = LocalSkin.current; val dim = Color(skin.muted)
    var allowed by remember { mutableStateOf(FsGuard.hasAllFilesPermission()) }
    LaunchedEffect(Unit) { while (!allowed) { kotlinx.coroutines.delay(1_000); allowed = FsGuard.hasAllFilesPermission() } }
    val dirs = remember(allowed) { if (allowed) PhonePaths.directories(FsGuard.root()).sortedBy { it.lowercase() } else emptyList() }
    SkinLine()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("范围", style = Type.small, color = dim, modifier = Modifier.padding(bottom = 8.dp))
        SkinChips(listOf(false to "所有文件夹", true to "仅所选文件夹"), r.inside != null) { only ->
            change(r.copy(inside = if (only) r.inside ?: setOf(dirs.firstOrNull { it == "Download" } ?: dirs.firstOrNull() ?: "Download") else null)) }
        Text(if (r.inside == null) "不含其他应用的数据文件夹。" else "所选文件夹以外一律禁止。首尾空格属于文件夹名称。", style = Type.small, color = dim, modifier = Modifier.padding(top = 8.dp))
    }
    if (!allowed) SkinLink("授予「所有文件访问」", "未授权时，智能体无法使用手机文件") { openAllFiles(c) }
    r.inside?.let { chosen -> for (d in (dirs + chosen.sorted()).distinct()) {
        val odd = if (d == d.trim()) d else "「$d」（开头空白 ${d.length - d.trimStart().length}，末尾空白 ${d.length - d.trimEnd().length}）"
        SkinSwitch(odd, if (allowed && d !in dirs) "未找到该文件夹" else "", d in chosen) { on -> if (on) change(r.copy(inside = chosen + d)) else if (chosen.size > 1) change(r.copy(inside = chosen - d)) else change(Ability.set(r, Cls.D2, Rule.DENY)) }
    } }
}

/** 旧开关换算后的结果，更新后显示一次：哪些能力因原来的开关被关闭，可以直接去调整。 */
@Composable
internal fun SwitchReport(onClose: () -> Unit) {
    val c = LocalContext.current; val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var open by remember { mutableStateOf<Principals.Principal?>(null) }; var tick by remember { mutableStateOf(0) }
    val all = remember(tick) { CageAccess.everyone(c, prefs) }
    SkinPage("权限设置已更新", onClose, bottom = { SkinButton("完成", Modifier.fillMaxWidth()) { onClose() } }) {
        Text("原来的权限档位、逐项开关和文件管理范围已取消，改为在每个智能体的权限页中设置。原有设置已自动换算，没有放宽任何一项。", style = Type.body)
        SkinSection("换算结果", "点击可前往调整。") { SkinCard {
            all.forEachIndexed { n, p ->
                val lines = remember(tick, p.id) { CageAccess.draft(c, p.id)?.let { r -> if (r.level == Level.CHAT) listOf("仅支持对话") else Ability.changes(r) + listOfNotNull("联网：关闭".takeIf { !r.network }, "读取通知：关闭".takeIf { !r.readNotifications }) } ?: listOf("记录无法读取，已停用") }
                SkinLink(p.name, lines.ifEmpty { listOf("按信任级别处理") }.joinToString("\n"), CageAccess.label(CageAccess.effective(c, p.id)).substringAfter("· "), first = n == 0) { open = p }
            }
        } }
        SkinSection("变更严格的两处") { SkinCard { for ((n, t) in listOf("从未设置过「读取通知」时，智能体不能打开通知栏", "关闭「读取屏幕」后，插件不能连续读取屏幕").withIndex()) { if (n > 0) SkinLine(); Text(t, Modifier.fillMaxWidth().padding(16.dp), style = Type.body) } } }
    }
    open?.let { p -> PrincipalPage(p) { open = null; tick++ } }
}
