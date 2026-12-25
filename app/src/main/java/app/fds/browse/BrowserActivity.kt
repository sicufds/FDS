package app.fds.browse

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.Skin
import app.fds.browse.Browser.item
import app.fds.browse.Browser.str
import app.fds.browse.Browser.yes
import app.fds.plugin.PluginFloat
import kotlinx.serialization.json.JsonPrimitive

/**
 * 看内置浏览器：画面是活的，用手点、划、双指放大都行，字在下面填。登录、验证码、付款都在这里由用户自己来。
 * 只认用户的手：智能体点这个页面没有反应。用户一伸手，智能体就停下，等他离开这个页面。
 */
class BrowserActivity : Activity() {
    private var page: Browser.Page? = null
    private lateinit var address: EditText; private lateinit var field: EditText; private lateinit var tabs: LinearLayout; private lateinit var screen: Screen; private lateinit var state: TextView
    private val work = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fds-browser-hand").apply { isDaemon = true } }
    private val k by lazy { Skin.of(this) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun say(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent.getBooleanExtra("close", false)) { Browser.closeAll(); finish(); return }
        // 这里会填密码：不让截图和录屏拍到
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(layout())
        try { show(intent.getStringExtra("page")?.let(Browser::of) ?: Browser.list().firstOrNull() ?: Browser.open(this, Browser.USER, "我")) }
        catch (e: Exception) { say("浏览器打不开：" + (e.message ?: "")); finish() }
    }

    private fun label(t: String, size: Float, color: Int) = TextView(this).apply { text = t; textSize = size; setTextColor(color) }
    private fun round(color: Int, edge: Int = 0) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(14).toFloat(); if (edge != 0) setStroke(maxOf(1, dp(1)), edge) }
    private fun button(t: String, main: Boolean = false, go: () -> Unit) = label(t, 14f, if (main) k.onPrimary else k.ink).apply { gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(14), 0, dp(14), 0); isClickable = true
        background = if (main) round(k.primary) else round(k.card, k.outline); setOnClickListener { go() } }
    private fun input(h: String, action: Int) = EditText(this).apply { hint = h; textSize = 15f; setTextColor(k.ink); setHintTextColor(k.muted); background = round(k.card, k.outline); setPadding(dp(14), 0, dp(14), 0); minHeight = dp(48); isSingleLine = true; imeOptions = action or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; if (android.os.Build.VERSION.SDK_INT >= 34) setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES) }

    internal fun layout(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(k.bg); fitsSystemWindows = true; setPadding(dp(12), dp(8), dp(12), dp(8))
        tabs = LinearLayout(this@BrowserActivity); addView(HorizontalScrollView(this@BrowserActivity).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
        address = input("网址", EditorInfo.IME_ACTION_GO).apply { inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or android.text.InputType.TYPE_CLASS_TEXT; setOnEditorActionListener { _, _, _ -> go(); true } }
        addView(LinearLayout(this@BrowserActivity).apply { setPadding(0, dp(8), 0, dp(8)); addView(address, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(button("前往", true) { go() }, LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }) })
        screen = Screen(this@BrowserActivity); addView(android.widget.FrameLayout(this@BrowserActivity).apply { addView(screen, android.widget.FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)) }, LinearLayout.LayoutParams(-1, 0, 1f))
        state = label("", 13f, k.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)) }; addView(state)
        field = input("点网页里的框，再在这里打字", EditorInfo.IME_ACTION_DONE).apply { setOnEditorActionListener { _, _, _ -> fill(false); true } }
        addView(LinearLayout(this@BrowserActivity).apply { addView(field, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(button("填进去", true) { fill(false) }, LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }) })
        addView(LinearLayout(this@BrowserActivity).apply { setPadding(0, dp(8), 0, 0)
            fun add(v: View) = addView(v, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (childCount > 0) leftMargin = dp(6) }).also { v.setPadding(0, 0, 0, 0) }
            add(button("后退") { mine { p -> if (p.web.canGoBack()) p.web.goBack() } }); add(button("回车") { fill(true) }); add(button("刷新") { mine { it.web.reload() } })
            add(button("常驻") { page?.let { Browser.keep(it, !it.keep); say(if (it.keep) "它会一直开着，手机重启后也会自己打开。会多用一点电" else "空闲半小时会收起来，登录还在"); header() } }); add(button("关掉") { page?.let { Browser.close(it.subject) }; Browser.list().firstOrNull()?.let(::show) ?: finish() }) })
    }

    private fun header() { val p = page ?: return; tabs.removeAllViews()
        for (x in Browser.list()) tabs.addView(button((if (x.keep) "● " else "") + x.name + "：" + x.host.ifEmpty { "空白页" }, x === p) { show(x) }, LinearLayout.LayoutParams(-2, dp(48)).apply { rightMargin = dp(8) })
        if (!address.isFocused) address.setText(p.url.takeIf { it.startsWith("http") }.orEmpty())
        state.text = when { p.subject == Browser.USER -> "登录一次，以后智能体也能用这个账号打开这个网站"; p.yours -> "你在操作，${p.name} 停下了。离开这个页面它就接着做"; else -> "${p.name} 在用。想自己来，直接点网页" } }
    private fun show(p: Browser.Page) { page?.let { it.showOn(null); it.watched = false; it.yours = false; free(it) }; page = p; p.watched = true; help(p); screen.attach(); header() }
    private fun help(p: Browser.Page) { p.asker = ::asked; p.taker = ::offered; p.picker = ::choose }
    private fun free(p: Browser.Page) { p.asker = null; p.taker = null; p.picker = null }
    /** 用户动手了。 */
    private fun mine(act: (Browser.Page) -> Unit) { val p = page ?: return; if (!p.yours) { p.yours = true; header() }; p.used = System.currentTimeMillis(); if (!p.dead) act(p) else { say("这个页面崩溃了，关掉再打开"); } }
    private fun go() { val u = BrowserTool.address(address.text.toString().let { if ('.' !in it && it.isNotBlank()) "https://cn.bing.com/search?q=" + android.net.Uri.encode(it) else it })
        if (CageHost.of(u).isEmpty() || PageRules.inside(CageHost.of(u))) { say("网址不对"); return }; address.clearFocus(); hide(); mine { it.web.loadUrl(u) } }
    private fun asked(m: String, done: (Boolean) -> Unit) { if (isFinishing) return done(false); android.app.AlertDialog.Builder(this).setMessage(m).setPositiveButton("确定") { _, _ -> done(true) }.setNegativeButton("取消") { _, _ -> done(false) }.setOnCancelListener { done(false) }.show() }

    // ---- 网页要文件、给文件，和它的下拉、日期 ----

    private var chosen: ((Array<android.net.Uri>?) -> Unit)? = null
    private fun choose(i: android.content.Intent, done: (Array<android.net.Uri>?) -> Unit): Boolean { chosen?.invoke(null); chosen = done
        return try { @Suppress("DEPRECATION") startActivityForResult(i, 1); true } catch (_: Exception) { chosen = null; say("手机上没有能选文件的应用"); false } }
    @Deprecated("Deprecated in Java") override fun onActivityResult(r: Int, code: Int, d: android.content.Intent?) { val f = chosen ?: return; chosen = null
        val many = d?.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty(); val l = many.ifEmpty { listOfNotNull(d?.data) }
        f(if (code == RESULT_OK && l.isNotEmpty()) l.toTypedArray() else null) }
    private fun offered(o: PageFiles.Offer) { val p = page ?: return; if (o === PageFiles.NONE) return say("这个文件是网页自己拼出来的，存不下来"); val agent = p.web.settings.userAgentString; val from = p.place; val c = applicationContext
        asked("下载「${o.name}」${o.sized()}，存到手机的「下载/FDS」？") { yes -> if (yes) { say("开始下载"); Thread { val t = try { PageFiles.save(c, o, agent, from).let { "已存到「下载/FDS/${it.first}」（${PageFiles.human(it.second)}）" } } catch (e: Exception) { e.message ?: "没有下载成" }
            Browser.main.post { android.widget.Toast.makeText(c, t, android.widget.Toast.LENGTH_LONG).show() } }.start() } } }
    /** 手点到了下拉或日期：给一个能点的，选好再写回网页。 */
    private fun pick(x: Float, y: Float) { val p = page ?: return; work.execute { val r = try { p.js("__fdsp.pick($x,$y)") } catch (_: Exception) { return@execute }; if (r.yes("none")) return@execute
        runOnUiThread { if (!isFinishing && page === p) choices(r) { v -> work.execute { try { p.js("__fdsp.put($v)") } catch (_: Exception) { } } } } } }
    private fun choices(r: kotlinx.serialization.json.JsonObject, put: (String) -> Unit) {
        val title = r.str("label").ifEmpty { "请选择" }; val b = android.app.AlertDialog.Builder(this).setTitle(title).setNegativeButton("取消", null); val l = (r["list"] as? kotlinx.serialization.json.JsonArray)?.map { it as kotlinx.serialization.json.JsonObject }
        if (l != null) { val names = l.map { it.str("t") + if (it.yes("off")) "（不能选）" else "" }.toTypedArray(); val on = l.map { it.yes("on") }.toBooleanArray()
            if (r.yes("many")) b.setMultiChoiceItems(names, on) { d, n, v -> if (l[n].yes("off")) (d as android.app.AlertDialog).listView.setItemChecked(n, !v) else on[n] = v }.setPositiveButton("确定") { _, _ -> put(on.indices.filter { on[it] }.toString()) }.show()
            else b.setSingleChoiceItems(names, on.indexOf(true)) { d, n -> if (l[n].yes("off")) say("这一项不能选") else { put("[$n]"); d.dismiss() } }.show()
            return }
        val c = java.util.Calendar.getInstance(); val now = r.str("now"); val f = java.util.Locale.US
        Regex("(\\d{4})-(\\d{2})-(\\d{2})").find(now)?.let { c.set(it.groupValues[1].toInt(), it.groupValues[2].toInt() - 1, it.groupValues[3].toInt()) }; Regex("(\\d{2}):(\\d{2})").find(now)?.let { c.set(java.util.Calendar.HOUR_OF_DAY, it.groupValues[1].toInt()); c.set(java.util.Calendar.MINUTE, it.groupValues[2].toInt()) }
        fun time(go: (String) -> Unit) = android.app.TimePickerDialog(this, { _, h, m -> go(String.format(f, "%02d:%02d", h, m)) }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true).show()
        fun day(go: (String) -> Unit) = android.app.DatePickerDialog(this, { _, y, m, d -> go(String.format(f, "%04d-%02d-%02d", y, m + 1, d)) }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
        when (r.str("when")) { "date" -> day { put("\"$it\"") }; "time" -> time { put("\"$it\"") }; "datetime-local" -> day { d -> time { t -> put("\"${d}T$t\"") } }; "month" -> day { put("\"${it.take(7)}\"") }
            else -> say("这个框暂时只能让智能体填") }
    }
    private fun hide() = getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(address.windowToken, 0)
    /** 把字填进网页里正选中的框。密码也从这里填，只交给网页，不留下来。 */
    private fun fill(enter: Boolean) { val t = field.text.toString(); if (t.isEmpty() && !enter) return
        mine { p -> work.execute { val r = try { if (t.isEmpty()) null else p.js("(function(){let e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;while(e&&e.tagName==='IFRAME'&&e.contentDocument)e=e.contentDocument.activeElement;if(!e||!('value'in e||e.isContentEditable))return JSON.stringify({none:true});return JSON.stringify({ok:e.ownerDocument.execCommand('insertText',false,${JsonPrimitive(t)})})})()") } catch (_: Exception) { null }
            if (enter && (t.isEmpty() || r?.yes("ok") == true)) p.key(KeyEvent.KEYCODE_ENTER)
            runOnUiThread { if (t.isEmpty() || r?.yes("ok") == true) field.setText("") else say("先点一下网页里要填的地方") } } } }

    private val watch = object : Runnable { override fun run() { val p = page; if (p != null && Browser.of(p.subject) !== p) { say("这个页面已经关了"); Browser.list().firstOrNull()?.let(::show) ?: run { finish(); return } }; header(); Browser.main.postDelayed(this, 1_000) } }
    override fun onStart() { super.onStart(); page?.let { it.watched = true; help(it); screen.attach() }; Browser.main.post(watch) }
    override fun onStop() { Browser.main.removeCallbacks(watch); page?.let { it.showOn(null); it.watched = false; it.used = System.currentTimeMillis(); if (chosen == null) { it.yours = false; /* 正在选文件时还算用户在用 */ free(it) } }; super.onStop() }
    override fun onDestroy() { chosen?.let { it(null) }; chosen = null; page?.takeIf { !it.watched }?.let { it.yours = false; free(it) }; work.shutdown(); super.onDestroy() }

    /** 网页的画面直接画在这里；手的位置换算回网页的大小。 */
    internal inner class Screen(c: Context) : SurfaceView(c), SurfaceHolder.Callback {
        private var ready = false; private var hand = false; private var x0 = 0f; private var y0 = 0f; private var t0 = 0L
        init { holder.setFixedSize(Browser.W, Browser.H); holder.addCallback(this); contentDescription = "网页画面" }
        override fun onMeasure(w: Int, h: Int) { val mw = MeasureSpec.getSize(w); val mh = MeasureSpec.getSize(h); val z = minOf(mw.toFloat() / Browser.W, mh.toFloat() / Browser.H); setMeasuredDimension((Browser.W * z).toInt(), (Browser.H * z).toInt()) }
        fun attach() { if (ready) page?.showOn(holder.surface) }
        override fun surfaceCreated(s: SurfaceHolder) {}
        override fun surfaceChanged(s: SurfaceHolder, f: Int, w: Int, h: Int) { ready = true; attach() }
        override fun surfaceDestroyed(s: SurfaceHolder) { ready = false; page?.showOn(null) }
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) hand = PluginFloat.byHand(e.flags, e.deviceId)
            if (!hand) return true
            val m = MotionEvent.obtain(e); m.transform(android.graphics.Matrix().apply { setScale(Browser.W.toFloat() / width, Browser.H.toFloat() / height) }); mine { it.touch(m) }
            when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; t0 = e.eventTime; page?.hook() }; MotionEvent.ACTION_POINTER_DOWN -> t0 = 0L
                MotionEvent.ACTION_UP -> if (e.eventTime - t0 < 500 && kotlin.math.hypot(e.x - x0, e.y - y0) < android.view.ViewConfiguration.get(context).scaledTouchSlop) pick(m.x, m.y) }
            m.recycle(); return true
        }
    }
}
