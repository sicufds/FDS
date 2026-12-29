package app.fds

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.fds.tools.ext.ExtModels

/**
 * 模型页「外接能力」：给 AI 接上它自己没有的本事——看图。
 * 钥匙加密存在手机上，AI 看不到。
 */
@Composable
fun ExtAbilityCard(core: FdsCore) {
    FdsCard {
        TitleInfo("外接能力", "为 AI 接入额外能力。主模型不支持看图时，可接入看图模型。每次发送图片前均需确认。")
        ExtSection(core, "看图", ExtModels.SLOT_VISION, ExtModels.K_URL, ExtModels.K_MODEL, "ext_vision_preset", ExtModels.PRESETS,
            "生成图片后自动检查布局与重叠问题，修正后交付")
    }
}

@Composable
private fun ExtSection(
    core: FdsCore, title: String, slot: String, kUrl: String, kModel: String?, kPreset: String,
    presets: List<ExtModels.Preset>, hint: String, keyOptional: Boolean = false
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var open by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    tick.let { }
    val first = presets.first()
    var preset by remember { mutableStateOf(prefs.getString(kPreset, first.id) ?: first.id) }
    var url by remember { mutableStateOf(prefs.getString(kUrl, "").orEmpty().ifEmpty { first.url }) }
    var model by remember { mutableStateOf(kModel?.let { prefs.getString(it, "").orEmpty() }.orEmpty().ifEmpty { first.model }) }
    var key by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val savedUrl = prefs.getString(kUrl, "").orEmpty()
    val ready = savedUrl.isNotBlank() && (keyOptional || core.keyVault.hasKey(slot)) && (kModel == null || !prefs.getString(kModel, "").isNullOrBlank())

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { open = !open }) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(if (ready) "已接入" + (kModel?.let { " · " + prefs.getString(it, "") } ?: "") else "未接入（点击设置）",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(if (open) "收起" else "设置", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
    if (!open) return
    Column(verticalArrangement = Arrangement.spacedBy(dp6())) {
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (presets.size > 1) { for (p in presets) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable {
                preset = p.id; if (p.url.isNotEmpty()) { url = p.url; model = p.model }
            }) {
                RadioButton(selected = preset == p.id, onClick = { preset = p.id; if (p.url.isNotEmpty()) { url = p.url; model = p.model } })
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.bodyMedium)
                    Text(p.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } } else Text(presets.first().note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(url, { url = it.trim() }, label = { Text("接口地址") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (kModel != null) OutlinedTextField(model, { model = it.trim() }, label = { Text("模型名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it.trim() }, label = {
            Text(if (core.keyVault.hasKey(slot)) "密钥（已保存，留空则不修改）" else if (keyOptional) "密钥（可选）" else "密钥（API Key）")
        }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(dp6())) {
            Button(onClick = {
                if (url.isBlank() || (kModel != null && model.isBlank())) {
                    msg = if (kModel != null) "请填写地址和模型名称" else "请填写地址"
                } else {
                    if (key.isNotBlank()) core.keyVault.save(key, slot)
                    if (!keyOptional && !core.keyVault.hasKey(slot)) {
                        msg = "请填写密钥"
                    } else {
                        val e = prefs.edit().putString(kUrl, url).putString(kPreset, preset)
                        if (kModel != null) e.putString(kModel, model)
                        e.apply()
                        key = ""; msg = "已保存"; tick++
                    }
                }
            }) { Text("保存") }
            if (savedUrl.isNotBlank() || core.keyVault.hasKey(slot)) TextButton(onClick = {
                core.keyVault.clear(slot); prefs.edit().remove(kUrl).apply(); msg = "已断开"; tick++
            }) { Text("断开") }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

private fun dp6() = androidx.compose.ui.unit.Dp(6f)
