package app.fds.mcp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.LocalSkin
import app.fds.ProtectSelf
import app.fds.SkinButton
import app.fds.SkinCard
import app.fds.SkinLine
import app.fds.SkinLink
import app.fds.SkinPage
import app.fds.SkinSection
import app.fds.SkinSwitch
import app.fds.SkinText
import app.fds.Type
import app.fds.update.SensitiveConfirm
import app.fds.update.SensitivePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置 → 插件与扩展 → 外部服务。只有用户能加、能删、能关。 */
@Composable
internal fun McpPage(onBack: () -> Unit) {
    val c = LocalContext.current; val version by McpBook.changes.collectAsState()
    val list = remember(version) { McpBook.list(c) }
    var add by remember { mutableStateOf(false) }; var open by remember { mutableStateOf("") }
    SkinPage("外部服务", onBack, bottom = { Row { SkinButton("添加服务", Modifier.weight(1f)) { add = true } } }) {
        Text("连接基于 MCP 的第三方服务后，可在对话中直接使用其工具。服务地址和令牌请从该服务的网站获取。", Modifier.padding(top = 4.dp, bottom = 14.dp), style = Type.body)
        if (list.isNotEmpty()) SkinCard { list.forEachIndexed { n, s -> SkinLink(s.title, s.host, if (s.on) "${s.tools.size} 个工具" else "已关闭", first = n == 0) { open = s.id } } }
    }
    if (add) AddPage { id -> add = false; if (id != null) open = id }
    list.firstOrNull { it.id == open }?.let { s -> ServerPage(s) { open = "" } }
}

@Composable
private fun AddPage(onDone: (String?) -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }; var token by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    SkinPage("添加服务", { onDone(null) }, bottom = { Row { SkinButton(if (busy) "正在连接…" else "连接", Modifier.weight(1f), enabled = !busy && url.isNotBlank()) {
        val w = McpBook.wrong(url); if (w != null) { note = w; return@SkinButton }
        busy = true; note = ""
        scope.launch { val r = withContext(Dispatchers.IO) { try { McpBook.add(c, url, token) to "" } catch (e: Exception) { null to (e.message ?: "连接失败") } }
            busy = false; note = r.second; r.first?.let { onDone(it.id) } }
    } } }) {
        ProtectSelf()
        if (note.isNotEmpty()) Text(note, Modifier.padding(bottom = 10.dp), style = Type.bodyStrong, color = Color(s.blocked))
        OutlinedTextField(url, { url = it.trim().take(1000) }, Modifier.fillMaxWidth(), label = { Text("服务地址") }, placeholder = { Text("https://…/mcp") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(token, { token = it.replace("\n", "").take(4000) }, Modifier.fillMaxWidth(), label = { Text("令牌（可选）") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Text("地址和令牌加密保存在本机，仅发送至该服务。暂不支持需要网页登录的服务。", Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
        Text("请仅连接可信的服务：智能体使用其工具时，会将授权窗口中列出的内容发送至该服务。", Modifier.padding(top = 8.dp), style = Type.small, color = Color(s.muted))
    }
}

@Composable
private fun ServerPage(v: McpBook.Server, onBack: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val scope = rememberCoroutineScope()
    var note by remember(v.id) { mutableStateOf("") }; var busy by remember(v.id) { mutableStateOf(false) }
    SkinPage(v.title, onBack) {
        ProtectSelf()
        Text(v.host, Modifier.padding(top = 4.dp, bottom = 14.dp), style = Type.body)
        SkinCard {
            SkinSwitch("允许 AI 使用", "关闭后智能体无法使用其工具。开启时，每次使用仍按智能体的信任级别确认", v.on, first = true) { on -> McpBook.put(c, v.id, on) }
            SkinLink("更新工具", if (busy) "正在读取…" else "服务新增工具或更新说明后使用", arrow = false) { if (!busy) { busy = true; note = ""
                scope.launch { note = withContext(Dispatchers.IO) { try { "已更新，共 ${McpBook.refresh(c, v.id).tools.size} 个工具" } catch (e: Exception) { e.message ?: "更新失败" } }; busy = false } } }
        }
        if (note.isNotEmpty()) Text(note, Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
        SkinSection("可用工具", "说明由服务提供。涉及付款和密码的工具不予列出，也无法使用。") { SkinCard { v.tools.forEachIndexed { n, t -> if (n > 0) SkinLine()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) { Text(t.name, style = Type.bodyStrong); if (t.about.isNotEmpty()) Text(t.about.replace(Regex("\\s+"), " ").take(120), Modifier.padding(top = 2.dp), style = Type.small, color = Color(s.muted)) } } } }
        Spacer(Modifier.height(12.dp))
        SkinText("删除服务", s.blocked) { SensitiveConfirm.request(SensitivePolicy.OPTIONAL, c, "删除「${v.title}」", "地址和令牌将一并删除，可重新添加。", { McpBook.remove(c, v.id); "已删除" }) { if (it == "已删除") onBack() else note = it } }
    }
}
