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
    Seat(Team.ROLE_SUP, "主管", "决策与审查", "分析任务，决定是否启用研究员和编辑（不需要时跳过以节省费用）。涉及代码的任务，先制定修改方案，执行员完成后进行审查，不合格则自动返工。建议使用能力最强的模型。", "空缺", false, false),
    Seat(Team.ROLE_RESEARCH, "研究员", "查询资料", "仅可联网搜索和计算，不能操作手机。任务涉及查询、对比、价格等需求时启用。建议使用低成本模型。", "空缺", false, true),
    Seat(Team.ROLE_EXEC, "执行员", "执行操作", "操作手机并使用全部工具。未指定时使用主模型，仅支持云端 AI。", "主模型", true, false),
    Seat(Team.ROLE_POLISH, "编辑", "审核回复", "不使用工具，仅核对结果并整理最终回复。仅在涉及实际操作的任务中启用。建议使用低成本模型。", "空缺", false, true)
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
            "由多个 AI 分工协作：主管负责决策和审查，研究员查询资料，执行员执行操作，编辑审核回复。" +
                "各岗位通过 FDS 任务板交接，仅传递摘要。每增加一个岗位都会增加 token 消耗，因此默认使用单模型。" +
                "各岗位权限均不超过执行员，确认和安全规则一致。"
        )
        if (connected.isEmpty() && !hasWeb) {
            Text("未接入 AI。请先填写密钥，或登录网页版并通过检测。接入两个以上时组队效果更佳。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
            if (onModels != null) androidx.compose.material3.TextButton(onClick = onModels) { Text("前往接入 AI 模型") }
        } else {
            Text("可用的 AI：" + (connected.map { it.name.substringBefore("（") } + webReady.map { it.second }).joinToString("、"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // 一键组队
        Text("一键组建", style = MaterialTheme.typography.titleSmall)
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
            Text("议员（优先使用密钥接入的 AI，其次为网页版；同一服务商仅一席，最多 4 席）：" + members.joinToString("、") { it.name } +
                if (members.size < 2) "。至少需要两个 AI 才能召开：可在「模型」页登录其他网页版（免费）。当前由主模型直接执行。" else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (members.size < 2) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("执行员：" + Team.idOf(prefs, Team.ROLE_EXEC).let { if (it.isEmpty()) "主模型" else nameOf(it) } +
                "。简短任务（少于 8 个字）和含敏感词的任务不召开议会。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            var showMinutes by remember { mutableStateOf(false) }
            val last = prefs.getString(Council.PREF_LAST, "").orEmpty()
            if (last.isNotBlank()) {
                androidx.compose.material3.TextButton(onClick = { showMinutes = true }) { Text("查看上次会议记录") }
                PopPanel(showMinutes, { showMinutes = false }) {
                    PanelTitle("上次的会议记录")
                    Text(last, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else if (on) {
            // 组织架构：主管在上，三个岗位在下
            Text("当前团队（点击岗位更换）", style = MaterialTheme.typography.titleSmall)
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
        if (!seat.cloudOnly && localOk) add("local" to "本地模型（数据不离开本机）")
        if (!seat.cloudOnly) add("web" to "网页 AI")
    }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(seat.title + "：" + seat.duty, style = MaterialTheme.typography.titleSmall)
            Text(seat.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("选择：", style = MaterialTheme.typography.bodySmall)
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
                    label = { Text("对" + seat.title + "的要求（可选，例如「仅参考官方来源」）") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun Modifier.horizontalScrollCompat(): Modifier =
    this.then(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()))
