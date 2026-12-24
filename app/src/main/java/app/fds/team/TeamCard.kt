package app.fds.team

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fds.*
import app.fds.core.ai.Providers

/** 一个岗位：叫什么、干什么、能不能空着、能用哪些 AI。 */
private class Seat(val role: String, val title: String, val duty: String, val detail: String, val emptyLabel: String, val cloudOnly: Boolean, val hasNote: Boolean)

private val SEATS = listOf(
    Seat(Team.ROLE_SUP, "主管", "拍板、检查", "先看任务，决定要不要叫研究员和编辑（不需要就跳过，省钱）。改代码的任务里，它先定好怎么改，执行员写完再由它检查，不合格自动返工。适合用最聪明的那家。", "空缺", false, false),
    Seat(Team.ROLE_RESEARCH, "研究员", "查资料", "只能联网搜索和计算，不能动手机。任务里有“查、搜、对比、最新、价格”这类需要时才上场。适合用便宜的。", "空缺", false, true),
    Seat(Team.ROLE_EXEC, "执行员", "动手做", "真正操作手机、用全部工具的那个。不指定就用你的主模型。只能用云端 AI。", "主模型", true, false),
    Seat(Team.ROLE_POLISH, "编辑", "把关回复", "不用任何工具，只核对结果、把最后的回复整理清楚。有实际操作的任务才上场。适合用便宜的。", "空缺", false, true)
)

/**
 * “AI 团队”：像一家小公司。主管在上，研究员、执行员、编辑在下。
 * 一键组队按你接了哪些 AI 自动安排；点某个岗位可以单独换人、写要求。
 */
@Composable
fun TeamCard(core: FdsCore, onModels: (() -> Unit)? = null) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var on by remember { mutableStateOf(Team.enabled(prefs)) }
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf("") }
    val connected = Providers.ALL.filter { it.id != Providers.CUSTOM && core.keyVault.hasKey(Providers.slot(it.id)) }
    val localOk = app.fds.local.LocalModels.selectedFile(context) != null
    val main = prefs.getString("provider", "deepseek") ?: "deepseek"
    val webReady = remember(tick) { WebBrains.readySites(context) }
    val hasWeb = webReady.isNotEmpty()

    fun nameOf(id: String): String = when (id) {
        "local" -> "本地模型"
        "web" -> "网页版"
        else -> Providers.ALL.firstOrNull { it.id == id }?.name?.substringBefore("（") ?: id
    }

    fun apply(p: TeamPresets.Preset) {
        val m = TeamPresets.assign(p, connected.map { it.id }, main, hasWeb)
        val e = prefs.edit()
        for ((role, id) in m) e.putString("team_$role", id)
        e.putBoolean("team_on", p != TeamPresets.Preset.SOLO)
        e.putBoolean(Council.PREF_ON, p == TeamPresets.Preset.COUNCIL)
        e.apply()
        on = p != TeamPresets.Preset.SOLO
        editing = ""
        tick++
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TitleInfo(
            "AI 团队",
            "把好几家 AI 组成一个小公司分工执行：主管拍板和检查，研究员查资料，执行员动手，编辑把关回复。" +
                "它们通过 FDS 的任务板交接，只看摘要。每多一个岗位就多花一点 token，所以默认只用一个人干。" +
                "所有岗位的权限都不会比执行员大，确认、护栏规则对谁都一样。"
        )
        if (connected.isEmpty() && !hasWeb) {
            Text("还没接任何 AI。先填一把钥匙，或者登录网页版并检测。有两家以上，组队效果最好。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            if (onModels != null) androidx.compose.material3.TextButton(onClick = onModels) { Text("去接入 AI 模型") }
        } else {
            Text("能用的 AI：" + (connected.map { it.name.substringBefore("（") } + webReady.map { it.second }).joinToString("、"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // 一键组队
        Text("一键组队", style = MaterialTheme.typography.titleSmall)
        for (p in TeamPresets.Preset.values()) {
            val current = when {
                !on -> p == TeamPresets.Preset.SOLO
                (p == TeamPresets.Preset.COUNCIL) != prefs.getBoolean(Council.PREF_ON, false) -> false
                else -> TeamPresets.assign(p, connected.map { it.id }, main, hasWeb).all { (r, id) -> Team.idOf(prefs, r) == id } && p != TeamPresets.Preset.SOLO
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { apply(p) }) {
                RadioButton(selected = current, onClick = { apply(p) })
                Column(modifier = Modifier.weight(1f)) {
                    Text(p.title, style = MaterialTheme.typography.bodyMedium)
                    Text(p.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        if (on && prefs.getBoolean(Council.PREF_ON, false)) {
            tick.let { }
            val members = Council.pick(connected.map { Council.Member(it.id, it.name.substringBefore("（")) } +
                webReady.map { Council.Member(it.first, it.second, "web") })
            Text("议员（钥匙接入的优先，再补网页版；同一家只请一次；最多 4 家）：" + members.joinToString("、") { it.name } +
                if (members.size < 2) "。至少要有两家才能开会：可以去“模型”页再登录一个网页版（不花钱）。现在会直接由主模型做。" else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (members.size < 2) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("执行员：" + Team.idOf(prefs, Team.ROLE_EXEC).let { if (it.isEmpty()) "主模型" else nameOf(it) } +
                "。一句话的小事（少于 8 个字）、含敏感词的任务不开会。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            var showMinutes by remember { mutableStateOf(false) }
            val last = prefs.getString(Council.PREF_LAST, "").orEmpty()
            if (last.isNotBlank()) {
                androidx.compose.material3.TextButton(onClick = { showMinutes = true }) { Text("看上次的会议记录") }
                PopPanel(showMinutes, { showMinutes = false }) {
                    PanelTitle("上次的会议记录")
                    Text(last, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else if (on) {
            // 组织架构：主管在上，三个岗位在下
            Text("现在的团队（点岗位可以换人）", style = MaterialTheme.typography.titleSmall)
            tick.let { }
            val sup = SEATS[0]
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                SeatBox(sup, Team.idOf(prefs, sup.role).let { if (it.isEmpty()) sup.emptyLabel else nameOf(it) }, editing == sup.role, Modifier.width(160.dp)) {
                    editing = if (editing == sup.role) "" else sup.role
                }
            }
            Text("│", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.outline)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (s in SEATS.drop(1)) {
                    SeatBox(s, Team.idOf(prefs, s.role).let { if (it.isEmpty()) s.emptyLabel else nameOf(it) }, editing == s.role, Modifier.weight(1f)) {
                        editing = if (editing == s.role) "" else s.role
                    }
                }
            }

            // 正在编辑的岗位
            val seat = SEATS.firstOrNull { it.role == editing }
            if (seat != null) {
                SeatEditor(prefs, seat, connected.map { it.id to it.name.substringBefore("（") }, localOk) { tick++ }
            }
        }
    }
}

@Composable
private fun SeatBox(seat: Seat, who: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val empty = who == seat.emptyLabel && seat.emptyLabel == "空缺"
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Column(modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(seat.title, style = MaterialTheme.typography.labelLarge)
            Text(seat.duty, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                who, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                color = if (empty) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun SeatEditor(prefs: android.content.SharedPreferences, seat: Seat, cloud: List<Pair<String, String>>, localOk: Boolean, onChange: () -> Unit) {
    var id by remember(seat.role) { mutableStateOf(Team.idOf(prefs, seat.role)) }
    var note by remember(seat.role) { mutableStateOf(Team.note(prefs, seat.role)) }
    val options = buildList {
        add("" to seat.emptyLabel)
        addAll(cloud)
        if (!seat.cloudOnly && localOk) add("local" to "本地模型（数据不出手机）")
        if (!seat.cloudOnly) add("web" to "网页 AI")
    }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(seat.title + "：" + seat.duty, style = MaterialTheme.typography.titleSmall)
            Text(seat.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("让谁来当：", style = MaterialTheme.typography.bodySmall)
            Row(modifier = Modifier.fillMaxWidth().horizontalScrollCompat(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((oid, label) in options) {
                    FilterChip(selected = id == oid, onClick = {
                        id = oid
                        prefs.edit().putString("team_" + seat.role, oid).apply()
                        onChange()
                    }, label = { Text(label) })
                }
            }
            if (seat.hasNote && id.isNotBlank()) {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(100); prefs.edit().putString("team_note_" + seat.role, note).apply() },
                    label = { Text("给" + seat.title + "的要求（可不填，比如“只看官方来源”）") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun Modifier.horizontalScrollCompat(): Modifier =
    this.then(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()))
