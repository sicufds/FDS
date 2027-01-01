package app.fds

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.ai.AnthropicBackend
import app.fds.core.ai.DeepSeekBackend
import app.fds.core.ai.Providers
import app.fds.privacy.Router
import app.fds.webai.WebAiManager
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

private data class Adviser(val id: String, val label: String, val url: String, val model: String)

private fun options(fds: FdsApp): List<Adviser> {
    val prefs = fds.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)
    val sites = WebAiManager.sites(fds).map { it.config }
    val web = WebBrains.readySites(fds).mapNotNull { (id, name) ->
        val url = sites.firstOrNull { it.id == id }?.url ?: return@mapNotNull null
        if (!url.startsWith("https://")) return@mapNotNull null
        Adviser("web:$id", "网页 · $name", url, "")
    }
    return web + Providers.ALL.filter {
        it.id != Providers.CUSTOM && it.url.startsWith("https://") && fds.core.keyVault.hasKey(Providers.slot(it.id))
    }.map {
        val key = if (it.id == "deepseek") "model" else "model_" + it.id
        val model = prefs.getString(key, it.defaultModel).orEmpty().trim().ifBlank { it.defaultModel }
        Adviser(it.id, "API · " + it.name, it.url, model)
    }
}

private fun consult(fds: FdsApp, dest: Adviser, request: ConsultRequest): String {
    val prefs = fds.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)
    check(dest in options(fds))
    request.checkBeforeSend(Characters.activeId(prefs), AgentModel.fileName(Characters.providerOf(fds, request.agent)),
        dest.id, Router.sensitiveHit(prefs, request.question) != null)
    if (dest.id.startsWith("web:")) {
        val session = requireNotNull(WebAiManager.session(fds, dest.id.removePrefix("web:")))
        val reply = session.ask(request.question, true, images = emptyList())
        check(reply.status == "OK")
        return reply.text
    }
    val service = Providers.ALL.first { it.id == dest.id }
    val key = requireNotNull(fds.core.keyVault.load(Providers.slot(dest.id)))
    val messages = request.messages()
    val tools = buildJsonArray {}
    val reply = if (service.openAiStyle)
        DeepSeekBackend(key, dest.model, dest.url, dest.id == "deepseek").complete(messages, tools)
    else AnthropicBackend(key, dest.model, dest.url).complete(messages, tools)
    return (reply["content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
}

@Composable
internal fun ConsultAction(agent: String, original: String, answer: String) {
    val fds = LocalContext.current.applicationContext as FdsApp
    val prefs = fds.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)
    val model = AgentModel.fileName(Characters.providerOf(fds, agent)) ?: return
    var open by remember { mutableStateOf(false) }
    val uncertain = listOf("不确定", "不知道", "不清楚", "无法确认", "不了解").any { answer.contains(it) }
    TextButton(onClick = { open = true }) { Text(if (uncertain) "回答不确定？请其他 AI 补充" else "请其他 AI 补充") }
    if (!open) return
    val scope = rememberCoroutineScope()
    val choices = remember { runCatching { options(fds) }.getOrDefault(emptyList()) }
    val slot = "consult_target_$agent"
    var target by remember { mutableStateOf(choices.firstOrNull { it.id == prefs.getString(slot, null) }) }
    var question by remember { mutableStateOf(original.take(600)) }
    var phase by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var raw by remember { mutableStateOf("") }
    var local by remember { mutableStateOf("") }
    val idle = phase.isEmpty()
    val dest = target
    AlertDialog(properties = TypedDialog, onDismissRequest = { open = false }, title = { Text("请其他 AI 补充") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (raw.isEmpty() && idle) {
                if (choices.isEmpty()) Text("请先在「本机 → AI 模型与接入 → 网页版」登录网页并通过检测，或配置 API 密钥。")
                for (choice in choices) {
                    TextButton(onClick = { target = choice; error = "" }) {
                        Text((if (choice == dest) "✓ " else "") + choice.label)
                    }
                }
                OutlinedTextField(question, { question = it.take(600); error = "" }, label = { Text("仅发送以下问题 · 可修改") }, maxLines = 6)
                if (original.length > 600) Text("原问题较长，已截取前 600 字，请核对。")
                Text("不附带历史、人设和文件。对方可能保存问题，API 可能收费。此处仅记住选择，每次发送前仍需确认。",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (dest != null) Text(dest.label + " · " + android.net.Uri.parse(dest.url).host + " " + dest.model)
            if (!idle) Text(phase)
            if (local.isNotBlank()) {
                Text("本地智能体整理", style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(local) }
            }
            if (raw.isNotEmpty()) {
                Text("外部参考 · 最多显示 6000 字", style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(raw) }
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        } },
        confirmButton = {
            if (dest != null && idle && raw.isEmpty()) TextButton(enabled = question.isNotBlank(), onClick = {
                val exact = question
                if (Router.sensitiveHit(prefs, exact) != null) {
                    error = "含敏感词，请删除后发送。"
                } else {
                    phase = "正在询问…"
                    error = ""
                    scope.launch {
                        try {
                            val ref = withContext(Dispatchers.IO) {
                                check(Characters.activeId(prefs) == agent && AgentModel.fileName(Characters.providerOf(fds, agent)) == model)
                                ensureActive()
                                consult(fds, dest, ConsultRequest(agent, model, dest.id, exact)).take(6000).also { check(it.isNotBlank()) }
                            }
                            prefs.edit().putString(slot, dest.id).apply()
                            raw = ref
                            phase = "本地智能体正在整理…"
                            local = withContext(Dispatchers.IO) {
                                val file = app.fds.local.LocalModels.list(fds).first { it.name == model }
                                val style = PersonaStore(Characters.personaPrefs(fds, agent)).style
                                fds.core.localLlm.explainReference(file.absolutePath, style, exact, ref)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            error = if (raw.isEmpty()) "未取得回复，请检查连接和登录状态。未自动改用其他服务。" else "本地整理未完成，可查看参考原文。"
                        } finally { phase = "" }
                    }
                }
            }) { Text("仅本次发送") }
        },
        dismissButton = { TextButton(onClick = { open = false }) {
            Text(if (!idle) "关闭（请求可能已发出）" else if (raw.isNotBlank()) "完成" else "取消")
        } })
}