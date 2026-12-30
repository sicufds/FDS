package app.fds

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Info
import app.fds.core.ai.Providers
import app.fds.local.GgufInfo
import app.fds.local.LocalModels

/**
 * “模型”页：FDS 用的所有 AI 都在这一页。
 *  - 干活用哪个：钥匙（云端 API）/ 网页版（自己的账号）/ 本地模型，三选一。
 *  - 下面三块分别管理这三种 AI；再下面是语音（隐私在“设置 → 我的”）。
 */
@Composable
fun ModelScreen(core: FdsCore, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var source by remember { mutableStateOf(prefs.getString("ai_source", "cloud") ?: "cloud") }
    var tick by remember { mutableStateOf(0) }
    val confirm = rememberConfirm()
    var panel by remember { mutableStateOf("") }          // 当前打开的弹层：add / web / local / ext / voice
    var editing by remember { mutableStateOf("") }        // 正在展开编辑的那家
    fun modelPrefOf(id: String) = if (id == "deepseek") "model" else "model_$id"
    fun refresh() { source = prefs.getString("ai_source", "cloud") ?: "cloud"; tick++ }
    fun use(id: String) { source = id; prefs.edit().putString("ai_source", id).apply(); GptChan.sync(prefs) }

    tick.let { }
    val keyed = Providers.ALL.filter { core.keyVault.hasKey(Providers.slot(it.id)) }
    val mainId = prefs.getString("provider", "deepseek") ?: "deepseek"
    val mainP = Providers.byId(mainId)
    val mainModel = prefs.getString(modelPrefOf(mainId), mainP.defaultModel) ?: mainP.defaultModel
    val site = prefs.getString("web_site", "") ?: ""
    val siteName = if (site.isBlank()) "" else WebBrains.name(context, site)
    val webReady = site.isNotBlank() && WebBrains.ready(context, site)
    val localName = LocalModels.selectedName(context)

    // 正在用的是谁
    val (heroName, heroDetail, ready) = when (source) {
        "cloud" -> Triple(mainP.name.substringBefore("（"), mainModel, core.keyVault.hasKey(Providers.slot(mainId)))
        "web" -> Triple(if (siteName.isBlank()) "网页版" else siteName, "使用您的账号", webReady)
        else -> Triple(localName ?: "本地模型", "在本机运行，不联网", localName != null)
    }
    val hint = when {
        ready && source == "cloud" -> "任务、悬浮球、定时任务均使用该模型"
        ready -> "任务和悬浮球使用该模型。定时任务仅支持云端密钥，" + (if (core.keyVault.hasKey(Providers.slot(mainId))) "使用 " + mainP.name.substringBefore("（") + "，按云端用量计费" else "当前未配置，无法运行")
        source == "cloud" -> "没有密钥，请在下方「接入新的 AI」中添加"
        source == "web" -> "未设置，请在下方「网页版」中选择网站并登录"
        else -> "未导入模型，请在下方「本地模型」中导入"
    }

    Column(
        modifier = Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ---- 顶栏 ----
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.padding(end = 4.dp)) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.KeyboardArrowLeft, contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("AI 模型", style = MaterialTheme.typography.headlineSmall)
                Text("选择当前使用的 AI，其余作为备用", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // ---- 正在使用 ----
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(heroName, 52)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text("使用中", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f))
                        Text(heroName, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(heroDetail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(ready)
                    Text((if (ready) "可用 · " else "不可用 · ") + hint, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(start = 8.dp))
                }
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((id, label) in listOf("cloud" to "云端密钥", "web" to "网页版", "local" to "本地")) {
                            val on = source == id
                            Surface(shape = Round.button,
                                color = if (on) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                                modifier = Modifier.weight(1f).clickable { use(id) }) {
                                Text(label, style = MaterialTheme.typography.labelLarge,
                                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(vertical = 10.dp))
                            }
                        }
                    }
                }
            }
        }

        // ---- 云端（钥匙） ----
        GroupLabel("云端 AI", if (keyed.isEmpty()) "" else "已接入 " + keyed.size + " 家")
        Group {
            keyed.forEachIndexed { n, p ->
                if (n > 0) RowDivider()
                val isMain = p.id == mainId
                val model = prefs.getString(modelPrefOf(p.id), p.defaultModel) ?: p.defaultModel
                SettingRow(p.name.substringBefore("（"), model, avatar = p.name,
                    badge = if (isMain) "主力" else null, chevron = if (editing == p.id) "⌄" else "›") {
                    editing = if (editing == p.id) "" else p.id
                }
                androidx.compose.animation.AnimatedVisibility(editing == p.id) {
                    Column(Modifier.padding(start = 70.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        var m by remember(p.id) { mutableStateOf(model) }
                        fun pickModel(v: String) { m = v; prefs.edit().putString(modelPrefOf(p.id), v.trim()).apply() }
                        // 点一下就能选模型：常用的 + 从服务商读到的全部；不用用户知道模型名
                        var fetched by remember(p.id) { mutableStateOf<List<String>>(emptyList()) }
                        var fetchMsg by remember(p.id) { mutableStateOf("") }
                        val labels = Providers.suggested(p.id).toMap()
                        val options = (Providers.suggested(p.id).map { it.first } + fetched).distinct()
                        Text("选择模型", style = MaterialTheme.typography.labelLarge)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (o in options.take(40)) {
                                val on = o == m.trim()
                                Surface(shape = Round.button,
                                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth().clickable { pickModel(o) }) {
                                    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                        Text(o, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                            color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                                        labels[o]?.let { Text(it, style = MaterialTheme.typography.labelMedium,
                                            color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary) }
                                    }
                                }
                            }
                        }
                        if (p.openAiStyle) TextButton(onClick = {
                            fetchMsg = "正在读取…"
                            val ui = Handler(Looper.getMainLooper())
                            Thread {
                                val r = runCatching { Providers.fetchModels(p, core.keyVault.load(Providers.slot(p.id)) ?: error("没有密钥")) }
                                ui.post {
                                    r.onSuccess { fetched = it; fetchMsg = "共 " + it.size + " 个模型" + if (it.size > 40) "，仅显示前 40 个，其余可手动填写" else "" }
                                        .onFailure { fetchMsg = it.message ?: "读取失败，请手动填写" }
                                }
                            }.start()
                        }) { Text("从服务商读取全部模型") }
                        if (fetchMsg.isNotBlank()) Text(fetchMsg, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(m, { pickModel(it) },
                            label = { Text("或手动填写模型名称") }, singleLine = false, maxLines = 2, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!isMain || source != "cloud") Button(onClick = {
                                prefs.edit().putString("provider", p.id).putString("ai_source", "cloud").apply()
                                GptChan.sync(prefs); editing = ""; refresh()
                            }) { Text("使用") }
                            TextButton(onClick = { confirm.ask("删除 ${p.name.substringBefore("（")} 的密钥？", "删除后需重新粘贴才能使用。") { core.keyVault.clear(Providers.slot(p.id)); editing = ""; refresh() } }) { Text("删除密钥") }
                        }
                    }
                }
            }
            if (keyed.isNotEmpty()) RowDivider()
            SettingRow("接入新的 AI", "包含免费服务和按用量计费的服务", icon = androidx.compose.material.icons.Icons.Outlined.Add) { panel = "add" }
            RowDivider()
            SettingRow("自定义接口", "高级 · 任何兼容 OpenAI 格式的服务", icon = androidx.compose.material.icons.Icons.Outlined.Build) { panel = "custom" }
        }

        // ---- 其他接入方式 ----
        GroupLabel("其他接入方式", "")
        Group {
            SettingRow("网页版", if (siteName.isBlank()) "未选择网站 · 使用您的账号，无需密钥" else siteName + if (webReady) " · 检测通过" else " · 未检测",
                icon = androidx.compose.material.icons.Icons.Outlined.Search, badge = if (source == "web") "使用中" else null) { panel = "web" }
            RowDivider()
            SettingRow("本地模型", if (!app.fds.local.LocalLlm.installed(context)) "需先安装「本地模型插件」" else (localName ?: "未导入 · 在本机运行，不联网"),
                icon = androidx.compose.material.icons.Icons.Outlined.Lock, badge = if (source == "local") "使用中" else null) { panel = "local" }
        }

        // ---- 附加能力 ----
        GroupLabel("附加能力", "")
        Group {
            SettingRow("看图、画图、识别物体", "为 AI 配置专用模型", icon = androidx.compose.material.icons.Icons.Outlined.Star) { panel = "ext" }
            RowDivider()
            SettingRow("语音", "语音输入说明", icon = androidx.compose.material.icons.Icons.Outlined.Face) { panel = "voice" }
        }
        Text("AI 团队和 AI 议会将自动使用已接入的服务。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 24.dp))
    }

    PopPanel(panel == "add", { panel = "" }) {
        // 现在没有能用的 AI：接好就直接用它，不用再点一次「使用它」
        val first = remember { !ready }
        AiSetupCard(core, startOpen = true, title = "接入 AI", makeCurrent = first, bare = true) { id ->
            refresh(); panel = ""
            done(context, "已接入" + Providers.byId(id).name.substringBefore("（") + if (first) "，使用中" else "。点击名称可切换")
        }
    }
    PopPanel(panel == "web", { panel = ""; refresh() }) {
        PanelTitle("网页版")
        Text("FDS 在独立悬浮窗中打开 AI 网站，自动输入问题并读取回答。使用您自己的账号和会员，不另行收费。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        WebSitesPanel { refresh() }
    }
    CustomApiRow(core, panel == "custom", { panel = "" }) { refresh() }
    PopPanel(panel == "local", { panel = ""; refresh() }) {
        LocalPluginCard()
        LocalModelsCard(core) { refresh() }
    }
    PopPanel(panel == "ext", { panel = "" }) { ExtAbilityCard(core) }
    PopPanel(panel == "voice", { panel = "" }) {
        // 1.9.191：离线语音识别已移除（省约 31MB）
        androidx.compose.material3.Text("语音输入请使用输入法的语音功能；悬浮球使用系统语音识别。\nFDS 不再内置离线识别模型，此前下载的模型已自动删除。",
            modifier = androidx.compose.ui.Modifier.padding(20.dp))
    }
}

// ================= 统一的小部件：分组、行、头像 =================

@Composable
private fun GroupLabel(title: String, trailing: String) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        if (trailing.isNotBlank()) Text(trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()) {
        Column { content() }
    }
}

@Composable
private fun RowDivider() {
    androidx.compose.material3.HorizontalDivider(Modifier.padding(start = 70.dp), thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

@Composable
private fun SettingRow(title: String, subtitle: String, avatar: String? = null,
                       icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
                       badge: String? = null, chevron: String = "›", onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 16.dp, vertical = 12.dp)) {
        if (avatar != null) Avatar(avatar, 40) else IconBadge(icon ?: androidx.compose.material.icons.Icons.Outlined.Info)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (badge != null) Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.padding(start = 8.dp)) {
                    Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        androidx.compose.material3.Icon(if (chevron == "⌄") androidx.compose.material.icons.Icons.Outlined.KeyboardArrowDown else androidx.compose.material.icons.Icons.Outlined.KeyboardArrowRight,
            contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * 每家 AI 一个稳定的几何图案（按名字算出来，同一家永远一样）：
 * 底色圆 + 一个主形（圆/三角/菱形/六边形/方形）+ 一圈小点或一道弧，用同一系的两种深浅色。
 */
@Composable
private fun Avatar(name: String, size: Int) {
    val palette = listOf(0xFF7C8CFF, 0xFF2BC4A8, 0xFFF29A5B, 0xFFB98BF2, 0xFF4FB3F0, 0xFFF07A9A, 0xFF9CC46A)
    val h = name.hashCode()
    val c = androidx.compose.ui.graphics.Color(palette[Math.floorMod(h, palette.size)])
    val shape = Math.floorMod(h / 7, 5)
    val accent = Math.floorMod(h / 41, 3)
    val turn = Math.floorMod(h / 211, 4) * 15f
    androidx.compose.foundation.Canvas(Modifier.size(size.dp)) {
        val r = this.size.minDimension / 2f
        val ctr = center
        drawCircle(c.copy(alpha = 0.16f), r)
        fun poly(n: Int, rr: Float, rot: Float): androidx.compose.ui.graphics.Path = androidx.compose.ui.graphics.Path().apply {
            for (k in 0 until n) {
                val a = Math.toRadians((rot + k * 360.0 / n) - 90.0)
                val x = ctr.x + rr * Math.cos(a).toFloat(); val y = ctr.y + rr * Math.sin(a).toFloat()
                if (k == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        val main = r * 0.46f
        when (shape) {
            0 -> drawCircle(c, main * 0.85f, ctr)
            1 -> drawPath(poly(3, main * 1.05f, turn), c)
            2 -> drawPath(poly(4, main, 0f), c)
            3 -> drawPath(poly(6, main * 0.95f, turn), c)
            else -> drawPath(poly(4, main, 45f), c)
        }
        val soft = c.copy(alpha = 0.55f)
        when (accent) {
            0 -> for (k in 0 until 6) {     // 一圈小点
                val a = Math.toRadians(turn + k * 60.0)
                drawCircle(soft, r * 0.07f, androidx.compose.ui.geometry.Offset(ctr.x + r * 0.78f * Math.cos(a).toFloat(), ctr.y + r * 0.78f * Math.sin(a).toFloat()))
            }
            1 -> drawArc(soft, 200f + turn, 140f, false,     // 一道弧
                topLeft = androidx.compose.ui.geometry.Offset(ctr.x - r * 0.78f, ctr.y - r * 0.78f),
                size = androidx.compose.ui.geometry.Size(r * 1.56f, r * 1.56f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = r * 0.09f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            else -> drawCircle(soft, r * 0.78f, ctr, style = androidx.compose.ui.graphics.drawscope.Stroke(width = r * 0.05f))   // 细外环
        }
        drawCircle(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f), main * 0.18f, ctr)   // 中心一点亮
    }
}

@Composable
private fun IconBadge(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), modifier = Modifier.size(40.dp)) {
        androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun StatusDot(ok: Boolean) {
    Surface(shape = androidx.compose.foundation.shape.CircleShape,
        color = if (ok) androidx.compose.ui.graphics.Color(0xFF2EB67D) else MaterialTheme.colorScheme.error,
        modifier = Modifier.size(8.dp)) { }
}

/** 自定义接口（任何兼容 OpenAI 格式的服务）：给懂行的人，收在弹窗里。 */
@Composable
private fun CustomApiRow(core: FdsCore, open: Boolean, close: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    PopPanel(open, { close() }) {
        PanelTitle("自定义接口")
        var url by remember { mutableStateOf(prefs.getString("custom_url", "") ?: "") }
        var key by remember { mutableStateOf("") }
        var model by remember { mutableStateOf(prefs.getString("model_custom", "") ?: "") }
        val has = core.keyVault.hasKey(Providers.slot(Providers.CUSTOM))
        OutlinedTextField(url, { url = it }, label = { Text("接口地址（https://…/v1 或完整的 …/chat/completions）") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it }, label = { Text(if (has) "密钥（已保存，留空则不修改）" else "密钥") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(model, { model = it }, label = { Text("模型名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("AI 操作手机时，模型必须支持「工具调用」。", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = url.isNotBlank() && model.isNotBlank() && (has || key.isNotBlank()), onClick = {
                if (key.isNotBlank()) core.keyVault.save(key.trim(), Providers.slot(Providers.CUSTOM))
                prefs.edit().putString("custom_url", url.trim()).putString("model_custom", model.trim())
                    .putString("provider", Providers.CUSTOM).putString("ai_source", "cloud").apply()
                GptChan.sync(prefs)
                close()
                onChanged()
            }) { Text("保存并设为主模型") }
            val confirm = rememberConfirm()
            if (has) TextButton(onClick = { confirm.ask("删除自定义接口的密钥？", "删除后需重新填写才能使用。") { core.keyVault.clear(Providers.slot(Providers.CUSTOM)); close(); onChanged() } }) { Text("删除") }
        }
    }
}

/** 本地模型：卡片上只显示用的是哪个，导入、切换、删除都在弹窗里。 */
@Composable
private fun LocalModelsCard(core: FdsCore, onChanged: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var files by remember { mutableStateOf(LocalModels.list(context)) }
    var selected by remember { mutableStateOf(LocalModels.selectedName(context)) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            busy = true
            msg = "正在导入…模型文件较大，请勿退出 FDS。"
            val ui = Handler(Looper.getMainLooper())
            Thread {
                val error = LocalModels.import(context, uri) { bytes ->
                    if ((bytes shr 20) % 16L == 0L) ui.post { msg = "已复制 " + (bytes shr 20) + " MB…" }
                }
                ui.post {
                    busy = false
                    files = LocalModels.list(context)
                    msg = error ?: "导入完成，点击「设为默认」选择该模型。"
                }
            }.start()
        }
    }

    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { open = true }) {
            Column(Modifier.weight(1f)) {
                TitleInfo("本地模型", "下载或导入 GGUF 模型，在本机进行推理。为智能体选择本地模型后，可在其设置中训练回答偏好。")
                Text(selected?.let { "默认本地模型：$it" } ?: "未导入", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("管理", color = MaterialTheme.colorScheme.primary)
        }
    }
    PopPanel(open, { open = false }) {
        PanelTitle("本地模型")
        StarterDownload(files, busy) {
            files = LocalModels.list(context)
            msg = "下载完成并通过校验，点击「设为默认」选择该模型。"
        }
        for (f in files) {
            val arch = remember(f.name) { GgufInfo.architecture(f) }
            Text(f.name + "（" + (f.length() shr 20) + " MB）", style = MaterialTheme.typography.bodyMedium)
            Text(
                if (GgufInfo.isKnownOk(arch)) "类型：$arch ✓ 可用"
                else "类型：" + (arch ?: "未知") + "（内置引擎可能不支持，强行加载可能异常退出）",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected == f.name) {
                    Text("✓ 默认本地模型", color = MaterialTheme.colorScheme.primary)
                    if (prefs.getString("ai_source", "cloud") != "local") TextButton(onClick = {
                        prefs.edit().putString("ai_source", "local").apply(); GptChan.sync(prefs); msg = "已切换为本地模型"; onChanged()
                    }) { Text("设为当前 AI") }
                } else {
                    TextButton(onClick = {
                        selected = f.name
                        LocalModels.select(context, f.name)
                        // 卸载要等组件回话，最长 20 秒：不能占着界面
                        Thread { try { core.localLlm.unload() } catch (_: Exception) { } }.start()
                        msg = if (prefs.getString("ai_source", "cloud") == "local") "已更换本地模型" else "已设为默认本地模型。当前使用的仍是其他 AI，如需改用，请点击「设为当前 AI」"
                        onChanged()
                    }) { Text("设为默认") }
                }
                val removeModel = rememberConfirm()
                TextButton(onClick = {
                    removeModel.ask("删除本地模型？", f.name + "\n使用该模型的智能体将暂停本地回答，偏好数据保留。") {
                        core.localLlm.unload()
                        LocalModels.delete(context, f.name)
                        files = LocalModels.list(context)
                        selected = LocalModels.selectedName(context)
                        msg = if (f.exists()) "删除失败，请稍后重试" else "已删除模型"
                        onChanged()
                    }
                }) { Text("删除") }
            }
        }
        var force by remember { mutableStateOf(prefs.getBoolean("local_force", false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("加载未识别的模型类型（可能异常退出）", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = force, onCheckedChange = { force = it; prefs.edit().putBoolean("local_force", it).apply() })
        }
        Button(enabled = !busy, onClick = { picker.launch("*/*") }, modifier = Modifier.fillMaxWidth()) { Text("导入模型文件（.gguf）") }
        TextButton(onClick = { msg = "正在卸载…"; Thread { val ok = try { core.localLlm.unload(); true } catch (_: Exception) { false }; Handler(Looper.getMainLooper()).post { msg = if (ok) "已从内存卸载模型" else "卸载失败，请稍后重试" } }.start() }) { Text("从内存卸载") }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
        Text("模型越大，速度越慢、内存占用越高；首次使用需加载数十秒。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 隐私：聊天走哪、敏感词、精简历史。从“设置 → 我的 → 隐私”打开。 */
@Composable
fun PrivacyPanel(open: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var sensBlock by remember { mutableStateOf(prefs.getBoolean("sens_block", true)) }
    var chatRoute by remember { mutableStateOf(prefs.getString("chat_route", "cloud") ?: "cloud") }
    val routeName = mapOf("cloud" to "云端", "auto" to "自动分流", "local" to "本地")
    PopPanel(open, onDismiss) {
        PanelTitle("隐私")
        Text("每次向云端发送内容时，日志会记录接收方和字数；被拦截的内容会记录为「已拦截，未上传」。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("对话使用的模型", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((id, label) in routeName) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable {
                    chatRoute = id; prefs.edit().putString("chat_route", id).apply()
                }) {
                    RadioButton(selected = chatRoute == id, onClick = { chatRoute = id; prefs.edit().putString("chat_route", id).apply() })
                    Text(label)
                }
            }
        }
        Text("云端效果最佳；本地不联网、不产生费用，但能力有限；自动分流：已导入本地模型时，对话使用本地模型。操作手机的任务按「执行任务使用的 AI」设置处理。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("敏感内容不直接上传（对话改用本地模型；没有本地模型或属于操作任务时先请求确认）", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = sensBlock, onCheckedChange = { sensBlock = it; prefs.edit().putBoolean("sens_block", it).apply() })
        }
        var condense by remember { mutableStateOf(prefs.getBoolean("condense", true)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("发送至云端前精简较早的对话（节省 token）", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = condense, onCheckedChange = { condense = it; prefs.edit().putBoolean("condense", it).apply() })
        }
        var agendaOn by remember { mutableStateOf(prefs.getBoolean(TimeSense.KEY_AGENDA, false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("向 AI 提供近期日程（未来 12 小时，仅含时间和标题，需日历权限）", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = agendaOn, onCheckedChange = { agendaOn = it; prefs.edit().putBoolean(TimeSense.KEY_AGENDA, it).apply() })
        }
        var wordsText by remember { mutableStateOf(app.fds.privacy.Router.words(prefs).joinToString("、")) }
        var saved by remember { mutableStateOf("") }
        OutlinedTextField(wordsText, { wordsText = it; saved = "" }, label = { Text("敏感词（以顿号或逗号分隔）") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                app.fds.privacy.Router.saveWords(prefs, wordsText.split('\n', ',', '，', '、').map { it.trim() }.filter { it.isNotEmpty() })
                saved = "已保存"
            }) { Text("保存敏感词") }
            TextButton(onClick = {
                prefs.edit().remove("sens_words").apply()
                wordsText = app.fds.privacy.Router.DEFAULT_WORDS.joinToString("、")
                saved = "已恢复默认"
            }) { Text("恢复默认") }
            if (saved.isNotEmpty()) Text(saved, style = MaterialTheme.typography.bodySmall)
        }
    }
}

