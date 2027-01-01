package app.fds

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.fds.core.cage.Kind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 权限管理：本地智能体 / 外部智能体，每个主体一套权限。 */
@Composable
fun PrincipalsSection() {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    ProtectSelf()
    var tick by remember { mutableStateOf(0) }
    var open by remember { mutableStateOf<Principals.Principal?>(null) }
    var common by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(15000); tick++ } }
    val local = remember(tick) {
        runCatching { Characters.ids(prefs).map { Principals.Principal(Principals.localId(it), Characters.nameOf(c, it), false) } }
            .getOrDefault(emptyList())
    }
    val plugins = remember(tick) {
        runCatching { app.fds.plugin.Plugins.all(c).map { Principals.Principal(it.subject, it.manifest.title, false) } }.getOrDefault(emptyList())
    }
    val external = remember(tick) {
        runCatching { app.fds.relay.ExternalPairing.current.connections().map {
            Principals.Principal(Principals.externalId(it.id), it.name.ifBlank { "外部智能体" } + " #" + it.id.take(4), true)
        } }.getOrDefault(emptyList())
    }
    FdsCard {
        Text("按智能体分别设置信任级别、名单和禁令。全局禁令对所有智能体生效。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        @Composable fun Group(title: String, list: List<Principals.Principal>, empty: String) {
            Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                color = MaterialTheme.colorScheme.primary)
            if (list.isEmpty()) Text(empty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (p in list) Row(Modifier.fillMaxWidth().clickable { open = p }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text(remember(tick, p.id) { CageAccess.summary(c, p.id) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("  ›", color = MaterialTheme.colorScheme.primary)
            }
        }
        Row(Modifier.fillMaxWidth().clickable { common = true }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("BAN · 全局禁令", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(remember(tick) { CageAccess.commonCount(c)?.let { if (it == 0) "未添加" else "$it 项" } ?: "记录损坏，已全部停用" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("  ›", color = MaterialTheme.colorScheme.primary)
        }
        Group("本地智能体", local, "尚未创建智能体。")
        if (plugins.isNotEmpty()) Group("插件", plugins, "")
        Group("外部智能体", external, "未配对。请在「外部 AI 连接」中开启配对登录。")
        val phones = remember(tick) { app.fds.relay.link.Devices.controllers(c).map { Principals.Principal(Principals.deviceId(it.id), it.name, true) } }
        if (phones.isNotEmpty()) Group("我的设备", phones, "")
    }
    open?.let { p -> PrincipalPage(p) { open = null; tick++ } }
    if (common) SkinPage("全局禁令", { common = false; tick++ }) { CommonBans() }
}

/** ban 域：放进来的内容，任何智能体、任何级别都不能读取、修改或打开。 */
@Composable
internal fun CommonBans() = SkinTheme {
    val c = LocalContext.current; val skin = LocalSkin.current
    ProtectSelf()
    var tick by remember { mutableStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val bans = remember(tick) { CageAccess.commonBans(c) }
    val declined = remember(tick) { CageAccess.declinedHere(c) }
    var note by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        SkinBlock {
            Text(if (bans == null) "记录无法读取" else (bans.size + declined.count { it.second }).let { if (it == 0) "未添加" else "$it 项生效中" }, style = Type.title)
            Text("对所有智能体生效，包括外部 AI 和 DPM 级。AI 不能申请解除。", style = Type.small, color = Color(Skin.ON_BLOCK_MUTED))
        }
        SkinSection("由您添加", "禁止读取、修改或打开的对象，可为应用、文件夹、仓库、网站或某一类操作。添加后立即生效，解除需验证本人身份。") {
            if (bans == null) {
                Text("为避免遗漏限制，所有智能体的操作已停用。", style = Type.body, color = Color(skin.blocked), modifier = Modifier.padding(bottom = 10.dp))
                SkinButton("清空并重新添加", Modifier.fillMaxWidth()) { CageAccess.resetCommonBans(c) { msg = it; tick++ } }
            } else SkinCard {
                bans.sortedBy { CageAccess.banLabel(it) }.forEachIndexed { n, b ->
                    val app = b.kind == Kind.APP
                    SkinItem(if (app) CageRuntime.appName(c, b.value) else CageAccess.banLabel(b), if (app) CageAccess.scopeLabel(b.scope) else "", "解除", n == 0) {
                        CageAccess.removeCommonBan(c, b) { msg = if (it == "已解除") "已解除：" + CageAccess.banName(c, b) else it; tick++ }
                    }
                }
                if (bans.isNotEmpty()) SkinLine()
                SkinText("添加全局禁令") { adding = true; msg = "" }
            }
            if (msg.isNotEmpty()) Text(msg, style = Type.small, color = Color(skin.ink), modifier = Modifier.padding(top = 8.dp))
        }
        SkinSection("固定禁止", "FDS 内置，不能解除。") { SkinCard {
            listOf("支付与金融类应用", "密码与验证码", "FDS 自身的权限设置", "在您本人的社交账号中发送").forEachIndexed { n, t ->
                if (n > 0) SkinLine()
                Text(t, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), style = Type.body)
            }
        } }
        SkinSection("默认禁止", "以下应用的开发者已公开表示不接受 AI 操作。智能体不读取其屏幕，也不在其中点击或输入；打开应用、读取通知不受影响。如需使用，可手动解除。") {
            SkinCard {
                if (declined.isEmpty()) Text("本机未安装此类应用。", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), style = Type.body)
                declined.forEachIndexed { n, (pkg, on) ->
                    SkinItem(CageRuntime.appName(c, pkg), if (on) "" else "已解除", if (on) "解除" else "恢复", n == 0) {
                        if (on) CageAccess.liftDeclined(c, pkg) { note = if (it == "已解除") "已解除：" + CageRuntime.appName(c, pkg) else it; tick++ }
                        else { note = if (CageAccess.restoreDeclined(c, pkg)) "已恢复：" + CageRuntime.appName(c, pkg) else "未保存，请重新打开本页后重试。"; tick++ }
                    }
                }
            }
            if (note.isNotEmpty()) Text(note, style = Type.small, color = Color(skin.ink), modifier = Modifier.padding(top = 8.dp))
            Text("仅列出本机已安装的应用。名单依据 ${app.fds.core.cage.Declined.AS_OF}公布的拒绝清单整理，可能不完整。", style = Type.small, color = Color(skin.muted), modifier = Modifier.padding(top = 8.dp))
        }
        if (adding) BanPage({ adding = false }) { new ->
            msg = if (CageAccess.addCommonBans(c, new)) "已生效，禁止：" + new.map { CageAccess.banName(c, it) }.sorted().joinToString("、") else "未保存，请重新打开本页后重试。"
            adding = false; tick++
        }
    }
}

/** 某个智能体的权限，整页显示。对话页、智能体设置和权限管理打开的是同一页。 */
@Composable
internal fun PrincipalPage(p: Principals.Principal, onClose: () -> Unit) {
    val edit = remember(p.id) { CageEdit() }
    var leaving by remember { mutableStateOf(false) }
    // 级别点了会先打勾，要保存才生效：按钮一直在底部，没保存就离开先问一句
    SkinPage(p.name, { if (edit.touched) leaving = true else onClose() }, bottom = if (!edit.changed && edit.msg.isEmpty()) null else ({
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val s = LocalSkin.current; val saved = edit.msg == "已保存" && !edit.changed
            Text(if (saved) "已保存并生效" else if (edit.msg.isNotEmpty() && edit.msg != "已保存") edit.msg else "改动尚未生效", style = Type.small, color = Color(if (saved) s.running else s.ink))
            SkinButton("保存", Modifier.fillMaxWidth(), enabled = edit.changed) { edit.save() }
        }
    })) { PrincipalDetail(p, edit, onClose) }
    if (leaving) androidx.compose.material3.AlertDialog(onDismissRequest = { leaving = false }, title = { Text("改动尚未保存") }, text = { Text("离开后，对级别和范围的修改不会生效。") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { leaving = false; edit.save() }) { Text("保存") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { leaving = false; onClose() }) { Text("不保存") } })
}

@Composable
private fun PrincipalDetail(p: Principals.Principal, edit: CageEdit, onClose: () -> Unit) = SkinTheme {
    val c = LocalContext.current; val skin = LocalSkin.current
    ProtectSelf()
    val confirm = rememberConfirm()

    Column(Modifier.fillMaxWidth()) {
        CageSection(p.id, p.name, edit)

        if (p.external) {
            val conn = remember(p.id) { runCatching { app.fds.relay.ExternalPairing.current.connections()
                .firstOrNull { Principals.externalId(it.id) == p.id } }.getOrNull() }
            val df = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
            SkinSection("连接", if (conn != null) "配对于 " + df.format(Date(conn.createdAt)) + "，最近活动 " + df.format(Date(conn.lastUsed)) else "") { SkinCard {
                SkinText("撤销配对", skin.blocked) { confirm.ask("撤销「${p.name}」的配对？", "连接将立即断开，权限同时收回。再次使用需重新配对。") {
                    if (p.id.startsWith("device:")) Thread { runCatching { app.fds.relay.link.Devices.revoke(c, p.id.removePrefix("device:")) } }.start()
                    else { runCatching { app.fds.relay.ExternalPairing.current.revoke(p.id.removePrefix("ext:")) }; Principals.remove(c, p.id) }
                    onClose()
                } }
            } }
        }

        Text("所有级别均不提供：支付、密码与验证码、金融类应用、修改 FDS 自身权限、在您本人的社交账号中发送。删除操作始终逐次确认。",
            style = Type.small, color = Color(skin.muted), modifier = Modifier.padding(top = 20.dp))
    }
}
