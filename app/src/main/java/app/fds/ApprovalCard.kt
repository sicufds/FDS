package app.fds

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.core.cage.CageNetworkPolicy.Level

/**
 * 授权弹窗的内容。悬浮窗和整页确认（系统设置等页面会隐藏悬浮窗）用同一份，看到的完全一样。
 * 排版由创始人定：标题居中，一行勾选，允许在上、拒绝在下。长期放行不在这里给，只在权限管理里设置。
 */
internal object ApprovalCard {
    const val DENY = 0
    /** 允许，没有勾选。 */
    const val ALLOW = 1
    /** 允许，且勾着那一行。 */
    const val ALLOW_CHECKED = 2
    /** 到时间没人回应。只交给会区分它的调用方（外部智能体的一步操作），其他地方一律当作 [DENY]。 */
    const val UNANSWERED = -1
    /** 说明太长、没有单独一句话时用的标题。 */
    const val PLAIN = "请求执行操作"

    class Spec(
        val title: String,
        val who: String,
        /** 要做的事，一句话。 */
        val headline: String,
        val body: String = "",
        /** 工具名，等宽小字；终端里也用同一个名字。 */
        val tool: String = "",
        val avatarKey: String? = null,
        val level: Level? = null,
        /** 长期申请：从哪一级到哪一级。 */
        val change: Pair<Level, Level>? = null,
        /** 勾选行的文字；空 = 没有这一行。 */
        val check: String = "",
        val checked: Boolean = false,
        /** 勾选行下面的说明，随勾选变化。 */
        val noteOn: String = "",
        val noteOff: String = ""
    )

    const val TEMP = "AI 申请临时权限"
    const val LONG = "AI 申请长期权限"
    const val PLUGIN = "插件申请临时权限"

    /** 把一段说明拆成「一句话」和「其余」。第一行太长时整段放进正文，不截断：用户要看到全部内容。 */
    fun split(text: String): Pair<String, String> {
        val t = text.trim(); val first = t.substringBefore('\n').trim()
        return if (first.length in 1..40) first to t.substringAfter('\n', "").trim() else PLAIN to t
    }

    /** 整页确认的底板：卡片居中，后面压暗。 */
    fun page(c: Context, card: View): View {
        val d = c.resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        val frame = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(16), dp(48), dp(16), dp(16)); setBackgroundColor(0xAA000000.toInt())
            addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER })
        }
        return android.widget.ScrollView(c).apply {
            isFillViewport = true
            addView(frame, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    fun view(c: Context, s: Spec, maxBody: Int, pick: (Int) -> Unit): View {
        val skin = Skin.of(c); val d = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
            text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        }
        fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        fun row() = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0, start: Int = 0) =
            LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top); marginStart = dp(start) }

        val root = column().apply {
            background = GradientDrawable().apply { setColor(skin.card); cornerRadius = 16 * d; setStroke(dp(1), skin.cardEdge) }
            clipToOutline = true
        }
        root.addView(text(s.title, 22f, Skin.ON_BLOCK, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(18), dp(16), dp(18)); background = BlockDrawable(d, skin, 25f, 32f)
        }, lp())

        val main = column().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        root.addView(main, lp())
        val inner = column()
        val head = row()
        head.addView(avatar(c, s, skin, d), LinearLayout.LayoutParams(dp(44), dp(44)))
        val names = column()
        val who = row()
        who.addView(text(s.who, 13f, skin.muted))
        s.level?.let { l -> who.addView(ImageView(c).apply {
            setImageDrawable(LevelDrawable(d, l, skin.primary, 15f)); contentDescription = CageAccess.label(l) }, lp(dp(15), dp(15), start = 6)) }
        names.addView(who)
        names.addView(text(s.headline, 17f, skin.ink, true))
        head.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        inner.addView(head, lp())
        s.change?.let { (from, to) ->
            val box = row().apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(14), dp(8), dp(14))
                background = GradientDrawable().apply { setColor(skin.bg); cornerRadius = 12 * d } }
            fun one(l: Level, color: Int) = column().apply { gravity = Gravity.CENTER_HORIZONTAL
                addView(ImageView(c).apply { setImageDrawable(LevelDrawable(d, l, color, 44f)) }, LinearLayout.LayoutParams(dp(44), dp(44)))
                addView(text(CageAccess.label(l), 13f, skin.ink, true), lp(ViewGroup.LayoutParams.WRAP_CONTENT, top = 6)) }
            box.addView(one(from, skin.muted))
            box.addView(text("→", 22f, skin.muted).apply { setPadding(dp(22), 0, dp(22), 0) })
            box.addView(one(to, skin.primary))
            inner.addView(box, lp(top = 14))
        }
        if (s.body.isNotBlank()) inner.addView(text(s.body, 13f, skin.ink).apply { setLineSpacing(3 * d, 1f) }, lp(top = 12))
        if (s.tool.isNotBlank()) inner.addView(text(s.tool, 13f, skin.muted).apply { typeface = Typeface.MONOSPACE }, lp(top = 8))
        main.addView(MaxHeightScrollView(c, maxBody).apply { addView(inner) }, lp())

        var on = s.checked
        if (s.check.isNotEmpty()) {
            main.addView(View(c).apply { setBackgroundColor(skin.line) }, lp(h = dp(1), top = 14))
            val note = text("", 13f, skin.muted).apply { gravity = Gravity.CENTER_HORIZONTAL }
            fun sync(b: CheckBox) {
                b.buttonDrawable = TickDrawable(d, skin.primary, on)
                note.text = if (on) s.noteOn else s.noteOff
                note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
            }
            val b = CheckBox(c).apply {
                text = s.check; textSize = 15f; setTextColor(skin.ink); minHeight = dp(48); minimumHeight = dp(48); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(12), 0, dp(12)); background = null
                isChecked = on; sync(this); setOnCheckedChangeListener { v, x -> on = x; sync(v as CheckBox) }
            }
            main.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2) })
            main.addView(note, lp())
        }

        fun decide(label: String, k: Skin.Decide, bold: Boolean) = Button(c).apply {
            text = label; textSize = 15f; setTextColor(k.text); isAllCaps = false; stateListAnimator = null; minHeight = 0; minimumHeight = 0
            setPadding(dp(16), 0, dp(16), 0); background = DecideDrawable(d, k); if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        }
        val yes = decide("允许", skin.allow, true)
        // 防误触（可选，默认关）：弹出 1.5 秒后才能用，而且只认长按；「拒绝」随时点
        if (app.fds.update.AntiMistouch.on(c)) {
            yes.text = "允许 · 长按"; yes.isEnabled = false; yes.alpha = .55f
            yes.setOnLongClickListener { pick(if (on && s.check.isNotEmpty()) ALLOW_CHECKED else ALLOW); true }
            yes.postDelayed({ yes.isEnabled = true; yes.alpha = 1f }, app.fds.update.AntiMistouch.DELAY_MS)
        } else yes.setOnClickListener { pick(if (on && s.check.isNotEmpty()) ALLOW_CHECKED else ALLOW) }
        main.addView(yes, lp(h = dp(48), top = 14))
        main.addView(decide("拒绝", skin.deny, false).apply { setOnClickListener { pick(DENY) } }, lp(h = dp(48), top = 10))
        return root
    }

    /** 用户换过的头像优先；没换过的用名字第一个字。 */
    private fun avatar(c: Context, s: Spec, skin: Skin, d: Float): View {
        val img = s.avatarKey?.let { AgentAvatars.load(c, it) }
        if (img != null) return ImageView(c).apply {
            setImageBitmap(img); scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(skin.selected) }; clipToOutline = true
        }
        return TextView(c).apply {
            text = s.who.trim().take(1); textSize = 17f; gravity = Gravity.CENTER; setTextColor(Skin.ON_BLOCK)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(skin.block) }
        }
    }
}
