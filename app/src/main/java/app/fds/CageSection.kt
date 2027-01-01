package app.fds

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.fds.core.cage.Cage
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageTarget
import app.fds.core.cage.Kind
import app.fds.core.cage.CageRecord

/** 还没保存的改动，由整页的底部按钮来存。 */
internal class CageEdit {
    var changed by mutableStateOf(false)
    /** 用户真的动过；旧权限换算过来、还没保存的不算。 */
    var touched by mutableStateOf(false)
    var msg by mutableStateOf("")
    var save: () -> Unit = {}
}

/** 某个智能体的全部权限：级别与时限、名单、禁令、联网与通知、特别授予。禁令和暂停立即生效，其余改动在点「保存」后生效。 */
@Composable
internal fun CageSection(subject: String, title: String, edit: CageEdit) {
    val c = LocalContext.current
    ProtectSelf()
    var tick by remember { mutableStateOf(0) }
    val stored = remember(subject, tick) { CageAccess.record(c, subject) }
    val saved = remember(subject, tick) { CageAccess.draft(c, subject) }
    var msg by remember(subject) { mutableStateOf("") }
    val skin = LocalSkin.current
    val dim = Color(skin.muted)
    val small = Type.small
    if (stored == null || saved == null) {
        Text(if (stored == null) "权限记录无法读取，该智能体的操作已全部停用。" else "原拒绝列表含无法识别的条目。为避免遗漏限制，该智能体的操作已全部停用。",
            style = Type.body, color = Color(LocalSkin.current.blocked), modifier = Modifier.padding(top = 12.dp))
        Text("可重置为 C 级（仅对话），再重新设置级别和禁令。", style = small, color = dim, modifier = Modifier.padding(vertical = 8.dp))
        SkinButton("重置为 C 级", Modifier.fillMaxWidth()) { val lost = CageAccess.reset(c, subject); msg = if (lost.isEmpty()) "已重置" else "已重置。原来列出的：" + lost.joinToString("、") + "，如有需要，请重新添加为禁令"; tick++ }
        return
    }
    if (msg.startsWith("已重置")) Text(msg, style = small, color = Color(skin.primary), modifier = Modifier.padding(bottom = 10.dp))
    val migrating = stored.level == null
    // 禁令单独立即生效。生效后页面会重新读取记录，这里带着其他还没保存的改动
    var carry by remember(subject) { mutableStateOf<Pair<CageRecord, Int?>?>(null) }
    var banMsg by remember(subject) { mutableStateOf("") }
    var draft by remember(saved) { mutableStateOf(carry?.first ?: saved) }
    // null = 长期；-1 = 保持原来的截止时间
    val hours0 = if (!migrating) -1 else if ((saved.level ?: Level.CHAT) > Level.Z) 24 else null
    var hours by remember(saved) { mutableStateOf<Int?>(if (carry != null) carry!!.second else hours0) }
    val lists = remember(saved) { Kind.values().associateWith { mutableStateOf((carry?.first ?: saved).lists.of(it).sorted().joinToString("，")) } }
    val owner = remember(tick) { CageAccess.deviceOwner(c) }
    val now = remember(tick) { CageAccess.clock(c) }
    val lv = draft.level ?: Level.CHAT
    var remaining by remember(subject, stored) { mutableStateOf<Long?>(null) }
    LaunchedEffect(subject, stored) {
        while (true) {
            val clock = CageAccess.clock(c)
            val deadline = listOfNotNull(stored.deadline?.takeIf { stored.boot == clock.boot },
                stored.temp?.takeIf { it.live(clock) }?.deadline).filter { it > clock.elapsed }.minOrNull()
            remaining = deadline?.minus(clock.elapsed)
            if (deadline == null) break
            kotlinx.coroutines.delay(15_000L)
        }
    }
    // 主块：现在生效的级别
    val live = CageAccess.effective(c, subject)
    SkinBlock {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            LevelIcon(if (stored.suspended) Level.CHAT else live, Skin.ON_BLOCK, 44)
            Column(Modifier.weight(1f)) {
                Text(if (stored.suspended) "已暂停" else CageAccess.label(live).substringAfter("· "), style = Type.title)
                val time = when {
                    stored.suspended -> "全部操作已拒绝"
                    migrating -> "沿用旧权限：" + CageAccess.summary(c, subject)
                    Cage.expired(stored, now) -> "原级别已到期"
                    stored.deadline != null -> "剩余 " + CageAccess.left(stored.deadline - now.elapsed) + "，之后降为 " + CageAccess.label(stored.fallback)
                    else -> "长期有效"
                }
                Text(time, style = small, color = Color(Skin.ON_BLOCK_MUTED))
                Ability.changes(saved).takeIf { it.isNotEmpty() && live != Level.CHAT }?.let { Text("已调整 · " + it.joinToString("；"), style = small, color = Color(Skin.ON_BLOCK_MUTED)) }
            }
        }
        remaining?.takeIf { it <= 300_000L }?.let {
            Text("当前级别或临时范围将在约 ${(it + 59_999L) / 60_000L} 分钟后到期，后续操作将重新判断。", style = small)
        }
        if (migrating) Text("下方已换算为新级别，点击「保存」后生效。", style = small)
    }

    SkinSection("信任级别") { SkinCard {
        val levels = listOf(Level.CHAT to "仅支持对话和运行隔离代码，无法访问手机和网络", Level.Z to "计算、隔离代码、资料查询直接执行，其余操作需确认",
            Level.G to "名单内的应用、文件夹、网站、仓库直接使用，名单外需确认", Level.T to "除删除及特别授予的项目外，均直接执行",
            Level.DPM to if (owner) "本机为专用设备" else "需先将本机设为专用设备，设置入口位于「高级权限」页底部")
        for ((n, item) in levels.withIndex()) {
            val (l, desc) = item
            val enabled = l != Level.DPM || owner; val on = draft.level == l
            if (n > 0) SkinLine()
            Row(Modifier.fillMaxWidth().background(if (on) Color(skin.selected) else Color.Transparent).selectable(on, enabled, Role.RadioButton) {
                if (draft.level != l) {
                    val same = !migrating && l == stored.level
                    hours = if (same) -1 else if (l > Level.Z) 24 else null
                    // 单独放宽过的不带到另一个级别，收紧的保留
                    draft = draft.copy(level = l, modes = draft.modesAt(l), boot = if (same) stored.boot else -1, deadline = if (same) stored.deadline else null,
                        fallback = if (l == Level.CHAT) Level.CHAT else if (draft.fallback < l && draft.fallback != Level.CHAT) draft.fallback else if (l > Level.Z) Level.Z else Level.CHAT)
                }
            }.heightIn(min = 66.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                LevelIcon(l, if (enabled) skin.primary else skin.muted)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(CageAccess.label(l), style = Type.bodyStrong, color = if (enabled) Color(skin.ink) else dim)
                    Text(desc, style = small, color = if (on) Color(skin.mutedOnSelected) else dim)
                }
                if (on) Text("✓", style = Type.strong, color = Color(skin.primary))
            }
        }
    } }
    if (lv > Level.Z) {
        SkinSection("时限") {
            SkinChips((if (!migrating && lv == stored.level) listOf<Pair<Int?, String>>(-1 to "不变") else emptyList()) +
                listOf<Pair<Int?, String>>(1 to "1 小时", 8 to "8 小时", 24 to "24 小时", 168 to "7 天", null to "长期"), hours) { hours = it }
        }
        if (hours != null) SkinSection("到期后降为", "手机重启后，限时级别视为已到期。") {
            SkinChips(Level.values().filter { it < lv && it != Level.DPM }.map { it to CageAccess.label(it) }, draft.fallback) { draft = draft.copy(fallback = it) }
        }
    }
    if (lv == Level.G || draft.fallback == Level.G && lv > Level.G) SkinSection("名单", "名单内的内容不再询问。文件夹、仓库、网站可填写多项，以逗号分隔。") {
        val apps = draft.lists.apps.sortedBy { CageRuntime.appName(c, it) }
        if (apps.isNotEmpty()) SkinCard {
            apps.forEachIndexed { n, a -> SkinItem(CageRuntime.appName(c, a), "应用", "移除", n == 0) { draft = draft.copy(lists = draft.lists.copy(apps = draft.lists.apps - a)) } }
        }
        AppPicker("添加应用（输入名称搜索）") { draft = draft.copy(lists = draft.lists.copy(apps = draft.lists.apps + it)) }
        for ((k, hint) in listOf(Kind.FOLDER to "文件夹，如 Download/FDS", Kind.REPO to "仓库，如 所有者/仓库名", Kind.SITE to "可提交内容的网站，如 example.com")) {
            val text = lists.getValue(k)
            OutlinedTextField(text.value, { v ->
                text.value = v
                draft = draft.copy(lists = draft.lists.with(k, splitItems(v).mapNotNull { CageTarget.normal(k, it) }.toSet()))
            }, label = { Text(hint) }, modifier = Modifier.fillMaxWidth())
            val bad = splitItems(text.value).filter { CageTarget.normal(k, it) == null }
            if (bad.isNotEmpty()) Text("格式错误，不会保存：" + bad.joinToString("、"), style = small, color = Color(skin.blocked))
        }
    }

    if (lv != Level.CHAT) {
        AbilitySection(draft) { draft = it }
        SkinSection("禁令", "仅对该智能体生效，优先于所有级别，AI 不能申请解除。" + (remember { CageAccess.commonCount(c) } ?: 0).let { if (it > 0) "另有 $it 项全局禁令同时生效。" else "" }) {
            var adding by remember { mutableStateOf(false) }
            SkinCard {
                draft.bans.sortedBy { CageAccess.banLabel(it) }.forEachIndexed { n, b ->
                    val app = b.kind == Kind.APP
                    SkinItem(if (app) CageRuntime.appName(c, b.value) else CageAccess.banLabel(b), if (app) CageAccess.scopeLabel(b.scope) else "", "移除", n == 0) {
                        // 只解除这一条，页面上其他没保存的改动不会一起生效
                        val keep = draft.copy(bans = draft.bans - b) to hours
                        CageAccess.saveFromUser(c, subject, title, saved.copy(bans = saved.bans - b), if (migrating && (saved.level ?: Level.CHAT) > Level.Z) 24 * 3600_000L else null, !migrating) {
                            banMsg = if (it == "已保存") "已解除：" + CageAccess.banName(c, b) else it
                            if (it == "已保存") { carry = keep; tick++ }
                        }
                    }
                }
                if (draft.bans.isNotEmpty()) SkinLine()
                SkinText("添加禁令") { adding = true }
            }
            if (banMsg.isNotEmpty()) Text(banMsg, style = small, color = Color(skin.ink), modifier = Modifier.padding(top = 8.dp))
            if (adding) BanPage({ adding = false }) { new ->
                val keep = draft.copy(bans = draft.bans + new) to hours
                val ok = CageAccess.addBans(c, subject, new)
                banMsg = if (ok) "已生效，禁止：" + new.map { CageAccess.banName(c, it) }.sorted().joinToString("、") else "未保存，请重新打开本页后重试。"
                if (ok) { carry = keep; tick++ }
                adding = false
            }
        }

        SkinSection("联网与通知") {
            SkinCard {
                SkinSwitch("联网", "关闭后直接拒绝，AI 不能申请重新开启", draft.network, true) { draft = draft.copy(network = it) }
                SkinSwitch("读取通知", "云端智能体仅能获知通知数量；如需读取内容，还需开启下一项", draft.readNotifications) { draft = draft.copy(readNotifications = it) }
                val provider = remember(tick) { CageAccess.currentProvider(c, subject) }
                if (provider != null) SkinSwitch("将通知内容提供给云端服务商", CageAccess.providerLabel(provider) + "。更换服务商后需重新授予", provider in draft.e3Providers) {
                    draft = draft.copy(e3Providers = if (it) draft.e3Providers + provider else draft.e3Providers - provider)
                }
                for (p in (draft.e3Providers - setOfNotNull(provider)).sorted()) SkinItem("已授予其他服务商：" + CageAccess.providerLabel(p), "", "移除") { draft = draft.copy(e3Providers = draft.e3Providers - p) }
            }
        }

        SkinSection("特别授予") {
            val accounts = remember(tick) { AiAccounts.all(c.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)) }
            SkinCard {
                SkinSwitch("使用 AI 自有账号发送消息", if (lv == Level.T || lv == Level.DPM) "还需在下方选择账号" else "仅在 T 级生效", draft.e3, true) { draft = draft.copy(e3 = it) }
                for (a in accounts) SkinSwitch("使用账号：" + a.title, "登记为 AI 自有的账号", ("social" to a.id) in draft.e4) {
                    draft = draft.copy(e4 = if (it) draft.e4 + ("social" to a.id) else draft.e4 - ("social" to a.id))
                }
                for (a in draft.e4.filter { x -> accounts.none { it.id == x.second } }.sortedBy { it.second }) SkinItem("已失效的账号授权：${a.second}", "", "移除") { draft = draft.copy(e4 = draft.e4 - a) }
            }
            if (accounts.isEmpty()) Text("未登记 AI 自有账号。", style = small, color = dim, modifier = Modifier.padding(top = 6.dp))
        }

        draft.temp?.takeIf { it.live(now) }?.let { t ->
            SkinSection("临时范围", "剩余 " + CageAccess.left(t.deadline - now.elapsed)) { SkinCard {
                SkinItem(Kind.values().filter { t.lists.of(it).isNotEmpty() }.joinToString("\n") { it.label + "：" + t.lists.of(it).sorted().joinToString("、") }, "", "收回", true) { draft = draft.copy(temp = null) }
            } }
        }
        Spacer(Modifier.height(20.dp))
        var pauseMsg by remember(subject) { mutableStateOf("") }
        SkinCard { SkinSwitch("暂停该智能体", "开启后立即拒绝全部操作，无需保存。其他设置保留", draft.suspended, true) { on ->
            // 只改这一项，页面上其他没保存的改动不会一起生效
            val keep = draft.copy(suspended = on) to hours
            CageAccess.saveFromUser(c, subject, title, saved.copy(suspended = on), if (migrating && (saved.level ?: Level.CHAT) > Level.Z) 24 * 3600_000L else null, !migrating) {
                pauseMsg = if (it != "已保存") it else if (on) "已暂停" else "已恢复"
                if (it == "已保存") { carry = keep; tick++ }
            }
        } }
        if (pauseMsg.isNotEmpty()) Text(pauseMsg, style = small, color = Color(skin.ink), modifier = Modifier.padding(top = 8.dp))
    }

    val changed = migrating || draft != saved || hours != -1 && lv > Level.Z
    SideEffect {
        edit.changed = changed; edit.touched = draft != saved || hours != hours0 && lv > Level.Z
        edit.save = {
            val h = hours
            CageAccess.saveFromUser(c, subject, title, draft, h?.takeIf { it > 0 }?.let { it * 3600_000L }, h == -1) { edit.msg = it; if (it == "已保存") { carry = null; banMsg = "" }; tick++ }
        }
    }
}

/** 按名字找已安装的应用，点一下选中。不要求用户知道包名。 */
@Composable
internal fun AppPicker(label: String, onPick: (String) -> Unit) {
    val c = LocalContext.current
    var q by remember { mutableStateOf("") }
    val apps = remember { launcherApps(c) }
    OutlinedTextField(q, { q = it }, singleLine = true, label = { Text(label) }, modifier = Modifier.fillMaxWidth())
    if (q.isNotBlank()) for ((pkg, name) in apps.filter { it.second.contains(q.trim(), true) || it.first.contains(q.trim(), true) }.take(6))
        SkinText(name) { onPick(pkg); q = "" }
}

/** 桌面上看得到的应用：包名 to 名字，按中文习惯排序。 */
internal fun launcherApps(c: android.content.Context): List<Pair<String, String>> = try {
    val main = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
    val order = java.text.Collator.getInstance(java.util.Locale.CHINA)
    c.packageManager.queryIntentActivities(main, 0).map { it.activityInfo.packageName to it.loadLabel(c.packageManager).toString() }
        .distinctBy { it.first }.sortedWith { a, b -> order.compare(a.second, b.second) }
} catch (_: Exception) { emptyList() }

internal fun splitItems(s: String) = s.split(',', '，', '\n', '、').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
