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
    fun taken(a: AiAccounts.Account) = all.any { it.role != role && it.account == a.id && it.created == a.created }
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
        val mode = if (draft.reply == DutyReply.REPLY) "允许 AI 直接回复，仍须遵守账号权限和每日额度。" else "不发送消息。"
        val state = if (draft.enabled) "启用" else "保留暂停"
        val detail = "「$owner」 · ${a.title}\n每天约 ${draft.clock()} · $state\n${draft.scopeText()} · ${draft.reply.label}" +
            (if (draft.note.isBlank()) "" else "\n${draft.note}") +
            "\n执行时可能占用已解锁的手机，读取的内容会交给该智能体的模型处理。$mode"
        waiting = true
        SensitiveConfirm.request(c, "确认账号与任务", detail,
            action = { SocialDuties.save(c, draft.copy(nick = a.nick), original) ?: "任务已保存" },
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
            text = { Text("${account(del)?.title ?: "原账号"} · ${del.clock()}\n${del.scopeText()}\n仅删除此时段，保留账号档案。") },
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
        var picking by remember { mutableStateOf(false) }
        if (picking) DisposableEffect(c) {
            val picker = TimePickerDialog(c, { _, h, m -> d = d.copy(hour = h, minute = m) }, d.hour, d.minute, true)
            picker.setOnDismissListener { picking = false }
            picker.show()
            onDispose { picker.dismiss() }
        }
        fun cancel() { if (!waiting) { seed = null; refresh() } }
        val valid = a != null && !taken(a) && d.kinds.isNotEmpty() && (d.reply != DutyReply.REPLY || a.canComment)
        AlertDialog(properties = TypedDialog, onDismissRequest = { cancel() },
            title = { Column {
                Text(if (original == null) "为 $owner 添加任务" else "编辑 $owner 的任务")
                if (message.isNotBlank()) DutyHint(message, true)
            } },
            text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("AI 的独立账号", style = MaterialTheme.typography.titleSmall)
                for (item in accounts) {
                    val used = taken(item)
                    Row(Modifier.fillMaxWidth().clickable(enabled = !used) {
                        if (item != a) d = d.copy(account = item.id, created = item.created, nick = item.nick, reply = DutyReply.SUMMARY)
                    }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = item == a, onClick = null, enabled = !used)
                        Text(item.title + if (used) " · 已分配给其他智能体" else "", Modifier.padding(start = 10.dp))
                    }
                }
                if (a == null) DutyHint("请选择已登记的 AI 账号")
                TextButton(onClick = { retained = d; manage = true }) { Text("管理社交账号") }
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
                    val allow = r != DutyReply.REPLY || a?.canComment == true
                    Row(Modifier.fillMaxWidth().clickable(enabled = allow) { d = d.copy(reply = r) }.heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = d.reply == r, onClick = null, enabled = allow)
                        Text(r.label, Modifier.padding(start = 10.dp))
                    }
                }
                if (a != null && !a.canComment) DutyHint("账号未允许评论和回复")
                if (d.reply == DutyReply.REPLY) DutyHint("只在主页能核实昵称、回复入口明确且权限允许时尝试发送。平台可能需要你确认。")
                OutlinedTextField(d.note, { d = d.copy(note = it.take(140)) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("补充要求（选填）") }, placeholder = { Text("例如，只处理与最新视频有关的问题") }, maxLines = 4)
                if (valid) SocialDuties.warning(c, d)?.let { DutyHint(it, true) }
                DutyHint("任务会使用已解锁的手机界面，内容交给该 AI 的模型处理。锁屏或忙碌时约 10 分钟后再试，最长等 3 小时，当天有效。")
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
                DutyHint("每个独立账号只分配给一个智能体。默认仅汇总，不发送消息。个人 QQ 后台收发尚未接通。")
            }
            if (available.isEmpty()) DutyHint(if (accounts.isEmpty()) "请先登记 AI 的独立账号" else "现有账号均已分配给其他智能体")
            TextButton(onClick = { manage = true }) { Text("管理社交账号") }
            for (t in mine) {
                val a = account(t)
                HorizontalDivider()
                Text("每天 ${t.clock()} · " + if (t.enabled) "已启用" else "已暂停",
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Text(a?.title ?: "账号已变更，请重新选择")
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
            val a = available.singleOrNull()
            message = ""
            seed = Duty("", role, a?.id.orEmpty(), a?.created ?: 0L, 9, 0,
                setOf(DutyKind.MESSAGES), DutyReply.SUMMARY, "", true, nick = a?.nick.orEmpty())
        }, enabled = !waiting && available.isNotEmpty()) { Text("添加任务") } },
        dismissButton = { TextButton(enabled = !waiting, onClick = onClose) { Text("完成") } })
}
