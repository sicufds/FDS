package app.fds

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fds.core.ai.Providers
import app.fds.core.ai.ApiParams
import app.fds.update.SensitiveConfirm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 聊天列表里一行要显示的东西（纯逻辑，有测试）。 */
object ChatList {
    data class Row(val id: String, val name: String, val preview: String, val time: Long?, val provider: String)

    fun preview(answer: String?): String =
        (answer ?: "").replace(Regex("\\s+"), " ").replace(Regex("[*`#|]"), "").trim().take(40).ifEmpty { "暂无对话" }

    /** 最近聊过的在前，没聊过的按原顺序放后面。 */
    fun sort(rows: List<Row>): List<Row> = rows.withIndex().sortedWith(compareByDescending<IndexedValue<Row>> { it.value.time ?: Long.MIN_VALUE }.thenBy { it.index }).map { it.value }

    fun timeText(t: Long?, now: Long = System.currentTimeMillis()): String {
        if (t == null) return ""
        // 按手机所在时区算同一天：以前按标准时间算，凌晨的消息会显示错
        fun day(x: Long) = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(x))
        return if (day(t) == day(now)) SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(t)) else if (day(t) == day(now - 86_400_000L)) "昨天" else SimpleDateFormat("M月d日", Locale.CHINA).format(Date(t))
    }
}

/**
 * 1.9.196：对话页的首页——像聊天软件一样的智能体列表。
 * 每个智能体有自己的人设、记忆、聊天记录、用哪家 AI、自己的工作区。点一下进入私聊，长按或点 ⋯ 改设置。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatListPage(busy: Boolean, onOpen: (String) -> Unit, onOpenGroup: (String) -> Unit = {}, more: @Composable () -> Unit = {}) {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var plusMenu by remember { mutableStateOf(false) }
    var newGroup by remember { mutableStateOf(false) }
    var breeding by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf<String?>(null) }
    val groups = remember(tick) { Groups.all(c) }
    var groupMenu by remember { mutableStateOf<String?>(null) }
    val pickGroup = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val gid = groupMenu; groupMenu = null
        if (uri != null && gid != null) AgentAvatars.set(c, "group_" + gid, uri)
    }
    val rows = remember(tick) {
        ChatList.sort(Characters.ids(prefs).map { id ->
            val store = try { ConversationStore(Characters.chatFile(c.filesDir, id)) } catch (e: Throwable) { null }
            val last = try { store?.view()?.lastOrNull() } catch (e: Throwable) { null }
            val p = Characters.providerOf(c, id)
            ChatList.Row(id, Characters.nameOf(c, id), ChatList.preview(last?.answer), last?.timeMs,
                when { p == null -> ""; Breed.isSmall(c, id) -> "小模型 · 第 " + Breed.version(c, id) + " 版"; AgentModel.local(p) -> "本地 · " + (AgentModel.fileName(p) ?: "需重新选择"); p == "web" -> "网页版"; p.startsWith("web:") -> WebBrains.name(c, p.removePrefix("web:")) + " 网页版"; else -> Providers.byId(p).name.substringBefore("（") })
        })
    }
    val sk = LocalSkin.current
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Spacer(Modifier.height(0.dp))
        SkinHead("智能体") {
            Box {
                IconTap(Glyph.plus, "新建智能体或群聊", Modifier.offset(x = 10.dp)) { plusMenu = true }
                DropdownMenu(plusMenu, { plusMenu = false }) {
                    DropdownMenuItem(text = { Text("新智能体") }, onClick = { plusMenu = false; creating = true })
                    DropdownMenuItem(text = { Text("创建自训练模型") }, onClick = { plusMenu = false; breeding = true })
                    DropdownMenuItem(text = { Text("新群聊") }, onClick = { plusMenu = false; newGroup = true })
                }
            }
        }
        var q by remember { mutableStateOf("") }
        val term = q.trim()
        val previews = remember(tick, groups) { groups.map { it to Groups.messages(c, it.id).lastOrNull() } }
        val matches = previews.filter { (g, last) ->
            g.name.contains(term, true) || ChatList.preview(last?.text).contains(term, true)
        }
        val chats = rows.filter { it.name.contains(term, true) || it.preview.contains(term, true) || it.provider.contains(term, true) }
        SkinSearch(q, "搜索名称、模型或最近消息") { q = it }
        if (busy) Text("任务正在执行，可打开当前执行任务的对话。", style = Type.small, color = Color(sk.muted))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (matches.isEmpty() && chats.isEmpty()) Text("没有匹配的对话", style = Type.body, color = Color(sk.muted))
            else SkinCard {
                matches.forEachIndexed { n, (g, last) ->
                    ChatRow(g.name, null, g.members.size.toString() + " 人 · " + (if (last == null) "暂无对话" else (if (last.from == "user") "我" else Characters.nameOf(c, last.from)) + "：" + ChatList.preview(last.text)),
                        ChatList.timeText(last?.time), n == 0, "群聊设置", { if (busy) done(c, "任务正在执行，请在完成或停止后打开群聊") else onOpenGroup(g.id) }, { groupMenu = g.id }) { AgentDot(g.name, 46, "group_" + g.id) }
                }
                chats.forEachIndexed { n, r ->
                    // 名字旁边的方块是信任级别
                    val level = remember(r.id, tick, editing) { CageAccess.effective(c, Principals.localId(r.id)) }
                    ChatRow(r.name, level, (if (r.provider.isNotEmpty()) r.provider + " · " else "") + r.preview, ChatList.timeText(r.time), n == 0 && matches.isEmpty(), "智能体设置",
                        { onOpen(r.id) }, { editing = r.id }) { RoleAvatar(r.id, r.name, 46) }
                }
            }
            Spacer(Modifier.height(20.dp))
            if (term.isEmpty()) { more(); Spacer(Modifier.height(20.dp)) }
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var tpl by remember { mutableStateOf("blank") }
        var persona by remember { mutableStateOf("") }
        fun fill(x: AgentTemplates.T) = (x.style + "\n" + x.skill).trim()
        var model by remember { mutableStateOf<String?>(null) }
        var picking by remember { mutableStateOf(false) }
        val providers = remember(picking) { Providers.ALL.filter {
            (c.applicationContext as FdsApp).core.keyVault.hasKey(Providers.slot(it.id))
        }.map { it.id } }
        fun display(v: String?): String = when {
            v == null -> "跟随默认"
            AgentModel.local(v) -> AgentModel.fileName(v) ?: "本地模型"
            v == "web" -> "默认网页"
            v.startsWith("web:") -> WebBrains.name(c, v.removePrefix("web:"))
            else -> Providers.ALL.firstOrNull { it.id == v }?.name ?: v
        }
        if (picking) AgentModelPicker(model, providers, ::display, { picking = false }) {
            model = it
            picking = false
        } else AlertDialog(properties = TypedDialog, onDismissRequest = { creating = false }, title = { Text("新智能体") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it.take(30) }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                // 最重要的是“用哪个 AI”：做成显眼的大按钮
                androidx.compose.material3.Surface(shape = Round.button,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).clickable { picking = true }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("选择 AI", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text(display(model), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("支持云端密钥、网页版和本地模型", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Text("更换 ›", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                    }
                }
                Text("权限：默认为 C 级「仅对话」，仅支持对话和运行隔离代码。创建后可在「权限」中调整。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                Text("角色设定", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 14.dp))
                OutlinedTextField(persona, { persona = it.take(2000); if (AgentTemplates.byId(tpl).let { t -> fill(t) != persona }) tpl = "blank" },
                    placeholder = { Text("描述角色的身份、表达方式和专长。可留空，后续补充。") },
                    minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                Text("可选择示例并修改：", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (x in AgentTemplates.ALL.filter { it.id != "blank" }) androidx.compose.material3.AssistChip(
                        onClick = { tpl = x.id; persona = fill(x) }, label = { Text(x.name) })
                }
            } },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                val id = Characters.create(c, prefs, name, false)
                if (id != null) {
                    Characters.setProvider(c, id, model)
                    val x = AgentTemplates.byId(tpl)
                    val ps = PersonaStore(Characters.personaPrefs(c, id))
                    if (tpl != "blank" && fill(x) == persona.trim()) {
                        // 原样用了示范：连同语气、长短、主动程度一起带上
                        if (x.style.isNotEmpty()) ps.style = x.style
                        ps.skill = x.skill; ps.tone = x.tone; ps.length = x.length; ps.initiative = x.initiative
                    } else if (persona.isNotBlank()) ps.style = persona.trim()
                }
                creating = false; tick++
                if (id != null) editing = id
            }) { Text("创建") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消") } })
    }
    if (newGroup) {
        var gname by remember { mutableStateOf("") }
        val picked = remember { mutableStateListOf<String>() }
        AlertDialog(properties = TypedDialog, onDismissRequest = { newGroup = false }, title = { Text("新群聊") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(gname, { gname = it.take(30) }, label = { Text("群名") }, singleLine = true)
                Text("选择成员。第一位为主持人；参与回复的智能体越多，模型用量可能越高。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                for (r in rows) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(r.id in picked, { on -> if (on) picked.add(r.id) else picked.remove(r.id) })
                    Text(r.name + (if (picked.firstOrNull() == r.id) "（主持）" else ""))
                }
            } },
            confirmButton = { TextButton(enabled = picked.size >= 2, onClick = {
                Groups.create(c, gname.ifBlank { picked.joinToString("、") { Characters.nameOf(c, it) }.take(20) }, picked.toList())
                newGroup = false; tick++
            }) { Text("创建") } },
            dismissButton = { TextButton(onClick = { newGroup = false }) { Text("取消") } })
    }
    val confirm = rememberConfirm()
    groupMenu?.let { gid ->
        AlertDialog(onDismissRequest = { groupMenu = null }, title = { Text(Groups.all(c).firstOrNull { it.id == gid }?.name ?: "群聊") },
            text = { Column {
                TextButton(onClick = { pickGroup.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("更换群头像") }
                if (AgentAvatars.has(c, "group_" + gid)) TextButton(onClick = { AgentAvatars.clear(c, "group_" + gid); groupMenu = null }) { Text("恢复默认头像") }
                TextButton(onClick = { confirm.ask("删除这个群聊？", "群聊记录将一并删除，无法恢复。群内智能体不受影响。") { Groups.delete(c, gid); AgentAvatars.clear(c, "group_" + gid); groupMenu = null; tick++ } }) {
                    Text("删除群聊", color = MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(onClick = { groupMenu = null }) { Text("关闭") } })
    }
    editing?.let { id -> PopPanel(visible = true, onDismiss = { editing = null; tick++ }) { AgentSettings(id) { editing = null; tick++ } } }
    room?.let { id -> SmallModelRoom(id) { room = null; tick++ } }
    if (breeding) {
        var bname by remember { mutableStateOf("") }
        var base by remember { mutableStateOf<String?>(null) }
        var pickingBase by remember { mutableStateOf(false) }
        var warn by remember { mutableStateOf("") }
        if (pickingBase) AgentModelPicker(base, emptyList(), { v -> AgentModel.fileName(v) ?: "选择本地模型" }, { pickingBase = false }) { v ->
            pickingBase = false
            if (AgentModel.local(v)) { base = v; warn = "" } else warn = "仅支持本地模型（千问 0.5B / 1.5B 等）"
        } else AlertDialog(properties = TypedDialog, onDismissRequest = { breeding = false }, title = { Text("创建自训练模型") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("使用本地小模型创建独立角色，可导入语料进行训练，并逐版本迭代。仅供体验，能力有限。",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(bname, { bname = it.take(30) }, label = { Text("名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Surface(shape = Round.button, color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth().clickable { pickingBase = true }) {
                    Column(Modifier.padding(14.dp)) {
                        Text("底座模型", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(AgentModel.fileName(base) ?: "点击选择或下载", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("千问 0.5B 约 0.5 GB，1.5B 约 1.1 GB；也可导入 GGUF 文件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                if (warn.isNotBlank()) Text(warn, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(enabled = bname.isNotBlank() && base != null, onClick = {
                val id = Characters.create(c, prefs, bname, false)
                if (id != null) {
                    Characters.setProvider(c, id, base)
                    Breed.markSmall(c, id)
                    PersonaStore(Characters.personaPrefs(c, id)).style = "你叫" + bname.trim() + "。"
                }
                breeding = false; tick++
                if (id != null) room = id
            }) { Text("创建并进入训练中心") } },
            dismissButton = { TextButton(onClick = { breeding = false }) { Text("取消") } })
    }
}

@Composable
internal fun AgentDot(name: String, sizeDp: Int = 48, key: String? = null) {
    val c = LocalContext.current
    val ver = AgentAvatars.version.intValue
    val img = remember(key, ver) { key?.let { AgentAvatars.load(c, it) }?.asImageBitmap() }
    if (img != null) {
        androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.size(sizeDp.dp).clip(CircleShape))
        return
    }
    // 默认头像是几何图形，见 docs/DESIGN.md 第 6 节
    val k = remember(key, name) { faceOf(c, key ?: name) }
    val (back, front) = FACES[k]
    androidx.compose.foundation.Canvas(Modifier.size(sizeDp.dp).clip(CircleShape).background(Color(back))) {
        val u = size.width / 44f; val f = Color(front)
        fun box(x: Float, y: Float, w: Float, h: Float) = drawRect(f, androidx.compose.ui.geometry.Offset(x * u, y * u), androidx.compose.ui.geometry.Size(w * u, h * u))
        fun shape(vararg p: Float) = drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(p[0] * u, p[1] * u); for (n in 2 until p.size step 2) lineTo(p[n] * u, p[n + 1] * u); close() }, f)
        fun dot(x: Float, y: Float, r: Float) = drawCircle(f, r * u, androidx.compose.ui.geometry.Offset(x * u, y * u))
        when (k) {
            0 -> { box(9f, 12f, 17f, 6f); box(9f, 20f, 26f, 6f); box(9f, 28f, 12f, 6f) }
            1 -> { shape(10f, 34f, 10f, 10f, 20f, 10f); shape(24f, 10f, 34f, 10f, 34f, 34f) }
            2 -> { drawArc(f, 180f, 180f, true, androidx.compose.ui.geometry.Offset(8 * u, 16 * u), androidx.compose.ui.geometry.Size(28 * u, 28 * u)); shape(22f, 6f, 27f, 11f, 22f, 16f, 17f, 11f) }
            3 -> { dot(17f, 25f, 9f); dot(30f, 15f, 5f) }
            4 -> { shape(22f, 9f, 36f, 33f, 8f, 33f) }
            else -> { box(10f, 10f, 11f, 11f); box(23f, 23f, 11f, 11f); dot(28.5f, 15.5f, 5.5f); dot(15.5f, 28.5f, 5.5f) }
        }
    }
}

/** 每个智能体分到的图形：按顺序轮着来，分到后就记住，不会因为删了别人而变。 */
internal fun faceOf(c: Context, key: String): Int {
    val p = c.getSharedPreferences("fds_faces", Context.MODE_PRIVATE)
    p.getInt(key, -1).let { if (it >= 0) return it % FACES.size }
    val n = p.all.size % FACES.size
    p.edit().putInt(key, n).apply()
    return n
}

private val FACES = listOf(0xFF1F6F78 to 0xFFCDEFF0, 0xFF3557A6 to 0xFFD5E1FF, 0xFFA8476B to 0xFFFFD9E4, 0xFF5B6B2A to 0xFFE8F1BF, 0xFF8A5A2B to 0xFFFBE3C4, 0xFF5E4A8C to 0xFFE4DAFA)

/** 私聊里的头像：换过图就用用户的图；自带的角色用它原来的形象，其余用几何头像。 */
@Composable
internal fun RoleAvatar(id: String, name: String, sizeDp: Int, state: String = "idle") {
    val c = LocalContext.current; val ver = AgentAvatars.version.intValue
    val own = remember(id, ver) { AgentAvatars.has(c, id) }
    if (id == Characters.DEFAULT_ID && !own) PersonaAvatar(state, sizeDp.dp, null) else AgentDot(name, sizeDp, id)
}

/** 对话列表的一行。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(name: String, level: app.fds.core.cage.CageNetworkPolicy.Level?, note: String, time: String, first: Boolean, more: String, onOpen: () -> Unit, onMore: () -> Unit, avatar: @Composable () -> Unit) {
    val s = LocalSkin.current
    if (!first) SkinLine()
    Row(Modifier.fillMaxWidth().combinedClickable(onLongClick = onMore, onClick = onOpen).heightIn(min = 78.dp).padding(start = 16.dp, end = 2.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        avatar()
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(name, Modifier.weight(1f, fill = false), style = Type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (level != null) LevelIcon(level, size = 15)
                }
                Text(time, Modifier.padding(start = 8.dp), style = Type.small, color = Color(s.muted))
            }
            Text(note, style = Type.small, color = Color(s.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconTap(Glyph.more, more, color = s.muted, onClick = onMore)
    }
}

/** 1.9.201：智能体设置改成 QQ 式列表——每行一项，点进去再改；改了就自动保存，没有「保存」按钮。 */
@Composable
fun AgentSettings(id: String, onDone: () -> Unit) {
    val c = LocalContext.current
    val app = c.applicationContext as FdsApp
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val pp = remember(id) { Characters.personaPrefs(c, id) }
    val ps = remember(id) { PersonaStore(pp) }
    var name by remember(id) { mutableStateOf(ps.name) }
    var tone by remember(id) { mutableStateOf(ps.tone) }
    var len by remember(id) { mutableStateOf(ps.length) }
    var init by remember(id) { mutableStateOf(ps.initiative) }
    var style by remember(id) { mutableStateOf(ps.style) }
    var custom by remember(id) { mutableStateOf(ps.customSystem) }
    var skill by remember(id) { mutableStateOf(ps.skill) }
    var prov by remember(id) { mutableStateOf(Characters.providerOf(c, id)) }
    val keyed = remember { Providers.ALL.filter { app.core.keyVault.hasKey(Providers.slot(it.id)) } }
    var msg by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) msg = if (AgentAvatars.set(c, id, uri)) "头像已更换" else "该图片无法读取，请更换图片"
    }
    var kbVer by remember { mutableStateOf(0) }
    val kbNow = KbImport.of(id); val kbSeen = KbImport.version.intValue
    val pickKb = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> KbImport.start(c, id, uris) }
    var sheet by remember { mutableStateOf("") }  // name / ai / habit / style / custom / delete
    fun apply() {
        if (id == Characters.activeId(prefs)) try { app.core.persona.useCharacter(c, id) } catch (e: Throwable) { }
    }
    fun provName(p: String?) = when { p == null -> "跟随默认"; AgentModel.local(p) -> "本地 · " + (AgentModel.fileName(p) ?: "需重新选择"); p == "web" -> "网页版（跟随默认网站）"; p.startsWith("web:") -> "网页版 · " + WebBrains.name(c, p.removePrefix("web:")); else -> Providers.ALL.firstOrNull { it.id == p }?.name?.substringBefore("（") ?: p }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { RoleAvatar(id, name, 56) }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(provName(prov), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onDone) { Text("完成") }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        SetRow("头像", if (AgentAvatars.version.intValue >= 0 && AgentAvatars.has(c, id)) "自定义图片" else "默认") { sheet = "avatar" }
        SetRow("名称", name) { sheet = "name" }
        if (Breed.isSmall(c, id)) {
            SetRow("训练中心", "导入语料、训练、更换版本 · 第 " + Breed.version(c, id) + " 版") { sheet = "room" }
            if (sheet == "room") SmallModelRoom(id) { sheet = ""; prov = Characters.providerOf(c, id) }
        }
        SetRow("AI 模型", provName(prov)) { sheet = "ai" }
        val learningModel = if (AgentModel.local(prov)) AgentModel.fileName(prov) else null
        if (learningModel != null) {
            SetRow("回答偏好", "在本机训练") { sheet = "learn" }
            if (sheet == "learn") LearningDialog(id, learningModel, app.core.localLlm) { sheet = "" }
        }
        // 权限：和对话页顶部、AI 权限页是同一份设置
        val permission = remember(id, sheet) { CageAccess.summary(c, Principals.localId(id)) }
        SetRow("权限", permission) { sheet = "permission" }
        val duties = remember(id, sheet) { SocialDuties.list(c).filter { it.role == id } }
        SetRow("账号与任务", if (duties.isEmpty()) "分配账号 · 每日安排"
            else "${duties.map { it.account }.distinct().size} 个账号 · ${duties.count { it.enabled }} 项已启用") { sheet = "duties" }
        if (sheet == "permission") PrincipalPage(Principals.Principal(Principals.localId(id), name, false)) { sheet = "" }
        SetRow("对话偏好", Options.TONES[tone] + " · " + Options.LENGTHS[len] + " · " + Options.INITIATIVES[init]) { sheet = "habit" }
        SetRow("人设", style.ifBlank { "设定身份与性格" }) { sheet = "style" }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        SetRow("专长", skill.ifBlank { "设置擅长的任务" }) { sheet = "skill" }
        val kbFiles = remember(id, kbVer, kbSeen) { Knowledge.files(c, id) }
        SetRow("资料库", if (kbFiles.isEmpty()) "添加参考文件" else kbFiles.size.toString() + " 份资料") { sheet = "kb" }
        val exList = remember(id, kbVer) { Examples.all(c, id) }
        SetRow("范例", if (exList.isEmpty()) "收藏对话中的回答" else exList.size.toString() + " 段") { sheet = "ex" }
        var advanced by remember(id) { mutableStateOf(false) }
        SetRow("高级设置", if (advanced) "收起" else "开发者模式、工作区") { advanced = !advanced }
        if (advanced) {
        SetRow("开发者模式", if (ps.devMode) "已开启" else "关闭") { sheet = "custom" }
        val ws = Workspaces.assigned(c, Workspaces.agentOfCharacter(id))
        SetRow("工作区", ws?.removePrefix("/storage/emulated/0/") ?: "未创建，需要时将请求授权", null)
        }
        if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        if (advanced && id != Characters.DEFAULT_ID) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("删除这个智能体", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth().clickable { sheet = "delete" }.padding(horizontal = 16.dp, vertical = 14.dp))
        }
    }
    when (sheet) {
        "duties" -> DutyPanel(id) { sheet = "" }
        "name" -> {
            var v by remember { mutableStateOf(name) }
            AlertDialog(properties = TypedDialog, onDismissRequest = { sheet = "" }, title = { Text("名称") },
                text = { OutlinedTextField(v, { v = it.take(30) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
                confirmButton = { TextButton(onClick = {
                    name = v.trim().ifBlank { "智能体" }; pp.edit().putString("name", name).apply(); apply(); sheet = ""
                }) { Text("确定") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "avatar" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("头像") },
            text = { Column {
                TextButton(onClick = { sheet = ""; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("从相册选择") }
                if (AgentAvatars.has(c, id)) TextButton(onClick = { AgentAvatars.clear(c, id); sheet = "" }) { Text("恢复默认") }
            } },
            confirmButton = { TextButton(onClick = { sheet = "" }) { Text("关闭") } })
        "ai" -> AgentModelPicker(prov, keyed.map { it.id }, ::provName, { sheet = "" }) { value ->
            prov = value
            Characters.setProvider(c, id, value)
            apply()
            sheet = ""
        }
        "habit" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("表达与行为") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OptionRow("语气", Options.TONES, tone) { tone = it; ps.tone = it; apply() }
                OptionRow("回答长度", Options.LENGTHS, len) { len = it; ps.length = it; apply() }
                OptionRow("不确定时的处理方式", Options.INITIATIVES, init) { init = it; ps.initiative = it; apply() }
            } },
            confirmButton = { TextButton(onClick = { sheet = "" }) { Text("完成") } })
        "kb" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("资料库") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("添加笔记、范文、设定、说明书等文字资料，执行任务时将检索相关内容作为参考。资料仅保存在本机，相关片段会随任务发送至所用的 AI。",
                    style = MaterialTheme.typography.bodySmall)
                val list = remember(id, kbVer, kbSeen) { Knowledge.files(c, id) }
                for (f in list) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name + "（" + StorageUsage.human(f.length()) + "）", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { Knowledge.delete(c, id, f.name); kbVer++ }) { Text("移除") }
                }
                val kbMsg = kbNow?.let { if (it.running) "正在添加：第 " + (it.done + 1).coerceAtMost(it.total) + " 份，共 " + it.total + " 份…" else it.text }.orEmpty()
                if (kbMsg.isNotEmpty()) Text(kbMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            } },
            confirmButton = { if (kbNow?.running == true) TextButton(onClick = { KbImport.stop(id) }) { Text("停止") } else TextButton(onClick = { pickKb.launch(arrayOf("text/*", "application/json", "application/octet-stream", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation")) }) { Text("添加资料") } },
            dismissButton = { TextButton(onClick = { sheet = "" }) { Text("关闭") } })
        "ex" -> AlertDialog(properties = TypedDialog, onDismissRequest = { sheet = "" }, title = { Text("范例") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                var question by remember(id) { mutableStateOf("") }
                var answer by remember(id) { mutableStateOf("") }
                var notice by remember(id) { mutableStateOf("") }
                val samples = remember(id, kbVer) { Examples.all(c, id) }
                Text("已保存 ${samples.size} / ${Examples.MAX} 组。范例仅供回答参考，不改变模型权重。使用云端模型时，相关范例可能随请求发送至服务商。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(question, { question = it.take(Examples.MAX_Q) }, label = { Text("示例问题") },
                    maxLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(answer, { answer = it.take(Examples.MAX_A) }, label = { Text("期望的回答") },
                    maxLines = 6, modifier = Modifier.fillMaxWidth())
                Button(enabled = question.isNotBlank() && answer.isNotBlank() && samples.size < Examples.MAX, onClick = {
                    try {
                        if (Examples.add(c, id, question.trim(), answer.trim())) { question = ""; answer = ""; kbVer++; notice = "已保存到当前智能体" } else notice = Examples.FULL
                    } catch (_: Exception) { notice = "保存失败，请检查存储空间" }
                }) { Text("保存范例") }
                if (samples.size >= Examples.MAX) Text("范例数量已达上限，请先移除不需要的记录。")
                if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
                for (e in samples.reversed()) Column(Modifier.padding(top = 8.dp)) {
                    Text("问：" + e.q.take(60), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(e.a.take(120), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { Examples.remove(c, id, e.time); kbVer++ }) { Text("移除") }
                }
            } },
            confirmButton = { TextButton(onClick = { sheet = "" }) { Text("关闭") } })
        "skill" -> {
            var v by remember { mutableStateOf(skill) }
            AlertDialog(properties = TypedDialog, onDismissRequest = { sheet = "" }, title = { Text("专长") },
                text = { Column {
                    Text("设定 AI 执行任务的标准和方法，包括擅长领域、注意事项和期望结果。「人设」定义表达方式，「专长」定义执行能力。",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(v, { v = it.take(PersonaStore.MAX_SKILL) }, minLines = 6, maxLines = 14, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        placeholder = { Text("例：编写视频脚本时先提供 3 个开头供选择；每段不超过 50 字；结尾需有反转") })
                } },
                confirmButton = { TextButton(onClick = { skill = v; ps.skill = v; apply(); sheet = "" }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "style" -> {
            var v by remember { mutableStateOf(style) }
            AlertDialog(properties = TypedDialog, onDismissRequest = { sheet = "" }, title = { Text("人设") },
                text = { Column {
                    Text("设定身份、专长和表达方式。仅影响表达与行为，不能绕过 FDS 的安全规则。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(v, { v = it.take(PersonaStore.MAX_STYLE) }, minLines = 6, maxLines = 14, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                } },
                confirmButton = { TextButton(onClick = { style = v; pp.edit().putString("style", v).apply(); apply(); sheet = "" }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "custom" -> {
            var on by remember { mutableStateOf(ps.devMode) }
            var v by remember { mutableStateOf(ps.customSystem.ifBlank { ps.render() }) }
            var docs by remember { mutableStateOf(ps.toolsDoc) }
            var model by remember { mutableStateOf(ps.apiField("model")) }
            var temp by remember { mutableStateOf(ps.apiField("temperature")) }
            var topP by remember { mutableStateOf(ps.apiField("top_p")) }
            var maxT by remember { mutableStateOf(ps.apiField("max_tokens")) }
            var extra by remember { mutableStateOf(ps.apiField("extra")) }
            val pv = prov ?: (prefs.getString("provider", "deepseek") ?: "deepseek")
            val svc = if (AgentModel.local(pv) || pv == "web" || pv.startsWith("web:")) null else try { Providers.byId(pv) } catch (e: Throwable) { null }
            val probs = ApiParams.problems(temp, topP, maxT, extra, svc != null && !svc.openAiStyle)
            // 自定义服务的地址存在 custom_url，要显示实际会发到的域名
            val svcUrl = if (svc == null) "" else if (svc.id == Providers.CUSTOM)
                (try { Providers.chatUrl(prefs.getString("custom_url", "")?.trim().orEmpty()) } catch (e: Throwable) { "" }) else svc.url
            val svcHost = (try { java.net.URI(svcUrl).host } catch (e: Exception) { null }) ?: svcUrl.ifBlank { "未设置地址" }
            val dest = if (AgentModel.local(pv)) "本地推理，不使用云端 API 参数" else if (svc == null) "网页版" else svc.name.substringBefore("（") + "（" + svcHost + "），模型：" + model.ifBlank { "默认" }
            AlertDialog(properties = TypedDialog, onDismissRequest = { sheet = "" }, title = { Text("开发者模式") },
                text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用（自定义发送至 AI 的内容）", modifier = Modifier.weight(1f)); Switch(on, { on = it })
                    }
                    if (on) {
                        Text("系统提示词（已填入当前人设，可直接修改）", style = MaterialTheme.typography.labelLarge)
                        OutlinedTextField(v, { v = it.take(PersonaStore.MAX_CUSTOM) }, minLines = 5, maxLines = 12, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("附带 FDS 工具说明")
                                Text("关闭后仅发送您编写的提示词；工具仍可使用，但 AI 可能无法正确调用。权限不受影响。", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(docs, { docs = it })
                        }
                        Text("API 参数（留空则使用默认值）", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                        OutlinedTextField(model, { model = it.take(120) }, label = { Text("模型名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(temp, { temp = it.take(6) }, label = { Text("temperature") }, singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(topP, { topP = it.take(6) }, label = { Text("top_p") }, singleLine = true, modifier = Modifier.weight(1f))
                        }
                        OutlinedTextField(maxT, { maxT = it.take(8) }, label = { Text("最大输出 token") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(extra, { extra = it.take(4000) }, label = { Text("其他参数（JSON 格式，可选）") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
                        // 1.9.211：说清发到哪个服务、用哪个模型；参数不合法直接报错
                        Text(if (svc == null) "该智能体使用网页版：API 参数不生效，仅提示词生效。"
                            else "发送至：" + dest,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        for (x in probs) Text("• " + x, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                } },
                confirmButton = { TextButton(enabled = !on || probs.isEmpty(), onClick = {
                    sheet = ""
                    val text = v; val o = on; val d = docs
                    val fields = mapOf("model" to model, "temperature" to temp, "top_p" to topP, "max_tokens" to maxT, "extra" to extra)
                    SensitiveConfirm.request(c, "保存开发者模式",
                        "「" + name + "」" + (if (o) "启用后，将使用您配置的提示词和 API 参数，并发送至：" + dest else "恢复使用人设") + "。请确认由您本人操作。",
                        action = { ps.devMode = o; ps.customSystem = if (o) text else ""; ps.toolsDoc = d; fields.forEach { (k, x) -> ps.setApiField(k, x) }; "已保存" },
                        onResult = { r -> msg = "开发者模式：" + r; custom = ps.activeCustom; apply() })
                }) { Text("验证并保存") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "delete" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("删除「" + name + "」？") },
            text = { Text("聊天记录和人设将一并删除。" + remember { Groups.dropNote(Groups.all(c), id) { Characters.nameOf(c, it) } }) },
            confirmButton = { TextButton(onClick = {
                sheet = ""
                if (Characters.delete(c, prefs, id)) { AgentAvatars.clear(c, id); onDone() } else msg = "当前使用的智能体无法删除，请先切换至其他智能体"
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
    }
}

@Composable
private fun SetRow(title: String, value: String, onClick: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable { onClick() } else it }
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(1f).padding(start = 16.dp))
        if (onClick != null) { Spacer(Modifier.width(8.dp)); GlyphIcon(Glyph.next, LocalSkin.current.muted, 16) }
    }
}

@Composable
private fun OptionRow(title: String, opts: List<String>, sel: Int, onSel: (Int) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Column {
            opts.forEachIndexed { i, o -> Row(Modifier.fillMaxWidth().clickable { onSel(i) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(sel == i, { onSel(i) }); Text(o) } }
        }
    }
}
