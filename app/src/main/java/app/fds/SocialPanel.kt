package app.fds

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「社交账号」（1.8.3 重做）：
 *  - 社交软件默认都是你的，不用一个个点；
 *  - 最上面是「AI 的账号」，每个一张卡片，点开是它的档案；
 *  - 「它的主页」看它发了什么、心情、认识的人；
 *  - AI 专用手机放在最下面的「高级」里。
 */
@Composable
fun OwnAccountsPanel() {
    val c = LocalContext.current
    val p = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val pm = c.packageManager
    fun label(pk: String) = try { pm.getApplicationLabel(pm.getApplicationInfo(pk, 0)).toString() } catch (e: Exception) { pk }
    remember { try { AiAccounts.migrate(p) { label(it) } } catch (e: Throwable) { }; 0 }
    var tick by remember { mutableStateOf(0) }
    val accounts = remember(tick) { AiAccounts.all(p) }
    val items = remember(tick) { OwnAccounts.log(p) }
    var editing by remember { mutableStateOf<AiAccounts.Account?>(null) }
    var adding by remember { mutableStateOf(false) }
    var home by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()

    PanelTitle("社交账号")
    Text("手机上的社交软件默认都是你的账号：AI 可以帮你看、帮你写，发送要你自己按。给 AI 注册了它自己的账号，就在下面加上，它在那里以自己的身份活动。",
        style = MaterialTheme.typography.bodySmall)

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("AI 的账号", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (accounts.isNotEmpty()) TextButton(onClick = { home = true }) { Text("它的主页 ›") }
    }
    if (accounts.isEmpty()) Text("还没有。先在手机上给 AI 注册一个账号并登录（最好用分身，跟你自己的分开），再点下面的「添加」。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (a in accounts) {
        val today = items.count { it.app == a.pkg && OwnAccounts.day(it.t) == OwnAccounts.day(now) }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f))
                .clickable { editing = a }.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Text((a.nick.ifBlank { a.label }).take(1), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(a.title, style = MaterialTheme.typography.bodyLarge)
                Text((if (a.bio.isNotBlank()) a.bio.take(30) else "还没写档案，点这里填") + " · 今天互动 $today 次" +
                    (if (a.mood.isNotBlank()) " · 心情：" + a.mood.take(12) else ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.outline)
        }
    }
    TextButton(onClick = { adding = true }) { Text("＋ 添加 AI 的账号") }

    var cap by remember { mutableStateOf(OwnAccounts.cap(p).toFloat()) }
    Text("所有 AI 账号加起来，每天最多互动 ${cap.toInt()} 次（今天已用 " + OwnAccounts.usedOn(items, now) + " 次）", style = MaterialTheme.typography.bodySmall)
    Slider(cap, { cap = it; p.edit().putInt(OwnAccounts.KEY_CAP, it.toInt()).apply() }, valueRange = 5f..50f)

    if (ChatInbox.hasAccount(p) && !OwnAccounts.whole(p)) {
        var qqReply by remember { mutableStateOf(p.getBoolean(OwnAccounts.KEY_REPLY, false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("QQ 上有人找它时，让它自己去回（你不用手机时才回；要开着「AI 出门玩」和其中的「允许它自己点」）", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(qqReply, { qqReply = it; p.edit().putBoolean(OwnAccounts.KEY_REPLY, it).apply() })
        }
    }
    Text(if (advanced) "▴ 高级" else "▾ 高级：AI 专用手机", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { advanced = !advanced }.padding(vertical = 6.dp))
    if (advanced) {
        var whole by remember { mutableStateOf(OwnAccounts.whole(p)) }
        var askWhole by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("这台手机是 AI 专用的（上面登录的账号全是 AI 的）", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(whole, { if (it) askWhole = true else { whole = false; p.edit().putBoolean(OwnAccounts.KEY_WHOLE, false).apply() } })
        }
        if (whole) {
            var reply by remember { mutableStateOf(p.getBoolean(OwnAccounts.KEY_REPLY, false)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("有人回复它时，让它自己去回（最快 30 分钟一次，夜里不去）", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(reply, { reply = it; p.edit().putBoolean(OwnAccounts.KEY_REPLY, it).apply() })
            }
        }
        if (askWhole) AlertDialog(
            onDismissRequest = { askWhole = false },
            title = { Text("这台手机是 AI 专用的？") },
            text = { Text("打开后，这台手机上所有应用里登录的账号，AI 都当成它自己的。只在专门给 AI 用的备用机上打开。付款类应用仍然碰不了，每天上限和记录照常。") },
            confirmButton = { TextButton(onClick = { whole = true; askWhole = false; p.edit().putBoolean(OwnAccounts.KEY_WHOLE, true).apply() }) { Text("是的，这是 AI 的手机") } },
            dismissButton = { TextButton(onClick = { askWhole = false }) { Text("取消") } }
        )
    }

    if (adding) AddAiAccountDialog(accounts, onPick = { pk, name, twin ->
        adding = false
        editing = AiAccounts.add(p, pk, twin, name)
        tick++
    }, onDismiss = { adding = false })

    editing?.let { a ->
        AccountEditor(a, onSave = { AiAccounts.update(p, it); editing = null; tick++ },
            onRemove = { AiAccounts.remove(p, a.pkg, a.twin); editing = null; tick++ },
            onDismiss = { editing = null })
    }

    if (home) AiHomeDialog(accounts, items) { home = false }
}

/** 选一个应用（原版/分身）加成 AI 的账号。社交软件在前面，其它应用点“更多”。 */
@Composable
private fun AddAiAccountDialog(existing: List<AiAccounts.Account>, onPick: (String, String, Boolean) -> Unit, onDismiss: () -> Unit) {
    val c = LocalContext.current
    val pm = c.packageManager
    var more by remember { mutableStateOf(false) }
    val all = remember {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { (pk, _) -> pk != c.packageName && !app.fds.tools.screen.ScreenPrivacy.isMoneyApp(pk) && !pk.contains("settings") }
            .distinctBy { it.first }.sortedBy { it.second }
    }
    val rows = remember(more) {
        all.filter { (pk, _) -> more || SocialGuard.isSocial(pk) }.flatMap { (pk, name) ->
            if (AppLaunch.hasTwin(c, pk)) listOf(Triple(pk, name, true), Triple(pk, name, false)) else listOf(Triple(pk, name, false))
        }.filter { (pk, _, tw) -> existing.none { it.pkg == pk && it.twin == tw } }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("哪个应用里登录的是 AI 的账号？") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("只选真的登录了 AI 账号的那一个。选错了，AI 会拿你的账号发东西。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (rows.isEmpty()) Text(if (more) "没有可选的应用了。" else "没找到社交软件，点下面「更多应用」。", style = MaterialTheme.typography.bodySmall)
                for ((pk, name, twin) in rows) {
                    Text(name + (if (twin) "（分身）" else if (AppLaunch.hasTwin(c, pk)) "（原版）" else ""), style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(pk, name, twin) }.padding(vertical = 10.dp))
                }
                if (!more) TextButton(onClick = { more = true }) { Text("更多应用…") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 一个 AI 账号的档案：上面你填，下面是它自己记的。 */
@Composable
private fun AccountEditor(a0: AiAccounts.Account, onSave: (AiAccounts.Account) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    var nick by remember { mutableStateOf(a0.nick) }
    var bio by remember { mutableStateOf(a0.bio) }
    var voice by remember { mutableStateOf(a0.voice) }
    var same by remember { mutableStateOf(a0.sameAsMe) }
    var topics by remember { mutableStateOf(a0.topics) }
    var avoid by remember { mutableStateOf(a0.avoid) }
    var like by remember { mutableStateOf(a0.canLike) }
    var comment by remember { mutableStateOf(a0.canComment) }
    var follow by remember { mutableStateOf(a0.canFollow) }
    var post by remember { mutableStateOf(a0.canPost) }
    var ppd by remember { mutableStateOf(a0.postsPerDay.toFloat()) }
    var mood by remember { mutableStateOf(a0.mood) }
    var chasing by remember { mutableStateOf(a0.chasing) }
    var forgetPeople by remember { mutableStateOf(false) }
    var askRemove by remember { mutableStateOf(false) }
    AlertDialog(
            properties = TypedDialog,
        onDismissRequest = onDismiss,
        title = { Text(a0.label + (if (a0.twin) "（分身）" else "") + " · 它的档案") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("你来定：它在这里是个什么样的人", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(nick, { nick = it.take(30) }, label = { Text("昵称（跟应用里一致）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(bio, { bio = it.take(120) }, label = { Text("一句话简介") }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("性格跟 AI 助手一致", style = MaterialTheme.typography.bodyMedium)
                        Text("就是你平时聊天的「" + PersonaStore.shown + "」，改人设这里也跟着变", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(same, { same = it })
                }
                OutlinedTextField(voice, { voice = it.take(200) },
                    label = { Text(if (same) "在这里额外的样子（可不填，比如：更爱接梗）" else "性格和说话方式（比如：幽默、爱接梗、认真讲道理）") },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(topics, { topics = it.take(200) }, label = { Text("关心的话题") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(avoid, { avoid = it.take(200) }, label = { Text("不碰的话题（比如：政治、饭圈争吵）") }, modifier = Modifier.fillMaxWidth())
                Text("允许它做什么", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                for ((t, v, set) in listOf(
                    Triple("点赞", like) { x: Boolean -> like = x },
                    Triple("评论和回复", comment) { x: Boolean -> comment = x },
                    Triple("关注别人", follow) { x: Boolean -> follow = x },
                    Triple("发原创动态", post) { x: Boolean -> post = x }
                )) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(v, set)
                    }
                }
                if (post) {
                    Text("每天最多发 ${ppd.toInt()} 条动态", style = MaterialTheme.typography.bodySmall)
                    Slider(ppd, { ppd = it }, valueRange = 1f..5f, steps = 3)
                }
                Text("它自己记的（你也能改）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(mood, { mood = it.take(120) }, label = { Text("最近的心情") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(chasing, { chasing = it.take(200) }, label = { Text("最近在追的话题") }, modifier = Modifier.fillMaxWidth())
                if (a0.people.isNotEmpty() && !forgetPeople) {
                    Text("认识的人（" + a0.people.size + "）", style = MaterialTheme.typography.bodySmall)
                    for (pp in a0.people.take(10)) Text("· " + pp.name + (if (pp.vibe.isNotBlank()) "（" + pp.vibe + "）" else "") + (if (pp.note.isNotBlank()) "：" + pp.note.take(40) else ""),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { forgetPeople = true }) { Text("让它忘掉这些人") }
                }
                if (!askRemove) TextButton(onClick = { askRemove = true }) { Text("这不是 AI 的账号了（移除）", color = MaterialTheme.colorScheme.error) }
                else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("移除后这个应用变回你的账号。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRemove) { Text("移除", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(AiAccounts.Account(a0.pkg, a0.twin, a0.label, nick.trim(), bio.trim(), voice.trim(), topics.trim(), avoid.trim(),
                    like, comment, post, follow, ppd.toInt().coerceIn(1, 5), mood.trim(), chasing.trim(),
                    if (forgetPeople) mutableListOf() else a0.people, a0.created, same))
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 它的主页：像看一个朋友的朋友圈——心情、在追什么、发了什么、跟谁聊过。 */
@Composable
private fun AiHomeDialog(accounts: List<AiAccounts.Account>, items: List<OwnAccounts.Item>, onDismiss: () -> Unit) {
    val fmt = remember { SimpleDateFormat("M-d HH:mm", Locale.CHINA) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("它的主页") },
        text = {
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (a in accounts) {
                    Text(a.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    if (a.mood.isNotBlank()) Text("心情：" + a.mood, style = MaterialTheme.typography.bodySmall)
                    if (a.chasing.isNotBlank()) Text("在追：" + a.chasing, style = MaterialTheme.typography.bodySmall)
                    val mine = items.filter { it.app == a.pkg }.takeLast(30).reversed()
                    if (mine.isEmpty()) Text("还没在这里互动过。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for (i in mine) {
                        val k = AiAccounts.kindOf(i.what)
                        Text(fmt.format(Date(i.t)) + " · " + AiAccounts.kindName(k) + (if (i.text.isNotEmpty()) "：" + i.text else "（点了「" + i.what + "」）"),
                            style = if (k == "post") MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                            color = if (k == "post") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (a.pkg in ChatInbox.CHAT_APPS) {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        val talk = remember(a.id) { ChatInbox.all(ctx.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)).filter { it.pkg == a.pkg && it.twin == a.twin }.takeLast(20).reversed() }
                        if (talk.isNotEmpty()) {
                            Text("QQ 最近的聊天", style = MaterialTheme.typography.labelLarge)
                            for (m in talk) Text(fmt.format(Date(m.t)) + " · " + (if (m.sender == ChatInbox.ME) "它" else m.sender) + (if (m.sender != m.chat) "（" + m.chat + "）" else "") + "：" + m.text.take(80),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (a.people.isNotEmpty()) {
                        Text("认识的人", style = MaterialTheme.typography.labelLarge)
                        for (pp in a.people.take(12)) Text("· " + pp.name + (if (pp.vibe.isNotBlank()) "（" + pp.vibe + "）" else "") + (if (pp.note.isNotBlank()) "：" + pp.note.take(50) else ""),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.padding(4.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
