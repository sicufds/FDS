package app.fds.modules

import app.fds.TypedDialog
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import app.fds.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * 模块签名者信任的界面契约（Claude 负责界面，安全主管的 ModuleTrustStore 实现）。
 * 界面不解析公钥、不判定信任；导入和撤销都由内核做本人验证（SensitiveConfirm）。
 */
interface ModuleTrust {
    enum class Source { OFFICIAL, LOCAL, THIRD_PARTY }
    data class Signer(
        val keyId: String, val label: String, val fingerprintHex: String, val source: Source,
        val allowedModuleIds: List<String>, val addedAt: Long, val moduleCount: Int, val revocable: Boolean
    )
    /** 导入前的预览：内核解析后给的可信展示数据。 */
    data class Preview(val token: String, val fingerprintHex: String, val warning: String?)

    val ready: Boolean
    fun signers(): List<Signer>
    /** 只解析不登记；失败返回 null（理由在 onError）。 */
    fun preview(publicKeyText: String, onError: (String) -> Unit): Preview?
    /** 登记：内核重新校验并弹本人验证。 */
    fun add(context: Context, preview: Preview, label: String, allowedModuleIds: List<String>, onResult: (String) -> Unit)
    /** 撤销：它签的模块全部立即停用。 */
    fun revoke(context: Context, keyId: String, onResult: (String) -> Unit)

    object Off : ModuleTrust {
        override val ready = false
        override fun signers() = emptyList<Signer>()
        override fun preview(publicKeyText: String, onError: (String) -> Unit): Preview? { onError("未启用"); return null }
        override fun add(context: Context, preview: Preview, label: String, allowedModuleIds: List<String>, onResult: (String) -> Unit) = onResult("未启用")
        override fun revoke(context: Context, keyId: String, onResult: (String) -> Unit) = onResult("未启用")
    }

    companion object {
        val current: ModuleTrust get() = if (ModuleHost.initialized) ModuleHost else Off
    }
}

object TrustView {
    private val ID = Regex("^fds[.][a-z][a-z0-9-]*([.][a-z][a-z0-9-]*)*$")
    private val OFFICIAL_PREFIX = "fds.official."

    /** 64 位十六进制指纹 → 每 4 位一组、每 4 组一行，方便念和核对。不合法原样返回。 */
    fun fingerprint(hex: String): String {
        val h = hex.lowercase()
        if (!Regex("^[0-9a-f]{64}$").matches(h)) return hex
        return h.chunked(4).chunked(4).joinToString("\n") { it.joinToString(" ") }
    }
    /** 允许的模块 ID：逗号/空格/换行分隔，支持末尾 .* 表示前缀。返回 (合法列表, 错误)。 */
    fun parseIds(text: String): Pair<List<String>, String?> {
        val raw = text.split(Regex("[\\s,，、]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (raw.isEmpty()) return emptyList<String>() to "至少填一个模块 ID"
        if (raw.size > 32) return emptyList<String>() to "最多 32 个"
        for (r in raw) {
            val base = r.removeSuffix(".*")
            if (!ID.matches(base) || base.length > 64) return emptyList<String>() to "格式不对：$r"
            if (base == "fds" || base.startsWith(OFFICIAL_PREFIX) || base == "fds.official") return emptyList<String>() to "不能占用官方模块：$r"
            if (r.endsWith(".*") && base.count { it == '.' } < 2) return emptyList<String>() to "前缀太宽，至少到第二段：$r"
        }
        return raw to null
    }
    fun source(s: ModuleTrust.Source) = when (s) {
        ModuleTrust.Source.OFFICIAL -> "FDS 官方"
        ModuleTrust.Source.LOCAL -> "本机（你自己做的）"
        ModuleTrust.Source.THIRD_PARTY -> "第三方开发者"
    }
}

/** 签名者管理：看指纹、导入开发者公钥、撤销。 */
@Composable
fun ModuleTrustSection(t: ModuleTrust = ModuleTrust.current) {
    val ctx = LocalContext.current
    var ver by remember { mutableStateOf(0) }
    val list = remember(ver) { t.signers() }
    var msg by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var askRevoke by remember { mutableStateOf<ModuleTrust.Signer?>(null) }
    Text("信任的作者", style = MaterialTheme.typography.titleMedium)
    if (!t.ready) {
        Text("未启用。以后在这里导入其他开发者的公钥，核对指纹后就能装他们做的资料模块。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Text("签名只证明模块是谁做的、没被改过，不会给它任何权限。", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (s in list) Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s.label, style = MaterialTheme.typography.titleSmall)
            Text(TrustView.source(s.source) + " · " + s.moduleCount + " 个模块", style = MaterialTheme.typography.labelSmall)
            SelectionContainer { Text(TrustView.fingerprint(s.fingerprintHex), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            if (s.allowedModuleIds.isNotEmpty()) Text("可签的模块：" + s.allowedModuleIds.joinToString("、"), style = MaterialTheme.typography.bodySmall)
            if (s.revocable) TextButton(onClick = { askRevoke = s }) { Text("撤销信任", color = MaterialTheme.colorScheme.error) }
        }
    }
    OutlinedButton(onClick = { adding = true }) { Text("添加作者") }
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

    askRevoke?.let { s ->
        AlertDialog(onDismissRequest = { askRevoke = null }, title = { Text("撤销对「" + s.label + "」的信任？") },
            text = { Text("它签的 " + s.moduleCount + " 个模块会立刻停用。以后要用得重新导入并核对指纹。") },
            confirmButton = { TextButton(onClick = { askRevoke = null; t.revoke(ctx, s.keyId) { r -> msg = r; ver++ } }) { Text("撤销", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { askRevoke = null }) { Text("取消") } })
    }
    if (adding) {
        var key by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        var ids by remember { mutableStateOf("") }
        var pv by remember { mutableStateOf<ModuleTrust.Preview?>(null) }
        var err by remember { mutableStateOf("") }
        var checked by remember { mutableStateOf(false) }
        AlertDialog(properties = TypedDialog, onDismissRequest = { adding = false }, title = { Text("添加作者") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pv == null) {
                    OutlinedTextField(key, { key = it; err = "" }, label = { Text("粘贴公钥") }, minLines = 3)
                    Text("只从开发者自己的主页或仓库复制。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("请和开发者公布的指纹逐组核对：", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text(TrustView.fingerprint(pv!!.fingerprintHex), fontFamily = FontFamily.Monospace) }
                    pv!!.warning?.let { w -> Text(w, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    OutlinedTextField(label, { label = it.take(40) }, label = { Text("给作者起个名字") }, singleLine = true)
                    OutlinedTextField(ids, { ids = it; err = "" }, label = { Text("允许它签的模块 ID（可用 xxx.* ）") })
                    Row { Checkbox(checked, { checked = it }); Text("我已核对指纹完全一致", style = MaterialTheme.typography.bodySmall) }
                }
                if (err.isNotEmpty()) Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(onClick = {
                val p = pv
                if (p == null) { pv = t.preview(key) { e -> err = e } }
                else {
                    val (list2, e) = TrustView.parseIds(ids)
                    when {
                        e != null -> err = e
                        label.isBlank() -> err = "请填名字"
                        !checked -> err = "请先核对指纹"
                        else -> { adding = false; t.add(ctx, p, label.trim(), list2) { r -> msg = r; ver++ } }
                    }
                }
            }) { Text(if (pv == null) "下一步" else "验证并添加") } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("取消") } })
    }
}
