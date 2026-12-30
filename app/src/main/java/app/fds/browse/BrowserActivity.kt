package app.fds.browse

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.Skin
import app.fds.browse.Browser.item
import app.fds.browse.Browser.str
import app.fds.browse.Browser.num
import app.fds.browse.Browser.yes
import app.fds.plugin.PluginFloat
import kotlinx.serialization.json.JsonPrimitive

/**
 * 看内置浏览器：画面是活的，用手点、划、双指放大都行，字在下面填。登录、验证码、付款都在这里由用户自己来。
 * 用户自己能截屏；填密码时下面的框只显示圆点，智能体也截不到这一页。
 * 只认用户的手：智能体点这个页面没有反应。用户一伸手，智能体就停下，等他离开这个页面。
 */
class BrowserActivity : Activity() {
    private var page: Browser.Page? = null
    private lateinit var address: EditText; private lateinit var field: EditText; private lateinit var tabs: LinearLayout; private lateinit var screen: Screen; private lateinit var state: TextView
    private lateinit var tabRow: View; private lateinit var addressRow: View; private lateinit var fieldRow: View; private lateinit var buttonRow: View
    private val work = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fds-browser-hand").apply { isDaemon = true } }
    private val k by lazy { Skin.of(this) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun say(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent.getBooleanExtra("close", false)) { Browser.closeAll(); finish(); return }
        window.setDecorFitsSystemWindows(false); window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(layout())
        val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (androidx.core.graphics.ColorUtils.calculateLuminance(k.bg) > 0.5) light else 0, light)
        try { show(intent.getStringExtra("page")?.let(Browser::of) ?: Browser.list().firstOrNull() ?: Browser.open(this, Browser.USER, "用户")) }
        catch (e: Exception) { say("浏览器无法打开：" + (e.message ?: "")); finish() }
    }

    /** 已经开着时再打开一次：还是这一个页面，换到要看的那一页。 */
    override fun onNewIntent(i: android.content.Intent) { super.onNewIntent(i); setIntent(i)
        if (i.getBooleanExtra("close", false)) { Browser.closeAll(); finish() } else i.getStringExtra("page")?.let(Browser::of)?.let(::show) }

    private fun label(t: String, size: Float, color: Int) = TextView(this).apply { text = t; textSize = size; setTextColor(color) }
    private fun round(color: Int, edge: Int = 0) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(14).toFloat(); if (edge != 0) setStroke(maxOf(1, dp(1)), edge) }
    private fun button(t: String, main: Boolean = false, go: () -> Unit) = label(t, 14f, if (main) k.onPrimary else k.ink).apply { gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(14), 0, dp(14), 0); isClickable = true
        background = if (main) round(k.primary) else round(k.card, k.outline); setOnClickListener { go() } }
    private fun input(h: String, action: Int, v: EditText = EditText(this)) = v.apply { hint = h; textSize = 15f; setTextColor(k.ink); setHintTextColor(k.muted); background = round(k.card, k.outline); setPadding(dp(14), 0, dp(14), 0); minHeight = dp(48); isSingleLine = true; imeOptions = action or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; if (android.os.Build.VERSION.SDK_INT >= 34) setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES) }

    internal fun layout(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(k.bg); setPadding(dp(12), dp(8), dp(12), dp(8))
        // 键盘出来时整页让到它上面，不然打字的框会被盖住
        setOnApplyWindowInsetsListener { v, i -> val s = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()); val up = i.getInsets(android.view.WindowInsets.Type.ime()).bottom
            v.setPadding(s.left + dp(12), s.top + dp(8), s.right + dp(12), maxOf(s.bottom, up) + dp(8)); typing = up > s.bottom; arrange(); android.view.WindowInsets.CONSUMED }
        tabs = LinearLayout(this@BrowserActivity); tabRow = HorizontalScrollView(this@BrowserActivity).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }; addView(tabRow)
        address = input("网址", EditorInfo.IME_ACTION_GO).apply { inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or android.text.InputType.TYPE_CLASS_TEXT; setOnEditorActionListener { _, _, _ -> go(); true } }
        addressRow = LinearLayout(this@BrowserActivity).apply { setPadding(0, dp(8), 0, dp(8)); addView(address, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(button("前往", true) { go() }, LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }) }; addView(addressRow)
        screen = Screen(this@BrowserActivity); addView(android.widget.FrameLayout(this@BrowserActivity).apply { addView(screen, android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)) }, LinearLayout.LayoutParams(-1, 0, 1f))
        state = label("", 13f, k.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)) }; addView(state)
        field = input("点击网页输入框，在此输入", EditorInfo.IME_ACTION_DONE, Typing(this@BrowserActivity)).apply { setOnEditorActionListener { _, _, _ -> fill(false); true } }
        fieldRow = LinearLayout(this@BrowserActivity).apply { addView(field, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(button("填写", true) { fill(false) }, LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }) }; addView(fieldRow)
        buttonRow = LinearLayout(this@BrowserActivity).apply { setPadding(0, dp(8), 0, 0)
            fun add(v: View) = addView(v, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (childCount > 0) leftMargin = dp(6) }).also { v.setPadding(0, 0, 0, 0) }
            add(button("后退") { mine { p -> if (p.web.canGoBack()) p.web.goBack() } }); add(button("回车") { fill(true) }); add(button("刷新") { mine { it.web.reload() } })
            add(button("常驻") { page?.let { Browser.keep(it, !it.keep); say(if (it.keep) "页面保持打开，手机重启后自动恢复，耗电略有增加" else "空闲半小时后自动收起，登录状态保留"); header() } }); add(button("关闭") { page?.let { Browser.close(it.subject) }; Browser.list().firstOrNull()?.let(::show) ?: finish() }) }; addView(buttonRow)
        address.setOnFocusChangeListener { _, _ -> arrange() }
    }

    /** 正在打字时只留下网页和正在用的那个框，网页才够大；键盘收起来就都回来。 */
    private var typing = false
    private fun arrange() { fun see(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }; val top = address.isFocused
        see(tabRow, !typing); see(state, !typing); see(buttonRow, !typing); see(addressRow, !typing || top); see(fieldRow, !typing || !top); fieldRow.setPadding(0, if (typing) dp(8) else 0, 0, 0) }

    private fun header() { val p = page ?: return; tabs.removeAllViews()
        for (x in Browser.list()) tabs.addView(button((if (x.keep) "● " else "") + x.name + "：" + x.host.ifEmpty { "空白页" }, x === p) { show(x) }, LinearLayout.LayoutParams(-2, dp(48)).apply { rightMargin = dp(8) })
        if (!address.isFocused) address.setText(p.url.takeIf { it.startsWith("http") }.orEmpty())
        state.text = when { blind > 3 -> "无法显示画面，请点击「刷新」"; p.url.isEmpty() || p.url == "about:blank" -> "输入网址或关键词，点击「前往」"; p.subject == Browser.USER -> "登录后，智能体可使用该账号访问此网站"; p.yours -> "您正在操作，${p.name} 已暂停。离开本页后继续"; else -> "${p.name} 正在使用。如需自行操作，请直接点击网页" } }
    private fun show(p: Browser.Page) { page?.takeIf { it !== p }?.let(::leave); page = p; take(p); screen.start(); header() }
    private fun take(p: Browser.Page) { p.viewer = this; p.seen(true); help(p) }
    private fun leave(p: Browser.Page) { if (p.viewer !== this) return; p.viewer = null; p.seen(false); p.used = System.currentTimeMillis(); if (chosen == null) { p.yours = false; /* 正在选文件时还算用户在用 */ free(p) } }
    private fun help(p: Browser.Page) { p.asker = ::asked; p.taker = ::offered; p.picker = ::choose }
    private fun free(p: Browser.Page) { p.asker = null; p.taker = null; p.picker = null }
    /** 用户动手了。 */
    private fun mine(act: (Browser.Page) -> Unit) { val p = page ?: return; if (!p.yours) { p.yours = true; header() }; p.used = System.currentTimeMillis(); if (!p.dead) act(p) else { say("该页面已崩溃，请关闭后重新打开"); } }
    private fun go() { val u = BrowserTool.address(address.text.toString().let { if ('.' !in it && it.isNotBlank()) "https://cn.bing.com/search?q=" + android.net.Uri.encode(it) else it })
        if (CageHost.of(u).isEmpty() || PageRules.inside(CageHost.of(u))) { say("网址无效"); return }; address.clearFocus(); hide(); mine { it.web.loadUrl(u) } }
    private fun asked(m: String, done: (Boolean) -> Unit) { if (isFinishing) return done(false); android.app.AlertDialog.Builder(this).setMessage(m).setPositiveButton("确定") { _, _ -> done(true) }.setNegativeButton("取消") { _, _ -> done(false) }.setOnCancelListener { done(false) }.show() }

    // ---- 网页要文件、给文件，和它的下拉、日期 ----

    private var chosen: ((Array<android.net.Uri>?) -> Unit)? = null
    private fun choose(i: android.content.Intent, done: (Array<android.net.Uri>?) -> Unit): Boolean { chosen?.invoke(null); chosen = done
        return try { @Suppress("DEPRECATION") startActivityForResult(i, 1); true } catch (_: Exception) { chosen = null; say("未找到可选择文件的应用"); false } }
    @Deprecated("Deprecated in Java") override fun onActivityResult(r: Int, code: Int, d: android.content.Intent?) { val f = chosen ?: return; chosen = null
        val many = d?.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty(); val l = many.ifEmpty { listOfNotNull(d?.data) }
        f(if (code == RESULT_OK && l.isNotEmpty()) l.toTypedArray() else null) }
    private fun offered(o: PageFiles.Offer) { val p = page ?: return; if (o === PageFiles.NONE) return say("该文件无法获取或保存"); val agent = p.web.settings.userAgentString; val from = p.place; val c = applicationContext
        asked("下载「${o.name}」${o.sized()}，保存至手机「下载/FDS」？") { yes -> if (yes && !o.made) { app.fds.net.Downloads.start(c, PageFiles.job(o, agent, from, emptySet(), false)); say("正在后台下载，进度见通知栏") } else if (yes) { say("开始下载"); Thread { val t = try { p.save(o).let { "已保存至「下载/FDS/${it.first}」（${PageFiles.human(it.second)}）" } } catch (e: Exception) { e.message ?: "下载失败" }
            Browser.main.post { android.widget.Toast.makeText(c, t, android.widget.Toast.LENGTH_LONG).show() } }.start() } } }
    /** 手点到了下拉或日期：给一个能点的，选好再写回网页。 */
    private fun pick(x: Float, y: Float) { val p = page ?: return; work.execute { val (at, r) = try { p.deep("pick", JsonPrimitive(x), JsonPrimitive(y)) } catch (_: Exception) { return@execute }; if (r.yes("none")) return@execute
        runOnUiThread { if (!isFinishing && page === p) choices(r) { v -> work.execute { try { p.ask(at, "put", kotlinx.serialization.json.Json.parseToJsonElement(v)) } catch (_: Exception) { } } } } } }
    private fun choices(r: kotlinx.serialization.json.JsonObject, put: (String) -> Unit) {
        val all = r.num("all")?.toInt() ?: 0; val shown = (r["list"] as? kotlinx.serialization.json.JsonArray)?.size ?: 0
        val title = r.str("label").ifEmpty { "请选择" } + if (all > shown) "（共 $all 项，仅列出前 $shown 项，其余保持不变）" else ""; val b = android.app.AlertDialog.Builder(this).setTitle(title).setNegativeButton("取消", null); val l = (r["list"] as? kotlinx.serialization.json.JsonArray)?.map { it as kotlinx.serialization.json.JsonObject }
        if (l != null) { val names = l.map { it.str("t") + if (it.yes("off")) "（不能选）" else "" }.toTypedArray(); val on = l.map { it.yes("on") }.toBooleanArray()
            if (r.yes("many")) b.setMultiChoiceItems(names, on) { d, n, v -> if (l[n].yes("off")) (d as android.app.AlertDialog).listView.setItemChecked(n, !v) else on[n] = v }.setPositiveButton("确定") { _, _ -> put(on.indices.filter { on[it] }.toString()) }.show()
            else b.setSingleChoiceItems(names, on.indexOf(true)) { d, n -> if (l[n].yes("off")) say("该选项不可用") else { put("[$n]"); d.dismiss() } }.show()
            return }
        val c = java.util.Calendar.getInstance(); val now = r.str("now"); val f = java.util.Locale.US
        Regex("(\\d{4})-(\\d{2})-(\\d{2})").find(now)?.let { c.set(it.groupValues[1].toInt(), it.groupValues[2].toInt() - 1, it.groupValues[3].toInt()) }; Regex("(\\d{2}):(\\d{2})").find(now)?.let { c.set(java.util.Calendar.HOUR_OF_DAY, it.groupValues[1].toInt()); c.set(java.util.Calendar.MINUTE, it.groupValues[2].toInt()) }
        fun time(go: (String) -> Unit) = android.app.TimePickerDialog(this, { _, h, m -> go(String.format(f, "%02d:%02d", h, m)) }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true).show()
        fun day(go: (String) -> Unit) = android.app.DatePickerDialog(this, { _, y, m, d -> go(String.format(f, "%04d-%02d-%02d", y, m + 1, d)) }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
        when (r.str("when")) { "date" -> day { put("\"$it\"") }; "time" -> time { put("\"$it\"") }; "datetime-local" -> day { d -> time { t -> put("\"${d}T$t\"") } }; "month" -> day { put("\"${it.take(7)}\"") }
            else -> say("该输入框暂时仅支持由智能体填写") }
    }
    private fun hide() = getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(address.windowToken, 0)
    /** 下面的框里是从网页哪个框拿来的字（空 = 不是拿来的），和拿来时的样子。没动过就跟着网页走，动过就等用户点「填进去」。 */
    private var from = ""; private var base = ""
    private fun put(id: String, t: String) { from = id; base = t; if (field.text.toString() != t) { field.setText(t); field.setSelection(field.text.length) } }
    /** 把字交给网页里正选中的框：从那个框拿来改的就整个换掉，删光了也算；密码也是整个换掉，不留下来。 */
    private fun fill(enter: Boolean) { val t = field.text.toString(); val id = from; val send = if (id.isEmpty()) t.isNotEmpty() else t != base; if (!send && !enter) return
        mine { p -> work.execute { val r = try { if (send) p.deep("fill", JsonPrimitive(t), JsonPrimitive(id)).second else null } catch (_: Exception) { null }; val ok = !send || r?.yes("ok") == true
            if (enter && ok) p.key(KeyEvent.KEYCODE_ENTER)
            runOnUiThread { if (!ok && r?.yes("cut") == true) say("网页未完整接受输入内容" + (r.num("max")?.toInt()?.let { "，该输入框最多 $it 个字符" } ?: "") + "，未提交。输入内容已保留") else if (!ok) say("请先点击网页中的输入位置") else if (id.isEmpty()) put("", "") else if (from == id) base = t; if (ok) field.postDelayed(::aim, 300) } } } }
    /** 下面的框已经空了还按删除：删网页里光标前面的一个字。密码、带格式的长文章这样删。 */
    private fun erase() { if (from.isEmpty()) mine { p -> work.execute { try { p.key(KeyEvent.KEYCODE_DEL) } catch (_: Exception) { } } } }
    private inner class Typing(c: Context) : EditText(c) {
        override fun onKeyDown(code: Int, e: KeyEvent): Boolean { if (code == KeyEvent.KEYCODE_DEL && text.isEmpty()) { erase(); return true }; return super.onKeyDown(code, e) }
        // 有的输入法不按键，直接说「删掉前面一个字」
        override fun onCreateInputConnection(o: EditorInfo): android.view.inputmethod.InputConnection? = super.onCreateInputConnection(o)?.let { object : android.view.inputmethod.InputConnectionWrapper(it, true) {
            override fun deleteSurroundingText(n: Int, after: Int): Boolean { if (n > 0 && text.isEmpty()) { erase(); return true }; return super.deleteSurroundingText(n, after) }
            override fun deleteSurroundingTextInCodePoints(n: Int, after: Int): Boolean { if (n > 0 && text.isEmpty()) { erase(); return true }; return super.deleteSurroundingTextInCodePoints(n, after) } } }
    }

    /** 看网页里选中的是哪个框：把里面的字拿下来给用户改。是密码框就只显示圆点，键盘也不记；下面还有字时不变回来，免得露出来。 */
    private var secret = false; private val aiming = java.util.concurrent.atomic.AtomicBoolean()
    private fun aim() { val p = page ?: return; if (p.dead || !aiming.compareAndSet(false, true)) return
        try { work.execute { val r = try { if (p.yours) p.made(false); p.deep("box").second } catch (_: Exception) { null } finally { aiming.set(false) }
            runOnUiThread { if (r != null && !isFinishing && page === p) aimed(r) } } } catch (_: java.util.concurrent.RejectedExecutionException) { aiming.set(false) } }
    private fun aimed(r: kotlinx.serialization.json.JsonObject) { val on = r.yes("secret"); val id = r.str("id"); val now = field.text.toString()
        if (now == base) { if (on || id.isEmpty()) put("", "") else if (id != from || r.str("text") != base) put(id, r.str("text")) } else if (id != from) from = ""
        if (on != secret && (on || field.text.isEmpty() || from.isNotEmpty())) { secret = on; val text = android.text.InputType.TYPE_CLASS_TEXT
            field.inputType = if (on) text or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else text; field.typeface = android.graphics.Typeface.DEFAULT; field.setSelection(field.text.length)
            field.hint = if (on) "在此输入密码，仅提交给该网页" else "点击网页输入框，在此输入" } }

    private val watch = object : Runnable { override fun run() { val p = page; if (p != null && Browser.of(p.subject) !== p) { say("该页面已关闭"); Browser.list().firstOrNull()?.let(::show) ?: run { finish(); return } }; header(); aim(); Browser.main.postDelayed(this, 1_000) } }
    override fun onStart() { super.onStart(); Browser.lookers.add(this); page?.let { take(it); screen.start() }; Browser.main.post(watch) }
    override fun onStop() { Browser.lookers.remove(this); Browser.main.removeCallbacks(watch); screen.stop(); page?.let(::leave); super.onStop() }
    override fun onDestroy() { chosen?.let { it(null) }; chosen = null; page?.takeIf { !it.watched }?.let { it.yours = false; free(it) }; work.shutdown(); super.onDestroy() }

    private var blind = 0

    /** 网页的画面画在这里：有新画面才拷，最多一秒三十张；手的位置换算回网页的大小。 */
    internal inner class Screen(c: Context) : View(c) {
        // 三张轮着用：一张正显示，一张可能还在往屏幕上送，一张在拷
        private val sheets = arrayOfNulls<Bitmap>(3); private var next = 0; private var now: Bitmap? = null; private var on = false; private var busy = false; private var last = 0L
        private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG); private val area = android.graphics.Rect()
        private var hand = false; private var x0 = 0f; private var y0 = 0f; private var t0 = 0L
        init { contentDescription = "网页画面"; setBackgroundColor(-1) }
        override fun onMeasure(w: Int, h: Int) { val mw = MeasureSpec.getSize(w); val mh = MeasureSpec.getSize(h); val z = minOf(mw.toFloat() / Browser.W, mh.toFloat() / Browser.H); setMeasuredDimension((Browser.W * z).toInt(), (Browser.H * z).toInt()) }
        override fun onDraw(c: android.graphics.Canvas) { val b = now ?: return; area.set(0, 0, width, height); c.drawBitmap(b, null, area, paint) }
        fun start() { on = true; now = null; blind = 0; page?.fresh = true; invalidate(); Browser.main.removeCallbacks(turn); Browser.main.post(turn) }
        fun stop() { on = false; Browser.main.removeCallbacks(turn); now = null; sheets.fill(null) }
        private val turn: Runnable = Runnable { step() }
        private fun step() { val p = page ?: return; if (!on || busy) return; val t = android.os.SystemClock.uptimeMillis()
            // 没有新画面就不拷；一秒还是补一次，免得漏掉
            if (!p.fresh && t - last < 1_000) { Browser.main.postDelayed(turn, 33); return }
            val b = sheets[next] ?: Bitmap.createBitmap(Browser.W, Browser.H, Bitmap.Config.ARGB_8888).also { sheets[next] = it }; busy = true; last = t
            p.copy(b) { ok -> busy = false; if (on && page === p) { if (ok) { now = b; next = (next + 1) % sheets.size; blind = 0; invalidate() } else { blind++; p.fresh = true } }
                if (on) { Browser.main.removeCallbacks(turn); Browser.main.postDelayed(turn, if (ok) maxOf(1L, 33 - (android.os.SystemClock.uptimeMillis() - t)) else 300L) } } }
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) hand = PluginFloat.byHand(e.flags, e.deviceId)
            if (!hand) return true
            val m = MotionEvent.obtain(e); m.transform(android.graphics.Matrix().apply { setScale(Browser.W.toFloat() / width, Browser.H.toFloat() / height) }); mine { it.touch(m) }
            when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; t0 = e.eventTime; page?.hook() }; MotionEvent.ACTION_POINTER_DOWN -> t0 = 0L
                MotionEvent.ACTION_UP -> if (e.eventTime - t0 < 500 && kotlin.math.hypot(e.x - x0, e.y - y0) < android.view.ViewConfiguration.get(context).scaledTouchSlop) { pick(m.x, m.y); postDelayed(::aim, 300) } }
            m.recycle(); return true
        }
    }
}
