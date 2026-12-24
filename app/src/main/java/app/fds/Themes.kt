package app.fds

import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.AccountCircle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import org.json.JSONObject
import java.io.File

/**
 * 1.9.206：主题。主色（一组配色）+ 背景（星空版画 / 纯净 / 你自己的图片）。
 * 纸 / 夜 / 跟随系统 仍由 Look 管。主题能导出成一小段文字分享给别人，别人粘贴就能用。
 */
object Themes {
    data class Accent(val id: String, val name: String, val hue: Float, val sat: Float)

    /** 第一个是原来的靖紫（用原配色，不重新计算）。 */
    val ACCENTS = listOf(
        Accent("violet", "靖紫", 250f, 1f),
        Accent("celadon", "青瓷", 172f, 0.85f),
        Accent("sea", "海蓝", 212f, 1f),
        Accent("sakura", "樱粉", 335f, 0.9f),
        Accent("amber", "暖橙", 24f, 0.95f),
        Accent("forest", "森绿", 140f, 0.75f),
        Accent("ink", "墨灰", 230f, 0.18f)
    )
    val BACKGROUNDS = listOf("art" to "星空版画", "plain" to "纯净", "image" to "我的图片")

    private const val K_ACCENT = "theme_accent"
    private const val K_BG = "theme_bg"
    private const val K_DIM = "theme_bg_dim"
    private const val K_ICON = "theme_icon"
    /** 图标风格：outlined 线条 / filled 实心。 */
    var iconStyle by mutableStateOf("outlined")
    fun setIconStyle(c: Context, s: String) { iconStyle = s; prefs(c).edit().putString(K_ICON, s).apply() }
    /** 底部图标换成自己的图片：存在头像同一处，键名 nav_<页号>。 */
    fun navKey(idx: Int) = "nav_" + idx

    var accent by mutableStateOf("violet")
    var bg by mutableStateOf("plain")
    /** 图片背景上盖多少底色（0.3~0.85），越大字越清楚。 */
    var dim by mutableStateOf(0.6f)
    var imageVer by mutableStateOf(0)
    private var loaded = false

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(c)
        accent = p.getString(K_ACCENT, "violet") ?: "violet"
        bg = p.getString(K_BG, "plain") ?: "plain"
        dim = p.getFloat(K_DIM, 0.6f).coerceIn(0.3f, 0.85f)
        iconStyle = p.getString(K_ICON, "outlined") ?: "outlined"
        if (bg == "image" && !imageFile(c).isFile) bg = "art"
    }

    fun setAccent(c: Context, id: String) { accent = id; prefs(c).edit().putString(K_ACCENT, id).apply() }
    fun setBg(c: Context, id: String) { bg = id; prefs(c).edit().putString(K_BG, id).apply() }
    fun setDim(c: Context, v: Float) { dim = v.coerceIn(0.3f, 0.85f); prefs(c).edit().putFloat(K_DIM, dim).apply() }

    fun imageFile(c: Context) = File(c.applicationContext.filesDir, "theme_bg.jpg")

    /** 选的图缩到长边 1600 存起来（不动原图）。 */
    fun setImage(c: Context, uri: Uri): Boolean = try {
        val src = c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }!!
        val k = 1600f / maxOf(src.width, src.height)
        val out = if (k < 1f) Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true) else src
        imageFile(c).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        imageVer++
        setBg(c, "image")
        true
    } catch (e: Throwable) { false }

    fun current(): Accent = ACCENTS.firstOrNull { it.id == accent } ?: ACCENTS[0]

    // ---- 分享（纯逻辑，有测试）：只含配色和背景样式，不含你的图片 ----
    fun export(accentId: String, bgId: String, mode: String, icon: String = "outlined"): String =
        "FDS主题:" + JSONObject().put("v", 1).put("accent", accentId).put("bg", if (bgId == "image") "art" else bgId).put("look", mode).put("icon", icon)

    data class Parsed(val accent: String, val bg: String, val look: String, val icon: String = "outlined")

    fun parse(text: String): Parsed? = try {
        val o = JSONObject(text.trim().substringAfter("FDS主题:", text.trim()))
        val a = o.optString("accent").takeIf { id -> ACCENTS.any { it.id == id } } ?: "violet"
        val b = o.optString("bg").takeIf { it == "art" || it == "plain" } ?: "art"
        val l = o.optString("look").takeIf { it in setOf("paper", "night", "system") } ?: "paper"
        Parsed(a, b, l, o.optString("icon").takeIf { it == "filled" } ?: "outlined")
    } catch (e: Exception) { null }
}

/** 背景：星空版画 / 纯净 / 你的图片（上面盖一层底色，字才看得清）。 */
@Composable
fun ThemedBackground(dark: Boolean) {
    val c = LocalContext.current
    when (Themes.bg) {
        "plain" -> Unit
        "image" -> {
            val img = remember(Themes.imageVer) {
                try { BitmapFactory.decodeFile(Themes.imageFile(c).path)?.asImageBitmap() } catch (e: Throwable) { null }
            }
            if (img == null) FdsBackdrop(dark) else Box(Modifier.fillMaxSize()) {
                Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = Themes.dim)))
            }
        }
        else -> FdsBackdrop(dark)
    }
}

/** 「我的 → 外观」里的主题部分：主色、背景、导出 / 导入。 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ThemePicker() {
    val c = LocalContext.current
    var msg by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) msg = if (Themes.setImage(c, uri)) "背景已换成你的图片" else "这张图读不了，换一张试试"
    }
    Text("主色", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        for (a in Themes.ACCENTS) {
            val sw = if (a.id == "violet") Color(0xFF624E9C) else Color(ColorUtils.HSLToColor(floatArrayOf(a.hue, 0.55f * a.sat, 0.5f)))
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { Themes.setAccent(c, a.id) }) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(sw)
                    .border(if (Themes.accent == a.id) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
                Text(a.name, style = MaterialTheme.typography.labelSmall,
                    color = if (Themes.accent == a.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Text("背景", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((id, label) in Themes.BACKGROUNDS) FilterChip(Themes.bg == id, {
            if (id == "image") pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) else Themes.setBg(c, id)
        }, label = { Text(label) })
    }
    if (Themes.bg == "image") {
        Text("图片上的底色：越浓字越清楚", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(Themes.dim, { Themes.setDim(c, it) }, valueRange = 0.3f..0.85f)
    }
    Text("图标", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(Themes.iconStyle == "outlined", { Themes.setIconStyle(c, "outlined") }, label = { Text("线条") })
        FilterChip(Themes.iconStyle == "filled", { Themes.setIconStyle(c, "filled") }, label = { Text("实心") })
    }
    var navPick by remember { mutableStateOf(-1) }
    val pickNav = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && navPick >= 0) msg = if (AgentAvatars.set(c, Themes.navKey(navPick), uri)) "底部图标已更换" else "这张图读不了"
        navPick = -1
    }
    Text("点一个换成自己的图片，长按恢复", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for ((idx, label) in listOf(0 to "行动", 6 to "对话", 8 to "记录", 3 to "我的")) {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.combinedClickable(onClick = { navPick = idx; pickNav.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onLongClick = { AgentAvatars.clear(c, Themes.navKey(idx)); msg = label + " 恢复默认图标" }).padding(6.dp)) {
                NavIcon(null, label, idx)
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = {
            val s = Themes.export(Themes.accent, Themes.bg, Look.mode, Themes.iconStyle)
            (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("FDS 主题", s))
            msg = "已复制主题，发给朋友，对方在这里点「粘贴主题」就能用（不含你的图片）"
        }) { Text("分享主题") }
        TextButton(onClick = {
            val s = (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            val p = Themes.parse(s)
            msg = if (p == null) "剪贴板里没有 FDS 主题" else {
                Themes.setAccent(c, p.accent); Themes.setBg(c, p.bg); Look.set(c, p.look); Themes.setIconStyle(c, p.icon); "已换上这套主题"
            }
        }) { Text("粘贴主题") }
    }
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}


/** 底部导航的一个图标：用户换了图片就显示图片，否则按风格显示系统图标。 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun NavIcon(icon: androidx.compose.ui.graphics.vector.ImageVector?, label: String, idx: Int) {
    val c = LocalContext.current
    val ver = AgentAvatars.version.intValue
    val img = remember(idx, ver) { AgentAvatars.load(c, Themes.navKey(idx))?.asImageBitmap() }
    if (img != null) Image(img, label, contentScale = ContentScale.Crop,
        modifier = Modifier.size(26.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)))
    else {
        val f = Themes.iconStyle == "filled"
        val v = icon ?: when (idx) {
            0 -> if (f) androidx.compose.material.icons.Icons.Filled.Home else androidx.compose.material.icons.Icons.Outlined.Home
            6 -> if (f) androidx.compose.material.icons.Icons.Filled.Email else androidx.compose.material.icons.Icons.Outlined.MailOutline
            8 -> if (f) androidx.compose.material.icons.Icons.Filled.List else androidx.compose.material.icons.Icons.Outlined.List
            else -> if (f) androidx.compose.material.icons.Icons.Filled.AccountCircle else androidx.compose.material.icons.Icons.Outlined.AccountCircle
        }
        if (icon == null && !f) Icon(when (idx) { 0 -> Glyph.act; 6 -> Glyph.chat; 8 -> Glyph.records; else -> Glyph.me }, label) else Icon(v, label)
    }
}
