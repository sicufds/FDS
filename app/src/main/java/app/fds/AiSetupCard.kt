package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.core.ai.AiCheck
import app.fds.core.ai.Providers

/**
 * “接入一个 AI”：选一家 → 打开官网拿钥匙（带中文步骤）→ 粘贴 → 自动试一下能不能用。
 * 成功后直接设成正在用的 AI。onReady 通知外面刷新状态。
 */
@Composable
fun AiSetupCard(
    core: FdsCore,
    startOpen: Boolean,
    title: String = "接入一个 AI",
    makeCurrent: Boolean = true,
    /** 外面已经是弹层时，直接显示步骤，不再套一层。 */
    bare: Boolean = false,
    onReady: (String) -> Unit
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val ui = remember { Handler(Looper.getMainLooper()) }
    var open by remember { mutableStateOf(startOpen) }
    var pick by remember { mutableStateOf("deepseek") }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var good by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    var models by remember { mutableStateOf(listOf<String>()) }
    var model by remember { mutableStateOf("") }
    fun modelPref(id: String) = if (id == "deepseek") "model" else "model_$id"
    fun resetFor(id: String) {
        val pv = Providers.byId(id)
        // 换一家就清空钥匙框：每家的钥匙不一样，不能带过去
        pick = id; key = ""; msg = ""; good = false; models = emptyList()
        model = prefs.getString(modelPref(id), pv.defaultModel) ?: pv.defaultModel
    }
    if (model.isEmpty()) model = Providers.byId(pick).defaultModel
    // 已经接好的 AI（有钥匙的服务商）
    val connected = remember(tick) {
        Providers.ALL.filter { it.id != Providers.CUSTOM && core.keyVault.hasKey(Providers.slot(it.id)) }.map { it.name.substringBefore("（") }
    }

    fun openUrl(u: String) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { msg = "打不开浏览器：$u" }
    }

    val steps: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        PanelTitle(title)
        Text("第 1 步：选一家", style = MaterialTheme.typography.titleSmall)
        for (p in Providers.ALL) {
            if (p.id == Providers.CUSTOM) continue
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { resetFor(p.id) }
            ) {
                RadioButton(selected = pick == p.id, onClick = { resetFor(p.id) })
                Column(modifier = Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.bodyMedium)
                    val tags = AiCheck.tags(p.id)
                    if (tags.isNotEmpty()) Text(tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        val p = Providers.byId(pick)
        val l = Providers.links(pick)
        Text("第 2 步：去官网拿钥匙", style = MaterialTheme.typography.titleSmall)
        if (l != null) {
            Text(l.tip, style = MaterialTheme.typography.bodySmall)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { openUrl(l.site) }, label = { Text("① 注册 / 登录") })
                if (l.topUp != null) AssistChip(onClick = { openUrl(l.topUp) }, label = { Text("② 充值") })
                AssistChip(onClick = { openUrl(l.keys) }, label = { Text(if (l.topUp != null) "③ 创建钥匙" else "② 创建钥匙") })
            }
            Text(
                "在“API Key / 密钥”页面点“创建”，名字随便填（比如 FDS）。生成的一串字只显示一次，马上长按复制。官网改版找不到的话，在官网里找“API Key”。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text("第 3 步：粘贴钥匙，检查一下", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = key, onValueChange = { key = it.trim().take(400); msg = ""; good = false; models = emptyList() },
            label = { Text("粘贴 " + p.name + " 的钥匙") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        val guessed = Providers.guessFromKey(key)
        if (guessed != null && guessed != pick) {
            Text("这把钥匙看起来是 " + Providers.byId(guessed).name + " 的，和上面选的不一样，请确认。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(enabled = !busy && key.length >= 10, onClick = {
            val k = key
            val prov = p
            busy = true
            msg = "正在检查钥匙、查这家有哪些模型…"
            Thread {
                val r = AiCheck.listModels(prov.url, k, prov.openAiStyle)
                ui.post {
                    busy = false
                    msg = r.message
                    good = false
                    if (r.ok) {
                        models = r.ids
                        if (r.ids.isNotEmpty() && model !in r.ids) {
                            model = r.ids.firstOrNull { m -> listOf("flash", "chat", "mini", "turbo", "plus").any { m.lowercase().contains(it) } } ?: r.ids.first()
                        }
                    }
                }
            }.start()
        }) { Text("检查钥匙") }

        Text("第 4 步：选一个模型", style = MaterialTheme.typography.titleSmall)
        Text(
            if (models.isEmpty()) "先点上面“检查钥匙”，会列出这家能用的模型；也可以直接填官网上的模型名。"
            else "这家有 " + models.size + " 个模型，点一个就行（不知道选哪个就用已选好的）：",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (models.isNotEmpty()) {
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (m in models.take(60)) {
                    androidx.compose.material3.FilterChip(selected = m == model, onClick = { model = m; good = false }, label = { Text(m) })
                }
            }
        }
        OutlinedTextField(
            value = model, onValueChange = { model = it.trim().take(120); good = false },
            label = { Text("模型名") }, singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Button(enabled = !busy && key.length >= 10 && model.isNotBlank(), onClick = {
            val k = key
            val prov = p
            val chosen = model
            busy = true
            msg = "正在试…"
            Thread {
                val r = AiCheck.ping(prov.url, k, chosen, prov.openAiStyle)
                ui.post {
                    busy = false
                    msg = r.message
                    good = r.ok
                    if (r.ok) {
                        core.keyVault.save(k, Providers.slot(prov.id))
                        prefs.edit().putString(modelPref(prov.id), chosen).apply()
                        if (makeCurrent) {
                            prefs.edit().putString("provider", prov.id).putString("ai_source", "cloud").apply()
                            try { GptChan.sync(prefs) } catch (e: Exception) { }
                        }
                        key = ""
                        tick++
                        onReady(prov.id)
                    }
                }
            }.start()
        }) { Text(if (busy) "正在试…" else "保存并试一下") }

        if (msg.isNotEmpty()) Text(
            msg, style = MaterialTheme.typography.bodySmall,
            color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        if (good) Text(
            if (makeCurrent) "接好了，之后的任务都用它。到「行动」里说一句试试。"
            else "接好了，先作备用。想换成它：在「AI 模型」里点它的名字，再点「使用它」。想让几家分工：「我的」→ AI 团队。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 2.dp))
        Text("不在列表里的 AI：在「我的」→ 当前模型里点「自定义接口」，填它的接口地址和钥匙。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (bare) { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = steps); return }

    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { open = !open }) {
            Column(modifier = Modifier.weight(1f)) {
                TitleInfo(
                    title,
                    "FDS 自己不带 AI，要接 AI 服务（用你自己的钥匙；智谱 GLM-4.7-Flash 可以免费用，其他家按用量计费、钱直接付给那家）。" +
                        "选一家 → 去官网拿钥匙 → 粘贴回来，FDS 会马上试一下能不能用。钥匙只加密存在这部手机上。\n" +
                        "可以接好几家：在“AI 团队”里一键组队，聪明的当主管拍板，便宜的负责执行。"
                )
                if (connected.isNotEmpty()) Text("已接入：" + connected.joinToString("、"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (open) "收起" else (if (connected.isEmpty()) "开始" else "再接一家"), color = MaterialTheme.colorScheme.primary)
        }
    }

    // 点“开始”后，整个引导在屏幕中间的弹窗里
    PopPanel(visible = open, onDismiss = { open = false }, content = steps)
}
