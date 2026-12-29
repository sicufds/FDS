package app.fds

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.cage.CageNetworkPolicy.Level

/**
 * 升级提醒：一次任务里问了用户很多次时，任务结束后说一声可以怎么调权限。
 * 次数由 FDS 自己数，不是智能体说的；任务中途不打断；只提醒，不改任何权限。
 */
internal object UpgradeHint {
    const val MIN = 3
    private const val MUTED = "upgrade_hint_muted"
    class Hint(val subject: String, val times: Int, val level: Level)

    private val asked = java.util.concurrent.ConcurrentHashMap<String, Int>()
    var current by mutableStateOf<Hint?>(null)
        private set

    /** 只数升级或加名单之后能省掉的询问；删除这类每次必问的不算。 */
    fun asked(subject: String) { asked.merge(subject, 1, Int::plus) }
    fun begin(subject: String) { asked.remove(subject); current = null }

    /** T 和专用设备再往上没有能省的，不提醒。 */
    fun worth(times: Int, level: Level, muted: Boolean) = !muted && times >= MIN && (level == Level.Z || level == Level.G)

    fun taskEnded(c: Context, subject: String) {
        val n = asked.remove(subject) ?: 0; val level = CageAccess.effective(c, subject)
        current = if (worth(n, level, subject in muted(c))) Hint(subject, n, level) else null
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun muted(c: Context): Set<String> = prefs(c).getStringSet(MUTED, emptySet()) ?: emptySet()
    fun mute(c: Context, subject: String) { prefs(c).edit().putStringSet(MUTED, muted(c) + subject).apply(); current = null }
    fun dismiss() { current = null }
}

@Composable
internal fun UpgradeHintCard(subject: String, block: Boolean = true) {
    val h = UpgradeHint.current?.takeIf { it.subject == subject } ?: return
    val c = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val title = "本次任务请求确认 ${h.times} 次"
    val note = if (h.level == Level.Z) "升级至 G 级后，名单内的应用、文件夹和仓库不再逐次确认。" else "将常用的应用、文件夹和仓库加入名单后，不再逐次确认。"
    @Composable fun levels(from: Int, to: Int) { if (h.level == Level.Z) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LevelIcon(Level.Z, from); Text("→", style = Type.strong, color = Color(from)); LevelIcon(Level.G, to) } }
    // 一页只能有一个主块；行动页已经有了，用普通卡片
    if (block) SkinBlock {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("FDS 提醒", style = Type.small, color = Color(Skin.ON_BLOCK_MUTED)); Text(title, style = Type.block); Text(note, style = Type.small, color = Color(Skin.ON_BLOCK_MUTED))
        }
        levels(Skin.ON_BLOCK_MUTED, Skin.ON_BLOCK)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SkinBlockButton("不再提醒", Modifier.weight(1f), false) { UpgradeHint.mute(c, subject) }
            SkinBlockButton("调整权限", Modifier.weight(1f)) { open = true }
        }
    } else FdsCard {
        val s = LocalSkin.current
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { Text(title, style = Type.bodyStrong); Text(note, style = Type.small, color = Color(s.muted)) }
        levels(s.muted, s.primary)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SkinButton("不再提醒", Modifier.weight(1f), filled = false) { UpgradeHint.mute(c, subject) }
            SkinButton("调整权限", Modifier.weight(1f)) { open = true }
        }
    }
    if (open) PrincipalPage(Principals.Principal(subject, Characters.nameOf(c, subject.removePrefix("local:")), false)) { open = false; UpgradeHint.dismiss() }
}
