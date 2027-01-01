package app.fds

import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fds.core.cage.CageNetworkPolicy.Level

/** 新设计的页面零件，数值来自 [Skin]。规范见 docs/DESIGN.md。 */
internal val LocalSkin = staticCompositionLocalOf { Skin.light }

/** 圆角四档：卡片、小卡片、按钮、列表里的小块。 */
internal object Round {
    val card = RoundedCornerShape(16.dp); val tile = RoundedCornerShape(14.dp); val button = RoundedCornerShape(12.dp); val small = RoundedCornerShape(10.dp)
}

/** 只有五档字号。 */
internal object Type {
    val title = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
    val block = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    val strong = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    val bodyStrong = body.copy(fontWeight = FontWeight.SemiBold)
    val small = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
}

/** 页面里仍在用的输入框等标准控件，颜色一并换成新配色。 */
@Composable
internal fun SkinTheme(content: @Composable () -> Unit) {
    val s = LocalSkin.current; val base = MaterialTheme.colorScheme
    // 已经在 FdsTheme 里：配色相同，只把卡片底色换成页面底色，输入框等控件才和页面一致
    MaterialTheme(colorScheme = base.copy(surface = Color(s.bg)), typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        CompositionLocalProvider(LocalContentColor provides Color(s.ink), content = content)
    }
}

/** 标准控件用的整套配色，全部来自 [Skin]。 */
internal fun skinScheme(s: Skin, dark: Boolean): ColorScheme {
    fun c(v: Int) = Color(v)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(primary = c(s.primary), onPrimary = c(s.onPrimary), primaryContainer = c(s.selected), onPrimaryContainer = c(s.ink), inversePrimary = c(s.selected),
        secondary = c(s.primary), onSecondary = c(s.onPrimary), secondaryContainer = c(s.selected), onSecondaryContainer = c(s.ink),
        tertiary = c(s.primary), onTertiary = c(s.onPrimary), tertiaryContainer = c(s.selected), onTertiaryContainer = c(s.ink),
        background = c(s.bg), onBackground = c(s.ink), surface = c(s.card), onSurface = c(s.ink), surfaceVariant = c(s.selected), onSurfaceVariant = c(s.muted), surfaceTint = c(s.card),
        surfaceBright = c(s.card), surfaceDim = c(s.bg), surfaceContainerLowest = c(s.card), surfaceContainerLow = c(s.card), surfaceContainer = c(s.card),
        surfaceContainerHigh = c(s.card), surfaceContainerHighest = c(s.selected), inverseSurface = c(s.ink), inverseOnSurface = c(s.bg),
        outline = c(s.outline), outlineVariant = c(s.line), error = c(s.blocked), onError = if (dark) c(s.bg) else Color.White,
        errorContainer = c(s.selected), onErrorContainer = c(s.blocked))
}

/** 标准字号全部归到五档。 */
internal val SkinType = Typography(
    displayLarge = Type.title, displayMedium = Type.title, displaySmall = Type.title, headlineLarge = Type.title, headlineMedium = Type.title, headlineSmall = Type.title,
    titleLarge = Type.block, titleMedium = Type.strong, titleSmall = Type.bodyStrong, bodyLarge = Type.body, bodyMedium = Type.body, bodySmall = Type.small,
    labelLarge = Type.bodyStrong, labelMedium = Type.small, labelSmall = Type.small)
internal val SkinShapes = Shapes(Round.small, Round.button, Round.card, Round.card, Round.card)

// 名字和标准控件相同：同一个包里直接写 Button、Switch 就会用到这里，圆角和开关全 App 一致。
@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors = ButtonDefaults.buttonColors(),
           contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.Button(onClick, modifier.heightIn(min = 44.dp), enabled, Round.button, colors, null, null, contentPadding, null, content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
                   contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.OutlinedButton(onClick, modifier.heightIn(min = 44.dp), enabled, Round.button, colors, null,
        androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline), contentPadding, null, content)

/** 方形开关。onCheckedChange 为空时只显示状态。 */
@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val s = LocalSkin.current; val shape = RoundedCornerShape(6.dp)
    val edge = Color(if (checked) s.primary else s.muted).copy(alpha = if (enabled) 1f else .4f)
    Box((if (onCheckedChange == null) modifier else modifier.toggleable(checked, enabled, Role.Switch, onCheckedChange)).minimumInteractiveComponentSize()
        .size(52.dp, 28.dp).clip(shape).background(if (checked) edge else Color.Transparent).border(2.dp, edge, shape).padding(6.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(16.dp).clip(RoundedCornerShape(2.dp)).background(if (checked) Color(s.onPrimary) else edge))
    }
}

internal fun Modifier.drawn(make: () -> Drawable): Modifier = drawBehind {
    drawIntoCanvas { cv -> make().apply { setBounds(0, 0, size.width.toInt(), size.height.toInt()) }.draw(cv.nativeCanvas) }
}

@Composable
internal fun LevelIcon(level: Level, color: Int = LocalSkin.current.primary, size: Int = 28) {
    val d = LocalDensity.current.density
    Box(Modifier.size(size.dp).drawn { LevelDrawable(d, level, color) })
}

/** 主块：每页最多一个，放这一页最重要的内容。 */
@Composable
internal fun SkinBlock(fromRight: Float = 56f, fromTop: Float = 44f, content: @Composable ColumnScope.() -> Unit) {
    val s = LocalSkin.current; val d = LocalDensity.current.density
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Column(Modifier.fillMaxWidth().clip(Round.card).drawn { BlockDrawable(d, s, fromRight, fromTop) }.padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun SkinCard(content: @Composable ColumnScope.() -> Unit) {
    val s = LocalSkin.current; val shape = Round.card
    Column(Modifier.fillMaxWidth().clip(shape).background(Color(s.card)).border(1.dp, Color(s.cardEdge), shape), content = content)
}

@Composable
internal fun SkinLine() { Box(Modifier.fillMaxWidth().height(1.dp).background(Color(LocalSkin.current.line))) }

/** 小标题加一块内容。 */
@Composable
internal fun SkinSection(title: String, note: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Text(title, style = Type.bodyStrong)
        if (note.isNotEmpty()) Text(note, style = Type.small, color = Color(LocalSkin.current.muted), modifier = Modifier.padding(top = 2.dp))
        Column(Modifier.fillMaxWidth().padding(top = 10.dp), content = content)
    }
}

/** 单选的一排：选中的有底色和粗体，不只靠颜色。 */
@Composable
internal fun <T> SkinChips(items: List<Pair<T, String>>, current: T, pick: (T) -> Unit) {
    val s = LocalSkin.current; val shape = Round.button
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((v, label) in items) {
            val on = v == current
            Box(Modifier.heightIn(min = 44.dp).clip(shape).background(if (on) Color(s.selected) else Color.Transparent)
                .border(1.dp, Color(if (on) s.primary else s.outline), shape).clickable(role = Role.RadioButton) { pick(v) }
                .semantics { selected = on }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                Text(label, style = if (on) Type.small.copy(fontWeight = FontWeight.SemiBold) else Type.small, maxLines = 1)
            }
        }
    }
}

/** 一行开关。整行可点。 */
@Composable
internal fun SkinSwitch(name: String, note: String, on: Boolean, first: Boolean = false, set: (Boolean) -> Unit) {
    val s = LocalSkin.current
    if (!first) SkinLine()
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(name, style = Type.body)
            Text(note, style = Type.small, color = Color(s.muted))
        }
        Switch(on, null)
    }
}

/** 列表里的一项，右边一个文字操作。 */
@Composable
internal fun SkinItem(name: String, kind: String, action: String, first: Boolean = false, onAction: () -> Unit) {
    val s = LocalSkin.current
    if (!first) SkinLine()
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = Type.body)
        if (kind.isNotEmpty()) Text(kind, style = Type.small, color = Color(s.muted), modifier = Modifier.padding(start = 8.dp))
        SkinText(action, onClick = onAction)
    }
}

@Composable
internal fun SkinText(label: String, color: Int = LocalSkin.current.primary, onClick: () -> Unit) {
    // 文字和可点区域是同一个元素：读屏软件只念一次，自动化测试也能直接点到
    Text(label, Modifier.clip(Round.button).clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp)
        .wrapContentHeight().padding(horizontal = 12.dp), style = Type.bodyStrong, color = Color(color))
}

/** 普通按钮：平涂或描边。厚度和方框只留给「允许 / 拒绝」。 */
@Composable
internal fun SkinButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, filled: Boolean = true, onClick: () -> Unit) {
    val s = LocalSkin.current; val shape = Round.button
    val bg = if (!filled) Color.Transparent else if (enabled) Color(s.primary) else Color(s.selected)
    Text(label, modifier.clip(shape).background(bg).then(if (filled) Modifier else Modifier.border(1.dp, Color(s.outline), shape))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 16.dp),
        style = Type.bodyStrong, color = Color(if (!filled) s.ink else if (enabled) s.onPrimary else s.mutedOnSelected),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

/** 主块里的按钮：白底深字，或只有描边。 */
@Composable
internal fun SkinBlockButton(label: String, modifier: Modifier = Modifier, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val s = LocalSkin.current; val shape = Round.button
    Text(label, modifier.clip(shape).background(Color(if (!filled) s.block else if (enabled) Skin.ON_BLOCK else Skin.ON_BLOCK_LINE))
        .then(if (filled) Modifier else Modifier.border(1.dp, Color(s.blockLine), shape))
        .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 44.dp).wrapContentHeight().padding(horizontal = 12.dp),
        style = if (filled) Type.bodyStrong else Type.body, color = if (filled) Color(Skin.of(false).block) else Color.White,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

/**
 * 占满整个屏幕的窗口，连状态栏和手势条后面也铺满，由内容自己让开（safeDrawingPadding）。
 * 不能用 usePlatformDefaultWidth = false：那样内容按整块屏幕的高度排，窗口却从状态栏下面开始，底部会被切掉一截，按钮点不到。
 */
@Composable
internal fun FullWindow(onBack: () -> Unit, darkBack: Boolean, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.SideEffect {
            val w = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return@SideEffect
            val full = android.view.WindowManager.LayoutParams.MATCH_PARENT
            if (w.attributes.height != full || w.attributes.width != full) {
                w.setLayout(full, full)
                w.attributes = w.attributes.apply { fitInsetsTypes = 0; layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
                // 键盘和主窗口一样，由内容自己让位
                w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                @Suppress("DEPRECATION") run { w.statusBarColor = android.graphics.Color.TRANSPARENT; w.navigationBarColor = android.graphics.Color.TRANSPARENT }
                w.isNavigationBarContrastEnforced = false
            }
            androidx.core.view.WindowCompat.getInsetsController(w, view).run { isAppearanceLightStatusBars = !darkBack; isAppearanceLightNavigationBars = !darkBack }
        }
        content()
    }
}

/** 整页：标题、返回，下面滚动。从弹出的面板里打开时也占满屏幕。 */
@Composable
internal fun SkinPage(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null, top: (@Composable () -> Unit)? = null, bottom: (@Composable () -> Unit)? = null, scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    FullWindow(onBack, androidx.core.graphics.ColorUtils.calculateLuminance(LocalSkin.current.bg) < 0.5) {
        SkinTheme {
            Column(Modifier.fillMaxSize().background(Color(LocalSkin.current.bg)).safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(Round.button).clickable(role = Role.Button, onClickLabel = "返回", onClick = onBack), contentAlignment = Alignment.Center) {
                        Text("‹", style = Type.title)
                    }
                    Text(title, Modifier.weight(1f), style = Type.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (action != null) action()
                }
                // 分页按钮这类：内容再长也一直看得到
                if (top != null) Box(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 14.dp)) { top() }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(start = 20.dp, end = 20.dp, bottom = 28.dp), content = content)
                // 固定在底部的主要操作，不用滑到页尾
                if (bottom != null) { SkinLine(); Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) { bottom() } }
            }
        }
    }
}

/** 页面标题一行：28 号字，左边可以有返回，右边放操作。 */
@Composable
internal fun SkinHead(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconTap(Glyph.back, "返回", Modifier.offset(x = (-12).dp), onClick = onBack)
        Text(title, Modifier.weight(1f), style = Type.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        actions()
    }
}

/** 只有图标的按钮，可点区域 44。 */
@Composable
internal fun IconTap(v: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier = Modifier, color: Int = LocalSkin.current.ink, onClick: () -> Unit) {
    Box(modifier.size(44.dp).clip(Round.button).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) { GlyphIcon(v, color, label = label) }
}

/** 搜索框。 */
@Composable
internal fun SkinSearch(value: String, hint: String, onChange: (String) -> Unit) {
    val s = LocalSkin.current; val shape = Round.tile
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(Color(s.card)).border(1.dp, Color(s.cardEdge), shape).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(Glyph.search, s.muted, 20)
        PlainField(value, hint, Modifier.weight(1f).padding(horizontal = 10.dp), Type.body, Color(s.ink), Color(s.muted), 1, onChange)
        if (value.isNotEmpty()) IconTap(Glyph.close, "清空", color = s.muted) { onChange("") }
    }
}

/** 没有边框的输入框，外观由外层决定。 */
@Composable
internal fun PlainField(value: String, hint: String, modifier: Modifier, style: TextStyle, color: Color, hintColor: Color, maxLines: Int, onChange: (String) -> Unit) {
    androidx.compose.foundation.text.BasicTextField(value, onChange, modifier, singleLine = maxLines == 1, maxLines = maxLines,
        textStyle = style.copy(color = color), cursorBrush = androidx.compose.ui.graphics.SolidColor(color)) { field ->
        Box { if (value.isEmpty()) Text(hint, style = style, color = hintColor, maxLines = if (maxLines == 1) 1 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis); field() }
    }
}

/** 几个选项平分一行。 */
@Composable
internal fun <T> SkinTabs(items: List<Pair<T, String>>, current: T, pick: (T) -> Unit) {
    val s = LocalSkin.current
    Row(Modifier.fillMaxWidth().clip(Round.tile).background(Color(s.selected)).padding(3.dp)) {
        for ((v, label) in items) {
            val on = v == current
            Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(11.dp)).background(if (on) Color(s.card) else Color.Transparent)
                .clickable(role = Role.Tab) { pick(v) }.semantics { selected = on }, contentAlignment = Alignment.Center) {
                Text(label, style = if (on) Type.small.copy(fontWeight = FontWeight.SemiBold) else Type.small, color = Color(if (on) s.primary else s.mutedOnSelected), maxLines = 1)
            }
        }
    }
}

/** 列表里能点进去的一行：图标（可空）、名称、说明，右边一句状态和箭头。waiting：前面加金色方块，表示在等用户处理。 */
@Composable
internal fun SkinLink(name: String, note: String = "", value: String = "", icon: androidx.compose.ui.graphics.vector.ImageVector? = null, first: Boolean = false, arrow: Boolean = true, waiting: Boolean = false, onClick: () -> Unit) {
    val s = LocalSkin.current
    if (!first) SkinLine()
    val lines = if (LocalDensity.current.fontScale > 1.2f) 4 else 2
    // 一行放不下名称和右侧说明时，说明换到名称下面，两边都不截断
    val m = androidx.compose.ui.text.rememberTextMeasurer(); val d = LocalDensity.current; val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val below = value.isNotEmpty() && remember(name, value, d, wide, icon, waiting, note) { fun w(t: String, st: TextStyle) = with(d) { m.measure(t, st, maxLines = 1).size.width.toDp().value }
        w(name, if (note.isEmpty()) Type.body else Type.bodyStrong) + w(value, Type.small) + 12 > wide - 40 - 32 - (if (icon != null) 34 else 0) - (if (arrow) 24 else 0) - (if (waiting) 20 else 0) }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (waiting) { Box(Modifier.size(10.dp).background(Color(s.flag.wait))); Spacer(Modifier.width(10.dp)) }
        if (icon != null) { GlyphIcon(icon, s.primary, 22); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(name, style = if (note.isEmpty()) Type.body else Type.bodyStrong, maxLines = lines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (note.isNotEmpty()) Text(note, style = Type.small, color = Color(s.muted), maxLines = lines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (below) Text(value, style = Type.small, color = Color(s.muted), maxLines = lines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (value.isNotEmpty() && !below) Text(value, Modifier.padding(start = 10.dp), style = Type.small, color = Color(s.muted), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (arrow) { Spacer(Modifier.width(8.dp)); GlyphIcon(Glyph.next, s.muted, 16) }
    }
}
