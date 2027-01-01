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
    title: String = "接入 AI",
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
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { msg = "无法打开浏览器：$u" }
    }

    val steps: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        PanelTitle(title)
        Text("第 1 步：选择服务商", style = MaterialTheme.typography.titleSmall)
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
        Text("第 2 步：在官网创建密钥", style = MaterialTheme.typography.titleSmall)
        if (l != null) {
            Text(l.tip, style = MaterialTheme.typography.bodySmall)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { openUrl(l.site) }, label = { Text("① 注册 / 登录") })
                if (l.topUp != null) AssistChip(onClick = { openUrl(l.topUp) }, label = { Text("② 充值") })
                AssistChip(onClick = { openUrl(l.keys) }, label = { Text(if (l.topUp != null) "③ 创建密钥" else "② 创建密钥") })
            }
            Text(
                "在「API Key / 密钥」页面点击「创建」，名称可自定义（如 FDS）。密钥仅显示一次，请立即复制。如页面有变动，请在官网查找「API Key」。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text("第 3 步：粘贴密钥并验证", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = key, onValueChange = { key = it.trim().take(400); msg = ""; good = false; models = emptyList() },
            label = { Text("粘贴 " + p.name + " 的密钥") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        val guessed = Providers.guessFromKey(key)
        if (guessed != null && guessed != pick) {
            Text("该密钥疑似属于 " + Providers.byId(guessed).name + "，与所选服务商不一致，请确认。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(enabled = !busy && key.length >= 10, onClick = {
            val k = key
            val prov = p
            busy = true
            msg = "正在验证密钥并获取模型列表…"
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
        }) { Text("验证密钥") }

        Text("第 4 步：选择模型", style = MaterialTheme.typography.titleSmall)
        Text(
            if (models.isEmpty()) "请先点击「验证密钥」获取可用模型，也可直接填写官网的模型名称。"
            else "共 " + models.size + " 个模型，可保留默认选择：",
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
            label = { Text("模型名称") }, singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Button(enabled = !busy && key.length >= 10 && model.isNotBlank(), onClick = {
            val k = key
            val prov = p
            val chosen = model
            busy = true
            msg = "正在验证…"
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
        }) { Text(if (busy) "正在验证…" else "保存并验证") }

        if (msg.isNotEmpty()) Text(
            msg, style = MaterialTheme.typography.bodySmall,
            color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        if (good) Text(
            if (makeCurrent) "接入成功，后续任务将使用该模型。可前往「行动」页开始任务。"
            else "接入成功，已设为备用。如需切换，请在「AI 模型」中选择该服务商并点击「使用」；如需多模型分工，请前往「智能体 → AI 团队」。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 2.dp))
        Text("如列表中没有所需服务，请在「本机 → AI 模型与接入」中选择「自定义接口」，填写接口地址和密钥。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (bare) { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = steps); return }

    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { open = !open }) {
            Column(modifier = Modifier.weight(1f)) {
                TitleInfo(
                    title,
                    "FDS 不内置 AI，需使用您的密钥接入 AI 服务（智谱 GLM-4.7-Flash 可免费使用，其他服务按用量计费，费用由服务商收取）。" +
                        "选择服务商，在官网创建密钥并粘贴，FDS 将立即验证。密钥仅加密保存在本机。\n" +
                        "可接入多个服务商，并在「AI 团队」中组建团队，由不同模型分工协作。"
                )
                if (connected.isNotEmpty()) Text("已接入：" + connected.joinToString("、"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (open) "收起" else (if (connected.isEmpty()) "开始" else "继续接入"), color = MaterialTheme.colorScheme.primary)
        }
    }

    // 点“开始”后，整个引导在屏幕中间的弹窗里
    PopPanel(visible = open, onDismiss = { open = false }, content = steps)
}
