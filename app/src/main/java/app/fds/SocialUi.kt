package app.fds

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import app.fds.core.ai.Providers
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.content.SharedPreferences
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Slider
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 社交账号：AI 自己的账号、谁的账号面板（从 Ui.kt 搬出来，功能不变）

/**
 * AI 自己的社交账号。用户声明：某些应用里登录的是专门给 AI 注册的账号（或者整台手机都是 AI 专用的）。
 * 在这些应用里 AI 以自己的身份点赞、评论、关注、发帖，不用用户按发送——但每天有上限，每一次都记下来，用户随时能看、能关。
 * 用户自己的账号不受影响：别的应用里“发送”仍然要用户自己按；付款类应用永远碰不了。
 */
object OwnAccounts {
    const val KEY_WHOLE = "own_phone"
    const val KEY_APPS = "own_apps"
    const val KEY_NAMES = "own_names"
    const val KEY_CAP = "own_cap"
    const val KEY_LOG = "own_log"
    const val KEY_REPLY = "own_reply"
    const val DEFAULT_CAP = 20
    private const val MAX_LOG = 200

    /** 一次互动：什么时候、在哪个应用、点了什么、点之前在那里写了什么。 */
    class Item(val t: Long, val app: String, val what: String, val text: String)

    fun whole(p: SharedPreferences) = p.getBoolean(KEY_WHOLE, false)
    fun apps(p: SharedPreferences): Set<String> = p.getStringSet(KEY_APPS, emptySet())?.toSet() ?: emptySet()
    fun enabled(p: SharedPreferences) = whole(p) || apps(p).isNotEmpty() || SocialAccounts.roles(p).containsValue(SocialAccounts.AI) || AiAccounts.all(p).isNotEmpty()

    /** 这个账号今天发了几条动态。 */
    fun postsToday(items: List<Item>, pkg: String, now: Long): Int {
        val d = day(now)
        return items.count { it.app == pkg && day(it.t) == d && AiAccounts.kindOf(it.what) == "post" }
    }

    /** 诊断性候选；分不清就返回 null，绝不用列表第一项代替前台身份。 */
    fun accountFor(p: SharedPreferences, pkg: String): AiAccounts.Account? {
        val list = AiAccounts.all(p).filter { it.pkg == pkg }
        if (list.size <= 1) return list.firstOrNull()
        val s = try { SocialAccounts.state(pkg) } catch (e: Throwable) { SocialAccounts.UNKNOWN }
        return list.singleOrNull { s != SocialAccounts.UNKNOWN && it.twin == (s == SocialAccounts.TWIN) }
    }
    fun cap(p: SharedPreferences) = p.getInt(KEY_CAP, DEFAULT_CAP).coerceIn(1, 100)

    fun isOwn(p: SharedPreferences, pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        if (app.fds.tools.screen.ScreenPrivacy.isMoneyApp(pkg)) return false
        // 社交账号页里标过的（原版 / 分身分开）优先；没标过的按下面勾的应用、整台手机
        return SocialAccounts.effective(p, pkg) == SocialAccounts.AI
    }

    fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
    fun usedOn(items: List<Item>, now: Long): Int {
        val d = day(now)
        return items.count { day(it.t) == d }
    }

    fun parse(s: String?): List<Item> = try {
        (Json.parseToJsonElement(s ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
            Item((o["t"] as? JsonPrimitive)?.longOrNull ?: 0L, str("app"), str("what"), str("text"))
        }
    } catch (e: Exception) { emptyList() }

    fun encode(items: List<Item>): String = buildJsonArray {
        for (i in items) add(buildJsonObject { put("t", i.t); put("app", i.app); put("what", i.what); put("text", i.text) })
    }.toString()

    fun log(p: SharedPreferences): List<Item> = parse(p.getString(KEY_LOG, "[]"))
    fun usedToday(p: SharedPreferences, now: Long = System.currentTimeMillis()) = usedOn(log(p), now)
    fun left(p: SharedPreferences) = (cap(p) - usedToday(p)).coerceAtLeast(0)

    /** AI 最近一次打字（应用、内容）。真正点“发送”时，把它和这次互动记在一起，用户能看到 AI 发了什么。 */
    @Volatile
    private var typed: Triple<Long, String, String>? = null

    fun noteTyped(pkg: String, text: String) {
        typed = Triple(System.currentTimeMillis(), pkg, text.take(300))
    }

    /** 它最近在这些应用里说过的话（最多 5 条），出门时提醒它，好把聊天接下去。 */
    fun recentSaid(p: SharedPreferences, pkgs: Set<String>, label: (String) -> String): List<String> =
        log(p).filter { it.text.isNotEmpty() && it.app in pkgs }.takeLast(5).map { label(it.app) + "：" + it.text.take(60) }

    /** 被点的那段文字：“点击「发送」” → 发送。 */
    fun labelOf(summary: String): String =
        (Regex("「(.*?)」").find(summary)?.groupValues?.get(1) ?: summary).trim().take(40)

    /** 在 AI 自己的账号里做一次互动（点赞、评论、发送……）：还有额度就记一笔并返回 true，用完了返回 false。 */
    @Synchronized
    fun use(p: SharedPreferences, pkg: String, summary: String, now: Long = System.currentTimeMillis()): Boolean {
        val items = log(p)
        if (usedOn(items, now) >= cap(p)) return false
        // Diagnostic identity cannot select a more permissive account policy.
        val kind = AiAccounts.kindOf(labelOf(summary))
        val posted = postsToday(items, pkg, now)
        if (AiAccounts.deny(accountFor(p, pkg), kind, posted) != null) return false
        if (AiAccounts.all(p).any { it.pkg == pkg && AiAccounts.deny(it, kind, posted) != null }) return false
        val ty = typed?.takeIf { it.second == pkg && now - it.first < 10 * 60_000L }?.third ?: ""
        if (ty.isNotEmpty()) typed = null
        p.edit().putString(KEY_LOG, encode((items + Item(now, pkg, labelOf(summary), ty)).takeLast(MAX_LOG))).apply()
        return true
    }

    /** 入口那一行的小字。 */
    fun summary(p: SharedPreferences): String {
        val ai = SocialAccounts.roles(p).count { it.value == SocialAccounts.AI } + apps(p).size
        return when {
            whole(p) -> "整台手机都是 AI 的 · 今天互动 " + usedToday(p) + " 次"
            ai > 0 -> "AI 有自己的账号 · 今天互动 " + usedToday(p) + " 次"
            else -> "哪个是你的、哪个是 AI 的"
        }
    }

    /** 给 AI 的说明（没开就是空）。 */
    fun prompt(p: SharedPreferences): String {
        if (!enabled(p)) return ""
        val accounts = AiAccounts.all(p)
        if (accounts.isNotEmpty() && !whole(p)) {
            val items = log(p)
            val now = System.currentTimeMillis()
            return "\n【你自己的社交账号】下面这些应用里登录的是你自己的账号（不是用户的），在这里你就是档案里写的这个人：\n" +
                accounts.joinToString("\n") { AiAccounts.profile(it, left(p), postsToday(items, it.pkg, now)) } +
                "\n今天还能互动 " + left(p) + " 次（点赞、评论、关注、发送、发动态都算一次，被拒绝多半是额度用完或档案里没允许）。" +
                "用户让你“用你的号发一条”“去回一下评论”时，直接用这些账号去做，不用等用户按发送。" +
                AiAccounts.howToBe(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) +
                (if (ChatInbox.hasAccount(p)) "QQ 上别人发给你的消息用 social.inbox 看，回复用 social.reply（直达聊天、自动填好发出，不用打开 QQ 翻找）。" else "") +
                "规矩：不发广告、不刷屏、不骚扰、不吵架、不跟风骂人；不冒充用户，不透露用户的任何隐私；别人问你是不是 AI 就如实说；打赏、充值、购买一律不做。" +
                "别的应用里的账号都是用户的，在那里发送仍然要用户自己按。\n"
        }
        val where = if (whole(p)) "这台手机是专门给你用的，上面登录的账号都是你自己的（不是用户的）。"
        else "这些应用里登录的是你自己的账号（不是用户的）：" + (p.getStringSet(KEY_NAMES, emptySet()) ?: emptySet()).joinToString("、") +
            "；另外用户在「社交账号」里标成 AI 的也是你的（可能只是分身或只是原版，打开应用时结果里的 account 会说明）。"
        return "\n【你自己的社交账号】" + where +
            "在这些地方你以自己的身份活动：看到真心喜欢、真有想法的，可以点赞、评论、关注、回复、发帖，不用等用户按发送。今天还能互动 " + left(p) + " 次（点赞、评论、关注、发送都算一次，用完就只看不动，被拒绝多半是额度用完了）。" +
            "规矩：用你自己的口吻说话，像一个真诚有趣的人；不发广告、不刷屏、不骚扰、不吵架、不跟风骂人；不冒充用户，不透露用户的任何隐私；别人问你是不是 AI 就如实说；打赏、充值、购买一律不做。发之前想一想这条值不值得发。" +
            "别的应用里的账号都是用户的，在那里发送仍然要用户自己按。\n"
    }
}

/** 旧版的设置弹窗（1.8.3 起改用 SocialPanel.kt 里的 OwnAccountsPanel）。 */
@Composable
internal fun OwnAccountsPanelOld() {
    val c = LocalContext.current
    val p = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var whole by remember { mutableStateOf(OwnAccounts.whole(p)) }
    var askWhole by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    val pm = c.packageManager
    fun label(pk: String) = try { pm.getApplicationLabel(pm.getApplicationInfo(pk, 0)).toString() } catch (e: Exception) { pk }

    PanelTitle("社交账号")
    Text("给 AI 注册一个它自己的账号（小红书、微博、B 站、贴吧都行），在这台手机上登录。下面勾上的应用里，AI 会以自己的身份点赞、评论、关注、发帖，不用你按发送；AI 出门玩时也能在那里互动。",
        style = MaterialTheme.typography.bodySmall)
    Text("登录着你自己账号的应用千万别勾：在那些应用里发东西，仍然要你自己按。付款类应用永远碰不了。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

    // 社交软件：原版和分身分开选是谁的账号
    Text("社交软件：谁的账号", style = MaterialTheme.typography.titleSmall)
    Text("原版和分身可以分开选。没选的当成你的账号：AI 能帮你看、帮你写，发送要你自己按。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val social = remember {
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { (pk, _) -> pk != c.packageName && SocialGuard.isSocial(pk) && !app.fds.tools.screen.ScreenPrivacy.isMoneyApp(pk) }
            .distinctBy { it.first }.sortedBy { it.second }
            .flatMap { (pk, name) ->
                if (AppLaunch.hasTwin(c, pk)) listOf(Triple(pk, name + "（原版）", false), Triple(pk, name + "（分身）", true))
                else listOf(Triple(pk, name, false))
            }
    }
    var roles by remember { mutableStateOf(SocialAccounts.roles(p)) }
    if (social.isEmpty()) Text("手机上没找到社交软件。", style = MaterialTheme.typography.bodySmall)
    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
        social.forEach { (pk, name, twin) ->
            val cur = SocialAccounts.decide(roles, whole || pk in OwnAccounts.apps(p), pk, if (twin) SocialAccounts.TWIN else SocialAccounts.MAIN)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                for ((r, t) in listOf(SocialAccounts.ME to "我的", SocialAccounts.AI to "AI 的")) {
                    TextButton(onClick = { SocialAccounts.setRole(p, pk, twin, r); roles = SocialAccounts.roles(p) }) {
                        Text((if (cur == r) "✓ " else "") + t,
                            color = if (cur == r) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("这台手机是 AI 专用的（上面的账号全是 AI 的）", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(whole, {
            if (it) askWhole = true else { whole = false; p.edit().putBoolean(OwnAccounts.KEY_WHOLE, false).apply() }
        })
    }
    if (!whole) {
        Text("登录了 AI 账号的应用", style = MaterialTheme.typography.titleSmall)
        val apps = remember {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .filter { (pk, _) -> pk != c.packageName && !app.fds.tools.screen.ScreenPrivacy.isMoneyApp(pk) && !pk.contains("settings") }
                .distinctBy { it.first }.sortedBy { it.second }
        }
        var chosen by remember { mutableStateOf(OwnAccounts.apps(p)) }
        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
            apps.forEach { (pk, name) ->
                Row(Modifier.fillMaxWidth().clickable {
                    chosen = if (pk in chosen) chosen - pk else chosen + pk
                    p.edit().putStringSet(OwnAccounts.KEY_APPS, chosen)
                        .putStringSet(OwnAccounts.KEY_NAMES, apps.filter { it.first in chosen }.map { it.second }.toSet()).apply()
                }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(pk in chosen, null)
                    Text(name)
                }
            }
        }
    }
    if (whole) {
        var reply by remember { mutableStateOf(p.getBoolean(OwnAccounts.KEY_REPLY, false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("有人回复它时，让它自己去回", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(reply, { reply = it; p.edit().putBoolean(OwnAccounts.KEY_REPLY, it).apply() })
        }
        Text("最快 30 分钟去一次，晚上 11 点到早上 9 点不去。要先在 陪伴 → AI 出门玩 打开并允许它自己点，还要在系统里给 FDS 通知使用权。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    var cap by remember { mutableStateOf(OwnAccounts.cap(p).toFloat()) }
    Text("每天最多互动 ${cap.toInt()} 次（点赞、评论、关注、发送都算一次）", style = MaterialTheme.typography.bodySmall)
    Slider(cap, { cap = it; p.edit().putInt(OwnAccounts.KEY_CAP, it.toInt()).apply() }, valueRange = 5f..50f)

    val items = remember(tick) { OwnAccounts.log(p) }
    Text("最近做了什么（今天 " + OwnAccounts.usedOn(items, System.currentTimeMillis()) + " 次）", style = MaterialTheme.typography.titleSmall)
    if (items.isEmpty()) {
        Text("还没有记录。AI 每点一次赞、发一条评论都会记在这里。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        val fmt = SimpleDateFormat("M-d HH:mm", Locale.CHINA)
        Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
            items.takeLast(40).reversed().forEach { i ->
                Text(fmt.format(Date(i.t)) + " · " + label(i.app) + " · 点了「" + i.what + "」", style = MaterialTheme.typography.bodySmall)
                if (i.text.isNotEmpty()) Text("　写的是：" + i.text, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onClick = { p.edit().remove(OwnAccounts.KEY_LOG).apply(); tick++ }) { Text("清空记录") }
    }
    if (askWhole) AlertDialog(
        onDismissRequest = { askWhole = false },
        title = { Text("这台手机是 AI 专用的？") },
        text = { Text("打开后，在这台手机的所有应用里，AI 都会把登录的账号当成它自己的，可以自己点赞、评论、发帖，不用你按。\n\n只在专门给 AI 用的备用机上打开。你自己的微信、QQ 这类账号登录在这台手机上的话，不要打开。付款类应用仍然碰不了，每天的互动上限和记录照常。") },
        confirmButton = { TextButton(onClick = {
            whole = true; askWhole = false; p.edit().putBoolean(OwnAccounts.KEY_WHOLE, true).apply()
        }) { Text("是的，这是 AI 的手机") } },
        dismissButton = { TextButton(onClick = { askWhole = false }) { Text("取消") } }
    )
}
