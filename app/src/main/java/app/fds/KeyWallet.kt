package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.core.ai.KeyVault
import app.fds.core.ai.Providers
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.9.94 钥匙钱包：一张钥匙（API Key）就像钱包里的一张卡。
 * 一家服务商可以放好几张（比如两个 DeepSeek 账号），自己决定用哪张；DeepSeek 的卡能直接查余额。
 * 卡里的钥匙加密存在 KeyVault（槽位 card_<id>）；「用这张」就是把它放进这家服务商的正式槽位并切换过去，
 * 所以 FDS 其余地方不用改。
 */
object KeyWallet {
    data class Card(val id: String, val provider: String, val label: String, val tail: String, val added: Long)

    private const val KEY = "key_wallet"
    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun cardSlot(id: String) = "card_$id"
    fun tailOf(secret: String) = secret.trim().takeLast(4)

    fun load(c: Context): MutableList<Card> = try {
        val a = JSONArray(prefs(c).getString(KEY, "[]"))
        (0 until a.length()).map { i -> val o = a.getJSONObject(i)
            Card(o.getString("id"), o.getString("provider"), o.optString("label"), o.optString("tail"), o.optLong("added")) }.toMutableList()
    } catch (e: Exception) { mutableListOf() }

    private fun save(c: Context, list: List<Card>) {
        val a = JSONArray()
        for (k in list) a.put(JSONObject().put("id", k.id).put("provider", k.provider).put("label", k.label).put("tail", k.tail).put("added", k.added))
        prefs(c).edit().putString(KEY, a.toString()).apply()
    }

    fun activeId(c: Context, provider: String): String? = prefs(c).getString("wallet_active_$provider", null)

    /** 第一次打开钱包：把以前已经保存的钥匙各自变成一张卡，不用重新填。 */
    fun migrate(c: Context, vault: KeyVault) {
        val list = load(c)
        var changed = false
        for (p in Providers.ALL) {
            if (list.any { it.provider == p.id }) continue
            val s = vault.load(Providers.slot(p.id))?.takeIf { it.isNotBlank() } ?: continue
            val card = Card(System.nanoTime().toString(36), p.id, "原有密钥", tailOf(s), System.currentTimeMillis())
            vault.save(s, cardSlot(card.id))
            list.add(card)
            prefs(c).edit().putString("wallet_active_" + p.id, card.id).apply()
            changed = true
        }
        if (changed) save(c, list)
    }

    fun add(c: Context, vault: KeyVault, provider: String, label: String, secret: String): Card {
        val card = Card(System.nanoTime().toString(36), provider, label.trim().ifEmpty { "第 " + (load(c).count { it.provider == provider } + 1) + " 个" }, tailOf(secret), System.currentTimeMillis())
        vault.save(secret.trim(), cardSlot(card.id))
        save(c, load(c) + card)
        return card
    }

    /** 用这张卡：放进这家服务商的正式槽位，并把当前 AI 切到这家。 */
    fun use(c: Context, vault: KeyVault, card: Card): Boolean {
        val s = vault.load(cardSlot(card.id))?.takeIf { it.isNotBlank() } ?: return false
        vault.save(s, Providers.slot(card.provider))
        prefs(c).edit().putString("wallet_active_" + card.provider, card.id)
            .putString("provider", card.provider).putString("ai_source", "cloud").apply()
        return true
    }

    fun remove(c: Context, vault: KeyVault, card: Card) {
        vault.clear(cardSlot(card.id))
        save(c, load(c).filter { it.id != card.id })
        if (activeId(c, card.provider) == card.id) {
            prefs(c).edit().remove("wallet_active_" + card.provider).apply()
            vault.clear(Providers.slot(card.provider))
        }
    }

    /** 查余额（目前只有 DeepSeek 提供这个接口）。在后台线程调用。 */
    fun balance(vault: KeyVault, card: Card): String {
        if (card.provider != "deepseek") return "该服务商不支持在此查询余额，请前往官网查看"
        val s = vault.load(cardSlot(card.id)) ?: return "密钥不存在"
        return try {
            val conn = java.net.URL("https://api.deepseek.com/user/balance").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 10_000; conn.readTimeout = 10_000
            conn.setRequestProperty("Authorization", "Bearer " + s.trim())
            val code = conn.responseCode
            if (code == 401) return "密钥无效"
            if (code !in 200..299) return "查询失败（$code）"
            val o = JSONObject(conn.inputStream.bufferedReader().readText())
            val infos = o.optJSONArray("balance_infos")
            val parts = (0 until (infos?.length() ?: 0)).map { i -> val b = infos!!.getJSONObject(i); b.optString("total_balance") + " " + b.optString("currency") }
            (if (o.optBoolean("is_available", true)) "" else "已不可用 · ") + "余额 " + parts.joinToString(" / ").ifEmpty { "0" }
        } catch (e: Exception) { "查询失败：网络不可用" }
    }
}

fun openWeb(c: Context, url: String) {
    try { c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (e: Exception) { android.widget.Toast.makeText(c, "无法打开浏览器：" + url, android.widget.Toast.LENGTH_LONG).show() }
}

/** 1.9.95 问题自带修复按钮：余额不足/钥匙失效 → 打开钱包换卡、去充值；权限没开 → 去开启。不认识的问题不显示按钮。 */
object ProblemKind {
    fun account(t: String) = !app.fds.core.ai.Review.isOne(t) && Regex("余额|402|401|403|密钥|Key|钥匙|账号出了问题|Insufficient|Unauthorized", RegexOption.IGNORE_CASE).containsMatchIn(t)
    fun permission(t: String) = Regex("无障碍|权限|开关|CAPABILITY_UNAVAILABLE").containsMatchIn(t)
}

@Composable
fun ProblemFix(problem: String) {
    if (problem.isBlank()) return
    val c = LocalContext.current
    val acct = ProblemKind.account(problem)
    val perm = !acct && ProblemKind.permission(problem)
    if (!acct && !perm) return
    var wallet by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (acct) {
            TextButton(onClick = { wallet = true }) { Text("打开密钥管理更换") }
            val cur = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("provider", "deepseek") ?: "deepseek"
            Providers.links(cur)?.let { l -> TextButton(onClick = { openWeb(c, l.topUp ?: l.site) }) { Text("前往 " + Providers.byId(cur).name + " 充值") } }
        }
        if (perm) {
            TextButton(onClick = { try { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { } }) { Text("前往开启无障碍") }
            TextButton(onClick = { try { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + c.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { } }) { Text("前往开启权限") }
        }
    }
    PopPanel(visible = wallet, onDismiss = { wallet = false }) { KeyWalletPanel() }
}

/** 钥匙钱包面板：看所有卡、切换、查余额、添加、删除。 */
@Composable
fun KeyWalletPanel(onChanged: () -> Unit = {}) {
    val c = LocalContext.current
    val vault = remember { KeyVault(c) }
    var tick by remember { mutableStateOf(0) }
    val cards = remember(tick) { try { KeyWallet.migrate(c, vault) } catch (e: Throwable) { }; KeyWallet.load(c) }
    // 1.9.108：只有「用钥匙」模式时才算正在用（以前用网页版时，钱包里也显示某张卡「正在用」）
    val wp = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    val current = if ((wp.getString("ai_source", "cloud") ?: "cloud") == "cloud") wp.getString("provider", "deepseek") else ""
    var balances by remember { mutableStateOf(mapOf<String, String>()) }
    var askDel by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var prov by remember { mutableStateOf("zhipu") }
    var label by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val confirm = rememberConfirm()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("密钥管理", style = MaterialTheme.typography.titleMedium)
        Text("每个密钥（API Key）对应一条记录，同一服务商可添加多个并自由切换。密钥仅加密保存在本机。", style = MaterialTheme.typography.bodySmall)
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        if (cards.isEmpty()) Text("暂无密钥，请点击「添加密钥」。", style = MaterialTheme.typography.bodySmall)
        for (k in cards) {
            val inUse = current == k.provider && KeyWallet.activeId(c, k.provider) == k.id
            FdsCard {
                Text(Providers.byId(k.provider).name + " · " + k.label + " · ••••" + k.tail + (if (inUse) "  ✓ 使用中" else ""), style = MaterialTheme.typography.bodyMedium)
                balances[k.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (!inUse) TextButton(onClick = {
                        val name = Providers.byId(k.provider).name + " · " + k.label + " · ••••" + k.tail
                        confirm.ask("切换至该密钥？", name + "\n\n后续任务将使用该密钥，费用由对应账号承担。") {
                            val ok = KeyWallet.use(c, vault, k)
                            msg = if (ok) "已切换：" + name else "该密钥无法读取，请删除后重新添加"
                            done(c, msg); tick++; onChanged()
                        }
                    }) { Text("使用") }
                    if (k.provider == "deepseek") TextButton(onClick = {
                        balances = balances + (k.id to "正在查询…")
                        Thread { val r = KeyWallet.balance(vault, k); balances = balances + (k.id to r) }.start()
                    }) { Text("查询余额") }
                    else Providers.links(k.provider)?.let { l -> TextButton(onClick = { openWeb(c, l.topUp ?: l.site) }) { Text("前往官网查询余额") } }
                    if (askDel != k.id) TextButton(onClick = { askDel = k.id }) { Text("删除") }
                    else TextButton(onClick = { KeyWallet.remove(c, vault, k); askDel = ""; msg = "已删除：" + k.label; done(c, msg); tick++; onChanged() }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        if (!adding) Button(onClick = { adding = true }) { Text("添加密钥") }
        else {
            Text("服务商：", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for (p in Providers.ALL.filter { it.id != Providers.CUSTOM }) TextButton(onClick = { prov = p.id }) { Text(if (prov == p.id) "✓" + p.name else p.name) }
            }
            OutlinedTextField(value = label, onValueChange = { label = it.take(20) }, label = { Text("名称（可选，例如：工作账号）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = secret, onValueChange = { secret = it.trim() }, label = { Text("密钥（API Key）") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Row {
                TextButton(onClick = { adding = false; secret = ""; label = "" }) { Text("取消") }
                Button(enabled = secret.length >= 8, onClick = {
                    val k = KeyWallet.add(c, vault, prov, label, secret)
                    KeyWallet.use(c, vault, k)
                    msg = "已添加并切换至该密钥"; done(c, msg)
                    secret = ""; label = ""; adding = false; tick++; onChanged()
                }) { Text("添加并使用") }
            }
        }
    }
}
