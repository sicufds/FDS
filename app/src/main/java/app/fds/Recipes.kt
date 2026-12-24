package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 配方：一件操作手机的事做成功后，把每一步（点了哪个字、输入了什么、打开了哪个应用）原样记下来。
 * 下次同样的话，FDS 先照着做（不问 AI），每一步照常走批准和拦截；做完让 AI 看一眼结果。
 * 哪一步对不上就停下，从那一步交给 AI 接着做。只记“按文字点”这类稳定的步骤，按编号、按坐标点的不记。
 */
object Recipes {
    const val KEY = "recipes"
    const val KEY_ON = "recipes_on"
    private const val MAX = 40

    /** name = 你给它起的名字（空就显示原话）；fails = 连续对不上几次；off = 停用了（连续 2 次对不上会自动停用）。 */
    class Recipe(val goal: String, val steps: List<Pair<String, JsonObject>>, val uses: Int, val updated: Long,
                 val name: String = "", val fails: Int = 0, val off: Boolean = false) {
        val label: String get() = if (name.isNotBlank()) name else goal
    }

    /** 照配方做一次大约省多少 token（实测：计算器任务 AI 自己做约 1.1 万，照配方约 0.3 万）。只是估算。 */
    const val SAVED_PER_USE = 8000
    const val FAILS_TO_OFF = 2

    /** 估算：一共省了多少 token，写成“约 1.6 万”这种。 */
    fun savedText(uses: Int): String {
        val t = uses.toLong() * SAVED_PER_USE
        return if (t <= 0) "还没省" else if (t < 10000) "约 " + t + " token" else "约 " + String.format(java.util.Locale.US, "%.1f", t / 10000.0) + " 万 token"
    }

    /** 可以照着重做的动作。 */
    val REPLAYABLE = setOf(
        "device.open_app", "device.open_settings", "device.open_url", "screen.tap", "screen.tap_keys", "screen.type_text",
        "screen.back", "screen.scroll", "screen.swipe", "screen.nav", "screen.wait", "screen.wait_text", "screen.wait_for",
        "alarm.set", "timer.set", "flashlight.set", "media.control", "settings.set_volume", "settings.set_brightness", "settings.set_dnd"
    )
    private val ACTIONS = setOf("device.open_app", "device.open_settings", "screen.tap", "screen.tap_keys", "screen.type_text",
        "screen.scroll", "screen.swipe", "alarm.set", "timer.set", "settings.set_volume", "settings.set_brightness", "settings.set_dnd")

    fun on(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    /** 同一句话：去掉空白和标点、不分大小写。 */
    fun norm(goal: String): String = goal.lowercase().filter { it.isLetterOrDigit() }.take(200)

    /**
     * 纯逻辑：从一次任务记下的步骤里做出配方。readOnly(id) = 这个工具只是看，不改东西。
     * 有做不成配方的动作（按编号/坐标点、写文件、问用户、跑代码……）或真正的动作少于 2 个，就不做。
     */
    fun fromRun(goal: String, steps: List<Triple<String, JsonObject, Boolean>>, readOnly: (String) -> Boolean): Recipe? {
        if (norm(goal).length < 2) return null
        val keep = ArrayList<Pair<String, JsonObject>>()
        for ((id, args, ok) in steps) {
            if (!ok) continue
            if (id in REPLAYABLE) {
                if (id == "screen.tap" && (args.containsKey("element") || !args.containsKey("text"))) return null
                keep.add(id to args)
                continue
            }
            if (readOnly(id)) continue
            return null
        }
        if (keep.count { it.first in ACTIONS } < 2) return null
        // 去掉结尾的等待
        while (keep.isNotEmpty() && keep.last().first.startsWith("screen.wait")) keep.removeAt(keep.size - 1)
        return Recipe(goal.trim().take(200), keep.take(30), 0, System.currentTimeMillis())
    }

    /**
     * 纯逻辑：照配方做过之后怎么更新配方。replayCount = steps 里前几条是配方做的。
     * AI 之后又自己做了 2 个以上动作（等于重新做了一遍）：只用 AI 这次的做法，不要把两遍拼在一起；
     * 只补了一两步（比如补按等号）：配方 + 补的那一步。
     */
    fun afterReplay(goal: String, steps: List<Triple<String, JsonObject, Boolean>>, replayCount: Int, readOnly: (String) -> Boolean): Recipe? {
        val after = steps.drop(replayCount)
        val redo = after.count { it.third && it.first in ACTIONS } >= 2
        return if (redo) fromRun(goal, after, readOnly) else fromRun(goal, steps, readOnly)
    }

    fun toJson(list: List<Recipe>): String = buildJsonArray {
        for (r in list) add(buildJsonObject {
            put("g", r.goal); put("u", r.uses); put("t", r.updated)
            if (r.name.isNotBlank()) put("n", r.name)
            if (r.fails > 0) put("f", r.fails)
            if (r.off) put("off", true)
            put("s", JsonArray(r.steps.map { (id, a) -> buildJsonObject { put("id", id); put("a", a) } }))
        })
    }.toString()

    fun parse(s: String?): List<Recipe> = try {
        (Json.parseToJsonElement(s ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val steps = (o["s"] as? JsonArray)?.mapNotNull { st ->
                val so = st as? JsonObject ?: return@mapNotNull null
                val id = (so["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                id to ((so["a"] as? JsonObject) ?: JsonObject(emptyMap()))
            } ?: emptyList()
            Recipe((o["g"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, steps,
                (o["u"] as? JsonPrimitive)?.intOrNull ?: 0, (o["t"] as? JsonPrimitive)?.longOrNull ?: 0L,
                (o["n"] as? JsonPrimitive)?.contentOrNull ?: "", (o["f"] as? JsonPrimitive)?.intOrNull ?: 0,
                (o["off"] as? JsonPrimitive)?.contentOrNull == "true")
        }
    } catch (e: Exception) { emptyList() }

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    fun all(c: Context): List<Recipe> = all(prefs(c))
    fun all(p: android.content.SharedPreferences): List<Recipe> = parse(p.getString(KEY, "[]"))

    fun find(p: android.content.SharedPreferences, goal: String): Recipe? {
        if (!p.getBoolean(KEY_ON, true)) return null
        val k = norm(goal)
        return all(p).firstOrNull { norm(it.goal) == k && !it.off }
    }

    /** 把同一句话的配方改一下（纯逻辑，测试用）。 */
    fun update(list: List<Recipe>, goal: String, f: (Recipe) -> Recipe): List<Recipe> =
        list.map { if (norm(it.goal) == norm(goal)) f(it) else it }

    /** 照配方做到一半对不上：记一次。连续到 2 次就停用。返回 true = 刚刚被停用。 */
    @Synchronized
    fun noteFail(p: android.content.SharedPreferences, goal: String): Boolean {
        var turnedOff = false
        val list = update(all(p), goal) { r ->
            val f = r.fails + 1
            if (f >= FAILS_TO_OFF && !r.off) turnedOff = true
            Recipe(r.goal, r.steps, r.uses, r.updated, r.name, f, r.off || f >= FAILS_TO_OFF)
        }
        p.edit().putString(KEY, toJson(list)).apply()
        return turnedOff
    }

    @Synchronized
    fun setOff(c: Context, goal: String, off: Boolean) {
        prefs(c).edit().putString(KEY, toJson(update(all(c), goal) { r -> Recipe(r.goal, r.steps, r.uses, r.updated, r.name, 0, off) })).apply()
    }

    @Synchronized
    fun rename(c: Context, goal: String, name: String) {
        prefs(c).edit().putString(KEY, toJson(update(all(c), goal) { r -> Recipe(r.goal, r.steps, r.uses, r.updated, name.trim().take(40), r.fails, r.off) })).apply()
    }

    /** 存一个（同一句话的旧配方被替换，次数接着算）。 */
    @Synchronized
    fun save(p: android.content.SharedPreferences, r: Recipe, replayed: Boolean) {
        val list = all(p)
        val old = list.firstOrNull { norm(it.goal) == norm(r.goal) }
        val merged = Recipe(r.goal, r.steps, (old?.uses ?: 0) + if (replayed) 1 else 0, System.currentTimeMillis(), old?.name ?: "", 0, false)
        val rest = list.filterNot { norm(it.goal) == norm(r.goal) }
        p.edit().putString(KEY, toJson((listOf(merged) + rest).take(MAX))).apply()
    }

    @Synchronized
    fun delete(c: Context, goal: String) {
        prefs(c).edit().putString(KEY, toJson(all(c).filterNot { norm(it.goal) == norm(goal) })).apply()
    }

    /** 一步配方用人话说。 */
    fun describe(id: String, a: JsonObject): String {
        fun s(k: String) = (a[k] as? JsonPrimitive)?.contentOrNull ?: ""
        return when (id) {
            "device.open_app" -> "打开 " + s("package").substringAfterLast('.') + (if (s("twin") == "true") "（分身）" else "")
            "screen.tap" -> "点「" + s("text") + "」"
            "screen.tap_keys" -> "连按 " + ((a["keys"] as? JsonArray)?.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull ?: "" } ?: "")
            "screen.type_text" -> "输入「" + s("text").take(20) + "」"
            "screen.back" -> "返回"
            "screen.scroll" -> "滚动"
            else -> id
        }
    }
}

/** 工具箱 → 配方：看存了哪些、删掉不要的、总开关。 */
@Composable
fun RecipesPanel() {
    val c = LocalContext.current
    val p = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var on by remember { mutableStateOf(Recipes.on(c)) }
    var list by remember { mutableStateOf(Recipes.all(c)) }
    PanelTitle("配方")
    Text("做成功一次的手机操作，FDS 会记下每一步。下次你说同样的话，FDS 先照着做，不用问 AI，几乎不花 token；哪一步对不上，就从那里交给 AI 接着做。每一步照常要你允许、照常拦截发送。",
        style = MaterialTheme.typography.bodySmall)
    SwitchRow("用配方（做过的事照着做）", on) {
        on = it
        p.edit().putBoolean(Recipes.KEY_ON, it).apply()
    }
    if (list.isEmpty()) Text("还没有配方。让 AI 做成一件点手机的事（比如打开计算器算个数），就会自动存一个。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Text("一共照做了 " + list.sumOf { it.uses } + " 次，" + Recipes.savedText(list.sumOf { it.uses }) + "（估算）。连续 2 次对不上的会自动停用。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    var open by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf("") }
    var nameDraft by remember { mutableStateOf("") }
    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
        for (r in list) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.fillMaxWidth().clickable { open = if (open == r.goal) "" else r.goal }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (r.off) "⏸ " else "") + r.label.take(40), style = MaterialTheme.typography.bodyMedium,
                            color = if (r.off) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        Text(r.steps.size.toString() + " 步 · 照做过 " + r.uses + " 次 · " + Recipes.savedText(r.uses) +
                            (if (r.off) " · 已停用" else if (r.fails > 0) " · 上次对不上" else ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Text(if (open == r.goal) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (open == r.goal) {
                    if (r.name.isNotBlank()) Text("原话：" + r.goal, style = MaterialTheme.typography.bodySmall)
                    for ((i, st) in r.steps.withIndex()) Text((i + 1).toString() + ". " + Recipes.describe(st.first, st.second), style = MaterialTheme.typography.bodySmall)
                    if (renaming == r.goal) {
                        androidx.compose.material3.OutlinedTextField(value = nameDraft, onValueChange = { nameDraft = it.take(40) }, singleLine = true,
                            label = { Text("名字（只是显示用，不影响匹配）") }, modifier = Modifier.fillMaxWidth())
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (renaming == r.goal) TextButton(onClick = { Recipes.rename(c, r.goal, nameDraft); renaming = ""; list = Recipes.all(c) }) { Text("保存名字") }
                        else TextButton(onClick = { renaming = r.goal; nameDraft = r.name }) { Text("改名") }
                        TextButton(onClick = { Recipes.setOff(c, r.goal, !r.off); list = Recipes.all(c) }) { Text(if (r.off) "重新启用" else "停用") }
                        TextButton(onClick = { Recipes.delete(c, r.goal); open = ""; list = Recipes.all(c) }) { Text("删掉", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}
