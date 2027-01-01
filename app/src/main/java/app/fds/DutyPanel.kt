package app.fds

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.update.SensitiveConfirm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun Duty.clock() = String.format(Locale.US, "%02d:%02d", hour, minute)
private fun Duty.scopeText() = DutyKind.values().filter { it in kinds }.joinToString("、") { it.label }
private fun dutyStamp(ms: Long) = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(ms))
private fun DutyAccount.displayName(nickname: String) =
    listOf(if (personal) "我的账号" else "AI 独立账号", if (twin) "$label（分身）" else label, nickname.trim())
        .filter { it.isNotBlank() }.joinToString(" · ")

@Composable
private fun DutyHint(text: String, warn: Boolean = false) {
    Text(text, style = MaterialTheme.typography.bodySmall,
        color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun DutyPanel(role: String, onClose: () -> Unit) {
    val c = LocalContext.current
    val owner = remember(role) { Characters.nameOf(c, role) }
    var revision by remember(role) { mutableStateOf(0) }
    val accounts = remember(role, revision) { SocialDuties.accounts(c) }
    val all = remember(role, revision) { SocialDuties.list(c) }
    val mine = all.filter { it.role == role }.sortedBy { it.hour * 60 + it.minute }
    fun account(t: Duty) = accounts.singleOrNull { it.id == t.account && it.created == t.created }
    fun taken(a: DutyAccount) = all.any { it.role != role && it.account == a.id && it.created == a.created }
    val available = accounts.filterNot { taken(it) }
    var manage by remember(role) { mutableStateOf(false) }
    var seed by remember(role) { mutableStateOf<Duty?>(null) }
    var retained by remember(seed) { mutableStateOf<Duty?>(null) }
    var deleting by remember(role) { mutableStateOf<Duty?>(null) }
    var message by remember(role) { mutableStateOf("") }
    var waiting by remember(role) { mutableStateOf(false) }
    fun refresh(result: String = "") { revision++; message = result }
    fun verify(draft: Duty, original: Duty?) {
        val a = account(draft) ?: return refresh("账号已变更，请重新选择")
        if (waiting) return
        val nick = if (a.personal) draft.nick.trim() else a.nick
        if (nick.isBlank()) return refresh("请先填写账号主页昵称")
        if (draft.reply == DutyReply.REPLY && (a.personal || !a.canComment))
            return refresh("此账号仅可汇总或拟回复，请编辑任务")
        val mode = if (draft.reply == DutyReply.REPLY) "允许 AI 直接回复，仍须遵守账号权限和每日额度。" else "不发送消息。"
        val state = if (draft.enabled) "启用" else "保留暂停"
        val detail = "「$owner」 · ${a.displayName(nick)}\n每天约 ${draft.clock()} · $state\n${draft.scopeText()} · ${draft.reply.label}" +
            (if (draft.note.isBlank()) "" else "\n${draft.note}") +
            "\n在后台屏幕上执行，不占用您的屏幕。所读内容可能发给该 AI 使用的模型。$mode"
        waiting = true
        SensitiveConfirm.request(c, "确认账号与任务", detail,
            action = { SocialDuties.save(c, draft.copy(nick = nick), original) ?: "任务已保存" },
            onResult = { result ->
                waiting = false
                if (result == "任务已保存") seed = null
                refresh(result)
            })
    }

    if (manage) {
        fun back() { manage = false; refresh() }
        AlertDialog(onDismissRequest = { back() },
            text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { OwnAccountsPanel() } },
            confirmButton = { TextButton(onClick = { back() }) { Text("返回任务") } })
        return
    }

    val del = deleting
    if (del != null) {
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除每日任务？") },
            text = { Text("${account(del)?.displayName(del.nick) ?: "原账号"} · ${del.clock()}\n${del.scopeText()}\n仅删除此时段。") },
            confirmButton = { TextButton(onClick = {
                deleting = null
                refresh(SocialDuties.remove(c, del) ?: "任务已删除")
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
        return
    }

    val initial = seed
    if (initial != null) {
        val original = initial.takeIf { it.id.isNotEmpty() }
        var d by remember(initial) { mutableStateOf(retained ?: initial) }
        val a = account(d)
        var choosing by remember(initial) { mutableStateOf(a == null) }
        var picking by remember { mutableStateOf(false) }
        if (picking) DisposableEffect(c) {
            val picker = TimePickerDialog(c, { _, h, m -> d = d.copy(hour = h, minute = m) }, d.hour, d.minute, true)
            picker.setOnDismissListener { picking = false }
            picker.show()
            onDispose { picker.dismiss() }
        }
        fun cancel() { if (!waiting) { seed = null; refresh() } }
        val nick = if (a?.personal == true) d.nick.trim() else a?.nick.orEmpty()
        val valid = a != null && nick.isNotBlank() && !taken(a) && d.kinds.isNotEmpty() &&
            (d.reply != DutyReply.REPLY || (!a.personal && a.canComment))
        AlertDialog(properties = TypedDialog, onDismissRequest = { cancel() },
            title = { Column {
                Text(if (original == null) "为 $owner 添加任务" else "编辑 $owner 的任务")
                if (message.isNotBlank()) DutyHint(message, true)
            } },
            text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (a != null) OutlinedButton(onClick = { choosing = !choosing }, modifier = Modifier.fillMaxWidth()) {
                    Text(a.displayName(if (a.personal) "" else a.nick) + if (choosing) "  ·  收起" else "  ·  更换")
                }
                if (choosing || a == null) {
                    for (personal in listOf(true, false)) {
                        val rows = accounts.filter { it.personal == personal }
                        if (rows.isEmpty()) continue
                        Text(if (personal) "我的账号 · 仅汇总或拟回复" else "AI 独立账号", style = MaterialTheme.typography.titleSmall)
                        for (item in rows) {
                            val used = taken(item)
                            Row(Modifier.fillMaxWidth().clickable(enabled = !used) {
                                if (item != a) d = d.copy(account = item.id, created = item.created,
                                    nick = if (personal) "" else item.nick, reply = DutyReply.SUMMARY)
                                choosing = false
                            }.heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = item == a, onClick = null, enabled = !used)
                                Text((if (personal) item.label else item.title) +
                                    if (used) " · 已分配给其他智能体" else "", Modifier.padding(start = 10.dp))
                            }
                        }
                    }
                }
                when {
                    a == null -> DutyHint("请选择已登录的应用和账号")
                    a.personal -> OutlinedTextField(d.nick, { d = d.copy(nick = it.take(60)) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("我的主页昵称（必填）") },
                        supportingText = { Text("请与应用主页显示的昵称保持一致，无法核对时跳过。") })
                    a.nick.isBlank() -> DutyHint("请在「管理 AI 账号」中填写主页昵称", true)
                }
                TextButton(onClick = { retained = d; manage = true }) { Text("管理 AI 账号") }
                HorizontalDivider()
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("每天约 ${d.clock()}  ·  更改时间")
                }
                DutyHint("按手机当地时间执行。需要多个时段时，可为同一账号再添加任务。")
                Text("查看内容 · 可多选", style = MaterialTheme.typography.titleSmall)
                for (k in DutyKind.values()) {
                    val checked = k in d.kinds
                    Row(Modifier.fillMaxWidth().clickable {
                        d = d.copy(kinds = if (checked) d.kinds - k else d.kinds + k)
                    }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, null)
                        Text(k.label, Modifier.padding(start = 10.dp))
                    }
                }
                HorizontalDivider()
                Text("处理方式", style = MaterialTheme.typography.titleSmall)
                for (r in DutyReply.values()) {
                    val allow = r != DutyReply.REPLY || (a != null && !a.personal && a.canComment)
                    Row(Modifier.fillMaxWidth().clickable(enabled = allow) { d = d.copy(reply = r) }.heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = d.reply == r, onClick = null, enabled = allow)
                        Text(r.label, Modifier.padding(start = 10.dp))
                    }
                }
                if (a?.personal == true) DutyHint("个人账号的回复由你发送。AI 可汇总或在对话中写好草稿。")
                else if (a != null && !a.canComment) DutyHint("账号未允许评论和回复")
                if (d.reply == DutyReply.REPLY) DutyHint("只在主页能核实昵称、回复入口明确且权限允许时尝试发送。平台可能需要你确认。")
                OutlinedTextField(d.note, { d = d.copy(note = it.take(140)) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("补充要求（选填）") }, placeholder = { Text("例如，只处理与最新视频有关的问题") }, maxLines = 4)
                if (valid) {
                    val warning = remember(revision, a, d.reply) { SocialDuties.warning(c, d.copy(nick = nick)) }
                    warning?.let { DutyHint(it, true) }
                }
                DutyHint("任务在后台屏幕上执行，您可照常使用手机，内容可能发给所选模型。需要安卓 12 或以上版本，并启动 FDS 自带的高级权限服务。手机锁屏、智能体忙碌或您正在使用该应用时，约 10 分钟后再试，最长等 3 小时，当天有效。部分应用可能不支持在后台屏幕上打开。")
            } },
            confirmButton = { TextButton(enabled = valid && !waiting, onClick = { verify(d, original) }) {
                Text(if (d.enabled) "验证并启用" else "验证并保存")
            } },
            dismissButton = { TextButton(enabled = !waiting, onClick = { cancel() }) { Text("取消") } })
        return
    }

    AlertDialog(onDismissRequest = { if (!waiting) onClose() },
        title = { Column {
            Text("账号与任务")
            DutyHint("$owner · ${mine.count { it.enabled }} 项已启用")
            if (message.isNotEmpty()) DutyHint(message)
        } },
        text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mine.isEmpty()) {
                Text("安排每天查看消息、视频评论或私信")
                DutyHint("每个账号只分配给一个智能体。默认仅汇总，不发送消息。")
            }
            DutyHint("每日任务使用后台屏幕，可在通知中查看或停止。下方个人 QQ 收发独立运行，仅限本人授权的本机消息服务。")
            app.fds.qqarchive.PersonalEntry()
            if (available.isEmpty()) DutyHint(if (accounts.isEmpty()) "暂无可用的社交应用或 AI 账号" else "现有账号均已分配给其他智能体")
            TextButton(onClick = { manage = true }) { Text("管理 AI 账号") }
            for (t in mine) {
                val a = account(t)
                HorizontalDivider()
                Text("每天 ${t.clock()} · " + if (t.enabled) "已启用" else "已暂停",
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(a?.displayName(t.nick) ?: "账号已变更，请重新选择")
                DutyHint("${t.scopeText()} · ${t.reply.label}")
                if (t.note.isNotBlank()) DutyHint(t.note)
                if (t.enabled && t.next > 0) DutyHint("下次约 ${dutyStamp(t.next)}")
                if (t.last > 0 || t.status.isNotBlank()) DutyHint((if (t.last > 0) "上次 ${dutyStamp(t.last)}  " else "") + t.status)
                SocialDuties.warning(c, t)?.let { DutyHint(it, true) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !waiting, onClick = { message = ""; seed = t }) { Text("编辑") }
                    TextButton(enabled = !waiting && (t.enabled || a != null), onClick = {
                        if (t.enabled) refresh(SocialDuties.pause(c, t) ?: "任务已暂停")
                        else verify(t.copy(enabled = true), t)
                    }) { Text(if (t.enabled) "暂停" else "恢复") }
                    TextButton(enabled = !waiting, onClick = { deleting = t }) { Text("删除") }
                }
            }
        } },
        confirmButton = { TextButton(onClick = {
            val a = available.singleOrNull()?.takeUnless { it.personal }
            message = ""
            seed = Duty("", role, a?.id.orEmpty(), a?.created ?: 0L, 9, 0,
                setOf(DutyKind.MESSAGES), DutyReply.SUMMARY, "", true, nick = a?.nick.orEmpty())
        }, enabled = !waiting && available.isNotEmpty()) { Text("添加任务") } },
        dismissButton = { TextButton(enabled = !waiting, onClick = onClose) { Text("完成") } })
}
