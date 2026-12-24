package app.fds

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import app.fds.assistant.SkinRegistry
import androidx.compose.ui.unit.dp

private fun addMessage(result: MemoryStore.AddResult): String = when (result) {
    MemoryStore.AddResult.OK -> ""
    MemoryStore.AddResult.DUPLICATE -> "已经有这一条了"
    MemoryStore.AddResult.TOO_LONG -> "太长了，请控制在 200 字以内"
    MemoryStore.AddResult.EMPTY -> "内容是空的"
    MemoryStore.AddResult.SENSITIVE -> "看起来像密码或卡号，不能记"
    MemoryStore.AddResult.RATE_LIMITED -> "添加太频繁，请稍后再试"
    MemoryStore.AddResult.FULL -> "已经满了，请先删掉一些"
    MemoryStore.AddResult.SAVE_FAILED -> "这次记住了，但没能存到手机上（可能存储满了），重启后会丢"
}

/** Memory page: iron rules (only the user can change them) and facts (the AI may add and forget them). */
@Composable
fun MemoryScreen(memory: MemoryStore, onBack: () -> Unit) {
    var version by remember { mutableStateOf(0) }
    var ruleInput by remember { mutableStateOf("") }
    var factInput by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val rules = remember(version) { memory.rules() }
    val facts = remember(version) { memory.facts() }

    Column(
        modifier = Modifier
            .systemBarsPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("记忆", style = MaterialTheme.typography.headlineSmall)
        Button(onClick = onBack) { Text("返回") }
        if (message.isNotEmpty()) Text(message)

        Text("铁律（绝对不忘）", style = MaterialTheme.typography.titleMedium)
        Text(
            "你写下的规则，AI 每次都必须遵守，AI 自己不能改、不能删，只有你能。",
            style = MaterialTheme.typography.bodySmall
        )
        if (rules.isEmpty()) Text("（还没有）", style = MaterialTheme.typography.bodySmall)
        for (r in rules) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(r.text, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    memory.delete(r.id)
                    version++
                }) { Text("删除") }
            }
        }
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = ruleInput,
            onValueChange = { ruleInput = it },
            label = { Text("新增一条铁律，例如：不要碰任何支付页面") }
        )
        Button(
            enabled = ruleInput.isNotBlank(),
            onClick = {
                val result = memory.addRule(ruleInput)
                message = addMessage(result)
                if (result == MemoryStore.AddResult.OK) ruleInput = ""
                version++
            }
        ) { Text("添加铁律") }

        Text("长期记忆", style = MaterialTheme.typography.titleMedium)
        Text(
            "你的习惯和偏好。AI 会自己记，每条都标了是谁记的，你随时可以删。",
            style = MaterialTheme.typography.bodySmall
        )
        if (facts.isEmpty()) Text("（还没有）", style = MaterialTheme.typography.bodySmall)
        for (f in facts) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    f.text + (if (f.source == "ai") "（AI 记的）" else "（你添加的）"),
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    memory.delete(f.id)
                    version++
                }) { Text("删除") }
            }
        }
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = factInput,
            onValueChange = { factInput = it },
            label = { Text("手动添加一条，例如：我常用夸克浏览器") }
        )
        Button(
            enabled = factInput.isNotBlank(),
            onClick = {
                val result = memory.addFactByUser(factInput)
                message = addMessage(result)
                if (result == MemoryStore.AddResult.OK) factInput = ""
                version++
            }
        ) { Text("添加记忆") }
    }
}

/** 角色列表：切换、新建、删除。每个角色有自己的记忆和聊天记录，铁律共用。 */
@Composable
fun CharactersPanel(app: FdsApp, onChanged: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { app.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var tick by remember { mutableStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val active = remember(tick) { Characters.activeId(prefs) }
    val ids = remember(tick) { Characters.ids(prefs) }

    Text("我的角色", style = MaterialTheme.typography.titleMedium)
    Text(
        "每个角色有自己的记忆和聊天记录，互不相通；你亲手写的铁律所有角色共用。名字、称呼、说话方式在下面改，改的是当前角色。新角色暂时用露米的形象。",
        style = MaterialTheme.typography.bodySmall
    )
    for (id in ids) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Text(
                Characters.nameOf(context, id) + if (id == active) "（当前）" else "",
                modifier = Modifier.weight(1f)
            )
            if (id != active) {
                TextButton(onClick = {
                    if (Characters.switch(app, id)) {
                        tick++
                        onChanged()
                    } else {
                        android.widget.Toast.makeText(context, "任务进行中，先停止任务再切换", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) { Text("切换") }
                if (id != Characters.DEFAULT_ID) TextButton(onClick = { deleting = id }) { Text("删除") }
            }
        }
    }
    Button(onClick = { creating = true }) { Text("新建角色") }

    if (creating) {
        var newName by remember { mutableStateOf("") }
        var inherit by remember { mutableStateOf(false) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("新建角色") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("名字") }, singleLine = true)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = inherit, onCheckedChange = { inherit = it })
                        Text("带一份露米的记忆过去", modifier = Modifier.padding(start = 4.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = Characters.create(context, prefs, newName, inherit)
                    creating = false
                    if (id == null) {
                        android.widget.Toast.makeText(context, "最多 " + Characters.MAX_CHARACTERS + " 个角色", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        tick++
                    }
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消") } }
        )
    }

    val del = deleting
    if (del != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除「" + Characters.nameOf(context, del) + "」？") },
            text = { Text("它的记忆、聊天记录和人设会一起删除，不能恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    Characters.delete(context, prefs, del)
                    deleting = null
                    tick++
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }
        )
    }
}

/** Character page: name, how it addresses you, and its speaking style. */
@Composable
fun PersonaScreen(persona: PersonaStore, characters: @Composable () -> Unit = {}, onBack: () -> Unit) {
    var name by remember { mutableStateOf(persona.name) }
    var callUser by remember { mutableStateOf(persona.callUser) }
    var style by remember { mutableStateOf(persona.style) }
    var saved by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .systemBarsPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("角色", style = MaterialTheme.typography.headlineSmall)
        Button(onClick = onBack) { Text("返回") }
        characters()
        Text("当前角色的人设", style = MaterialTheme.typography.titleMedium)
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var avatarMsg by remember { mutableStateOf("") }
        val avatarPick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                avatarMsg = if (LumiImages.importSquare(ctx, uri)) "头像换好了" else "这张图读不了，换一张试试"
                Avatar.clearCache()
            }
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PersonaAvatar("idle", 64.dp)
            Column(Modifier.weight(1f)) {
                Text("头像", style = MaterialTheme.typography.titleSmall)
                Text("对话、行动页和各页顶上都用它。选一张图，会从中间裁成圆形。", style = MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(onClick = { avatarPick.launch("image/*") }) { Text("换头像") }
                    if (LumiImages.hasCustom(ctx, LumiImages.AVATAR) || Avatar.version.value < 0) TextButton(onClick = {
                        LumiImages.clear(ctx, LumiImages.AVATAR); Avatar.clearCache(); avatarMsg = "恢复成默认形象了"
                    }) { Text("用默认") }
                }
                if (avatarMsg.isNotEmpty()) Text(avatarMsg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        Text(
            "这里只写 AI 的名字、性格和说话方式。做事的规矩（工作原则、遇到情况怎么反应、边界）由 FDS 固定加上，不用写也改不了，不会被改坏。",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = name,
            onValueChange = { name = it },
            label = { Text("名字") },
            singleLine = true
        )
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = callUser,
            onValueChange = { callUser = it },
            label = { Text("称呼你为") },
            singleLine = true
        )
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = style,
            onValueChange = { style = it },
            label = { Text("性格和说话风格（身份、喜好、情绪、口头禅……）") },
            minLines = 5
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                // Was the style left at its default (following the name)? Then keep it following.
                val keepDefault = persona.styleIsDefault &&
                    style == PersonaStore.defaultStyleFor(persona.displayName)
                persona.name = name
                persona.callUser = callUser
                if (keepDefault) persona.resetStyle() else persona.style = style
                style = persona.style
                saved = "已保存，下一次任务开始生效"
            }) { Text("保存") }
            TextButton(onClick = {
                persona.reset()
                name = persona.name
                callUser = persona.callUser
                style = persona.style
                saved = "已恢复默认"
            }) { Text("恢复默认") }
        }
        if (saved.isNotEmpty()) Text(saved)
        AppearanceSection()
    }
}

private val STATE_LABELS = listOf(
    "idle" to "待机", "thinking" to "思考", "working" to "工作", "done" to "完成",
    "welcome" to "欢迎", "listening" to "倾听", "waiting" to "等待", "error" to "出错",
    "sleep" to "休眠", "peek" to "偷看", "poked" to "被点击", "held" to "被拿起",
    "stomp" to "生气跺脚", "scared" to "害怕", "blush" to "脸红", "success" to "成功",
    "happy" to "表情：开心", "tsun" to "表情：傲娇", "curious" to "表情：好奇",
    "confused" to "表情：疑惑", "shy" to "表情：害羞", "proud" to "表情：得意",
    "worried" to "表情：担心", "sleepy" to "表情：困倦", "angry" to "表情：生气",
    "surprised" to "表情：惊讶", "sad" to "表情：难过", "helpless" to "表情：无奈"
)

/** Restarts the floating assistant (if it is on) so a new look or picture shows up. */
private fun restartBall(context: Context) {
    val prefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    if (!prefs.getBoolean("ball", false) || !Settings.canDrawOverlays(context)) return
    context.stopService(Intent(context, FloatingBallService::class.java))
    context.startForegroundService(Intent(context, FloatingBallService::class.java))
}

@Composable
private fun AppearanceSection() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var skin by remember {
        mutableStateOf(prefs.getString("skin", SkinRegistry.DEFAULT_ID) ?: SkinRegistry.DEFAULT_ID)
    }
    var pending by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    var showAll by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && pending.isNotEmpty()) {
            if (LumiImages.import(context, uri, pending)) {
                restartBall(context)
                msg = "已更换，悬浮助手已刷新"
            } else {
                msg = "这张图片读不了，换一张试试"
            }
            refresh++
        }
    }

    Text("悬浮助手的外观", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (id in SkinRegistry.ids()) {
            val name = when (id) {
                "lumi" -> "${PersonaStore.shown}"
                "ball" -> "小球"
                else -> id
            }
            if (id == skin) {
                Button(onClick = { }) { Text("✓ $name") }
            } else {
                TextButton(onClick = {
                    skin = id
                    prefs.edit().putString("skin", id).apply()
                    restartBall(context)
                    msg = "已切换"
                }) { Text(name) }
            }
        }
    }
    Text(
        "换${PersonaStore.shown}的图：点“换图”从相册里选。建议用背景透明的 PNG；图片只保存在手机里。",
        style = MaterialTheme.typography.bodySmall
    )
    for ((key, label) in (if (showAll) STATE_LABELS else STATE_LABELS.take(4))) {
        val custom = remember(refresh) { LumiImages.hasCustom(context, key) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label + if (custom) "（自定义）" else "（默认）", modifier = Modifier.padding(top = 12.dp))
            TextButton(onClick = {
                pending = key
                picker.launch("image/*")
            }) { Text("换图") }
            if (custom) {
                TextButton(onClick = {
                    LumiImages.clear(context, key)
                    restartBall(context)
                    msg = "已恢复默认"
                    refresh++
                }) { Text("恢复") }
            }
        }
    }
    TextButton(onClick = { showAll = !showAll }) {
        Text(if (showAll) "收起" else "展开全部状态和表情图（共 ${STATE_LABELS.size} 张）")
    }
    Text("用图生成全套形象", style = MaterialTheme.typography.titleMedium)
    Text(PetStudio.REQUIREMENTS, style = MaterialTheme.typography.bodySmall)
    var refN by remember { mutableStateOf(PetStudio.refCount(context)) }
    var svc by remember { mutableStateOf("openai") }
    val vault = remember { app.fds.core.ai.KeyVault(context) }
    val multi = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            val n = PetStudio.setRefs(context, uris)
            refN = n
            msg = if (n > 0) "已收到 $n 张参考图" else "这些图片读不了，换一批试试"
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { multi.launch("image/*") }) { Text(if (refN > 0) "重新选参考图（现有 $refN 张）" else "选参考图（最多 4 张）") }
        if (refN > 0) TextButton(onClick = { PetStudio.clearRefs(context); refN = 0 }) { Text("清除") }
    }
    Text("用哪家画（用你自己在“设置”里填好的 Key）：", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, name) in listOf("openai" to "OpenAI（能透明背景）", "gemini" to "Google Gemini")) {
            if (id == svc) Button(onClick = { }) { Text("✓ $name") }
            else TextButton(onClick = { svc = id }) { Text(name) }
        }
    }
    Text(
        "会画 ${PetStudio.POSES.size} 张，按服务商计费（OpenAI 大约每张几毛到一块多人民币）。第一张“待机”先画，后面的都照它画，所以长相更一致。画完自动替换，不满意可在上面逐张“换图/恢复”。",
        style = MaterialTheme.typography.bodySmall
    )
    if (PetStudio.running) {
        Text(PetStudio.progress)
        TextButton(onClick = { PetStudio.cancel() }) { Text("取消（已画好的保留）") }
    } else {
        Button(onClick = {
            val k = vault.load(app.fds.core.ai.Providers.slot(svc))
            if (refN <= 0) msg = "先选参考图"
            else if (k.isNullOrBlank()) msg = "还没有这家的 Key：到“设置”里选这个服务商并粘贴 Key"
            else {
                msg = ""
                PetStudio.start(context, svc, k) { restartBall(context) }
            }
        }) { Text("开始生成") }
        if (PetStudio.progress.isNotEmpty()) Text(PetStudio.progress)
    }
    if (msg.isNotEmpty()) Text(msg)
}
