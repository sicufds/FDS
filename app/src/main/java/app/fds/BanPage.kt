package app.fds

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.fds.core.cage.Ban
import app.fds.core.cage.CageTarget
import app.fds.core.cage.Kind

/** 添加禁令：选对象，点一次「禁止」立即生效。默认禁止任何操作，只禁一部分的收在下面。 */
@Composable
internal fun BanPage(onBack: () -> Unit, onAdd: (Set<Ban>) -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current
    // 空 = 整类操作，不针对某个对象
    var kind by remember { mutableStateOf<Kind?>(Kind.APP) }
    var scope by remember { mutableStateOf(Ban.ALL) }
    var part by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf(emptySet<String>()) }
    var text by remember { mutableStateOf("") }
    var q by remember { mutableStateOf("") }
    val installed = remember { launcherApps(c).filter { it.first != c.packageName } }
    val k = kind
    val typed = splitItems(text)
    val bans = if (part && scope == Ban.ALL) emptySet() else when (k) {
        null -> if (scope == Ban.ALL) emptySet() else setOf(Ban(scope, null, ""))
        Kind.APP -> apps.map { Ban(scope, k, it) }.toSet()
        else -> typed.map { Ban(scope, k, CageTarget.normal(k, it) ?: it) }.toSet()
    }
    val label = when {
        bans.isEmpty() -> "禁止"
        k == null -> "禁止" + CageAccess.scopeLabel(scope)
        k == Kind.APP && bans.size == 1 -> "禁止「" + CageRuntime.appName(c, apps.first()) + "」"
        else -> "禁止这 ${bans.size} 个" + k.label
    }
    SkinPage("添加禁令", onBack, bottom = {
        SkinButton(label, Modifier.fillMaxWidth(), enabled = bans.isNotEmpty() && bans.all { it.valid }) { onAdd(bans) }
    }) {
        Text("点「禁止」后立即生效。解除时需要你本人确认。", style = Type.small, color = Color(s.muted), modifier = Modifier.padding(bottom = 12.dp))
        SkinChips(listOf<Pair<Kind?, String>>(Kind.APP to "应用", Kind.FOLDER to "文件夹", Kind.SITE to "网站", Kind.REPO to "仓库", null to "整类操作"), kind) {
            if (kind != it) { kind = it; text = ""; scope = Ban.ALL; part = false }
        }
        if (k != null) SkinSection("禁止哪些操作") {
            SkinCard { SkinSwitch("只禁止部分操作", if (!part) "现在禁止任何操作" else if (scope == Ban.ALL) "请在下面选一种" else "只禁止：" + CageAccess.scopeLabel(scope), part, true) { part = it; scope = Ban.ALL } }
            if (part) { Spacer(Modifier.height(10.dp)); SkinChips((CageAccess.banScopes - Ban.ALL).map { it to CageAccess.scopeLabel(it) }, scope) { scope = it } }
        }
        when (k) {
            Kind.APP -> SkinSection("选择应用", if (apps.isEmpty()) "可以选多个。" else "已选：" + apps.map { CageRuntime.appName(c, it) }.sorted().joinToString("、")) {
                OutlinedTextField(q, { q = it }, singleLine = true, label = { Text("搜索应用") }, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp))
                val hit = installed.filter { q.isBlank() || it.second.contains(q.trim(), true) || it.first.contains(q.trim(), true) }
                if (hit.isEmpty()) Text("没有找到这个应用。", style = Type.small, color = Color(s.muted))
                else SkinCard { hit.forEachIndexed { n, (pkg, name) ->
                    val on = pkg in apps
                    if (n > 0) SkinLine()
                    Row(Modifier.fillMaxWidth().background(if (on) Color(s.selected) else Color.Transparent)
                        .toggleable(on, role = Role.Checkbox) { apps = if (it) apps + pkg else apps - pkg }
                        .heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), style = if (on) Type.bodyStrong else Type.body)
                        if (on) Text("✓", style = Type.strong, color = Color(s.primary))
                    }
                } }
            }
            null -> SkinSection("选择操作", "不论对象是什么，这一类操作全部禁止。") {
                val all = CageAccess.banScopes - Ban.ALL
                SkinCard { all.forEachIndexed { n, v ->
                    val on = v == scope
                    if (n > 0) SkinLine()
                    Row(Modifier.fillMaxWidth().background(if (on) Color(s.selected) else Color.Transparent)
                        .toggleable(on, role = Role.RadioButton) { scope = if (it) v else Ban.ALL }
                        .heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(CageAccess.scopeLabel(v), Modifier.weight(1f), style = if (on) Type.bodyStrong else Type.body)
                        if (on) Text("✓", style = Type.strong, color = Color(s.primary))
                    }
                } }
            }
            else -> SkinSection("填写" + k.label, "可填多个，用逗号分隔。") {
                OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth(), label = { Text(when (k) {
                    Kind.FOLDER -> "如 DCIM/Camera"; Kind.REPO -> "如 所有者/仓库名"; else -> "如 example.com" }) })
                val bad = typed.filter { CageTarget.normal(k, it) == null }
                if (bad.isNotEmpty()) Text("格式不对：" + bad.joinToString("、"), style = Type.small, color = Color(s.blocked), modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
