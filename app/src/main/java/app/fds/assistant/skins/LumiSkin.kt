package app.fds.assistant.skins

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.SystemClock
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import app.fds.LumiImages
import app.fds.R
import app.fds.assistant.AssistantEmotion
import app.fds.assistant.AssistantHost
import app.fds.assistant.AssistantSkin
import app.fds.assistant.AssistantState
import kotlin.math.abs

/**
 * Lumi skin: still pictures for every state and expression plus "pseudo animation"
 * (breathing, swaying, bobbing, a hop when done). Drag to move, tap to open the input panel.
 */
class LumiSkin : AssistantSkin {
    private var view: ImageView? = null
    private var host: AssistantHost? = null
    private var motion: Animator? = null
    private val handler = Handler(Looper.getMainLooper())
    /**
     * Pictures are decoded only when a state is first shown and only the last few stay in memory
     * (about 36 pictures used to be decoded at once, around 20 MB). "idle" is the fallback, so it is never dropped.
     */
    private class Pictures {
        val loaders = HashMap<String, () -> Drawable?>()
        private val cache = object : LinkedHashMap<String, Drawable>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Drawable>): Boolean =
                size > KEEP && eldest.key != "idle"
        }

        operator fun get(key: String): Drawable? {
            synchronized(cache) { cache[key]?.let { return it } }
            val d = loaders[key]?.invoke() ?: return null
            synchronized(cache) { cache[key] = d }
            return d
        }

        /** 常用的几张在后台先解码好，第一次切换状态时不会卡一下。 */
        fun prefetch(keys: List<String>) {
            Thread {
                for (k in keys) { try { get(k) } catch (e: Exception) { } }
            }.start()
        }

        fun clear() { synchronized(cache) { cache.clear() }; loaders.clear() }
        fun isNotEmpty(): Boolean = loaders.isNotEmpty()

        companion object { const val KEEP = 5 }
    }

    private val pictures = Pictures()

    // Performance: endless animations keep the whole screen redrawing. At rest (idle / asleep) she now breathes for
    // one cycle, then stays still for a few seconds; and everything stops while the screen is off.
    private var lastPlayed = AssistantState.IDLE
    private var screenOn = true
    private val restart = Runnable {
        if (view != null && screenOn) play(lastPlayed)
    }
    private var screenReceiver: android.content.BroadcastReceiver? = null

    private fun watchScreen(context: Context) {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i?.action == Intent.ACTION_SCREEN_OFF) {
                    screenOn = false
                    handler.removeCallbacks(restart)
                    motion?.cancel()
                } else if (i?.action == Intent.ACTION_SCREEN_ON) {
                    screenOn = true
                    if (view != null) play(lastPlayed)
                }
            }
        }
        val f = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) context.applicationContext.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
            else context.applicationContext.registerReceiver(r, f)
            screenReceiver = r
        } catch (e: Exception) {
            // without it she just keeps the calm resting cycle
        }
    }
    private var state = AssistantState.IDLE
    private var emotionKey: String? = null
    private var reaction: String? = null
    private val tapTimes = ArrayList<Long>()
    private val clearEmotion = Runnable {
        emotionKey = null
        refresh()
    }
    // A single tap opens the input panel only after a short pause, so quick repeated taps can poke her instead.
    private val openInputLater = Runnable {
        if (view != null) host?.openInput()
    }
    private val clearReaction = Runnable {
        reaction = null
        refresh()
    }
    private val backToIdle = Runnable { onState(AssistantState.IDLE, null) }

    // Calm state changes: a busy look (thinking/working/waiting) is only allowed while a task is really running,
    // two busy looks in a row each stay on screen a little while, and pictures cross-fade instead of jumping.
    private var shownKey: String? = null
    private var loadedGpt = false
    private var lastChange = 0L
    private var pendingState: AssistantState? = null
    private var idleTicks = 0
    private val applyPending = Runnable {
        val s = pendingState
        pendingState = null
        if (s != null) applyState(s)
    }
    private val watchdog = object : Runnable {
        override fun run() {
            val h = host
            if (view == null || h == null) return
            if (isBusy(state) && !h.isRunning) {
                idleTicks++
                if (idleTicks >= 2) {
                    idleTicks = 0
                    handler.removeCallbacks(applyPending)
                    pendingState = null
                    applyState(AssistantState.IDLE)
                }
            } else {
                idleTicks = 0
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun isBusy(s: AssistantState) =
        s == AssistantState.THINKING || s == AssistantState.WORKING || s == AssistantState.WAITING

    // Edge docking: at a screen edge she peeks out with half her body. While docked, touching anything else
    // on the screen makes her "doze off" (taps on her do nothing) until the screen has been left alone for 3 s.
    private var params: WindowManager.LayoutParams? = null
    private var sizePx = 0
    private var docked = false
    private var dormant = false
    private var slide: ValueAnimator? = null
    private val wake = Runnable {
        dormant = false
        view?.alpha = AWAKE_ALPHA
        refresh()
    }

    override fun attach(context: Context, host: AssistantHost) {
        if (view != null) return
        this.host = host
        try { app.fds.GptChan.sync(context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)) } catch (e: Exception) { }
        loadPictures(context)
        val density = context.resources.displayMetrics.density
        // The window is bigger than the picture, so swaying and hopping are never cut off by the window edge.
        val pad = (10 * density).toInt()
        val size = (104 * density).toInt() + pad * 2

        val img = ImageView(context)
        img.setImageDrawable(pictures["idle"])
        img.scaleType = ImageView.ScaleType.FIT_CENTER
        img.setPadding(pad, pad, pad, pad)
        img.clipToOutline = false
        img.alpha = AWAKE_ALPHA

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // NO_LIMITS lets her sit half off-screen; WATCH_OUTSIDE_TOUCH tells us (only "something was touched",
            // never where or what) when the user touches the rest of the screen.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        params = lp
        sizePx = size
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (4 * density).toInt()
        lp.y = (220 * density).toInt()

        val slop = ViewConfiguration.get(context).scaledTouchSlop
        img.setOnTouchListener(object : View.OnTouchListener {
            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false
            var longPressed = false
            var ignoring = false
            var lastDozeTap = 0L
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val longPress = Runnable {
                if (!moved) {
                    longPressed = true
                    if (docked) undock()
                    host.startVoice()
                }
            }

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_OUTSIDE -> {
                        if (docked) {
                            dormant = true
                            v.alpha = DORMANT_ALPHA
                            refresh()
                            handler.removeCallbacks(wake)
                            handler.postDelayed(wake, WAKE_AFTER_MS)
                        }
                        return false
                    }
                    MotionEvent.ACTION_DOWN -> {
                        // Dozing at the edge: ignore her completely.
                        ignoring = docked && dormant
                        if (ignoring) {
                            touchX = e.rawX
                            touchY = e.rawY
                            return true
                        }
                        slide?.cancel()
                        startX = lp.x
                        startY = lp.y
                        touchX = e.rawX
                        touchY = e.rawY
                        moved = false
                        longPressed = false
                        handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (ignoring) return true
                        val dx = (e.rawX - touchX).toInt()
                        val dy = (e.rawY - touchY).toInt()
                        if (abs(dx) > slop || abs(dy) > slop) {
                            moved = true
                            handler.removeCallbacks(longPress)
                        }
                        if (moved) {
                            if (docked || reaction != "held") {
                                docked = false
                                reaction = "held"
                                refresh()
                            }
                            lp.x = startX + dx
                            lp.y = clampY(startY + dy)
                            host.windowManager.updateViewLayout(v, lp)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        handler.removeCallbacks(longPress)
                        if (ignoring) {
                            ignoring = false
                            // Dozing at the edge: a single touch is ignored, but two quick taps wake her up.
                            val still = abs(e.rawX - touchX) <= slop && abs(e.rawY - touchY) <= slop
                            val now = android.os.SystemClock.uptimeMillis()
                            if (still && now - lastDozeTap <= DOUBLE_TAP_MS) {
                                lastDozeTap = 0L
                                dormant = false
                                handler.removeCallbacks(wake)
                                v.alpha = AWAKE_ALPHA
                                refresh()
                            } else {
                                lastDozeTap = if (still) now else 0L
                            }
                            return true
                        }
                        if (moved) {
                            handler.removeCallbacks(clearReaction)
                            reaction = null
                            snapToEdge()
                            refresh()
                        } else if (!longPressed) {
                            handler.removeCallbacks(openInputLater)
                            if (docked) {
                                undock()
                                react("welcome", 1500)
                                handler.postDelayed(openInputLater, 300)
                            } else if (!pokeReaction()) {
                                handler.postDelayed(openInputLater, TAP_OPEN_DELAY_MS)
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(longPress)
                        ignoring = false
                        return true
                    }
                }
                return false
            }
        })
        host.windowManager.addView(img, lp)
        view = img
        watchScreen(context)
        handler.postDelayed(watchdog, 1000)
        // Pivot at the feet so breathing and swaying look natural.
        img.post {
            img.pivotX = img.width / 2f
            img.pivotY = img.height.toFloat()
            play(AssistantState.IDLE)
        }
    }

    override fun detach() {
        handler.removeCallbacks(restart)
        try { screenReceiver?.let { view?.context?.applicationContext?.unregisterReceiver(it) } } catch (e: Exception) { }
        screenReceiver = null
        handler.removeCallbacks(backToIdle)
        handler.removeCallbacks(wake)
        handler.removeCallbacks(openInputLater)
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(applyPending)
        slide?.cancel()
        slide = null
        motion?.cancel()
        motion = null
        val v = view ?: return
        try {
            host?.windowManager?.removeView(v)
        } catch (e: Exception) {
            // already gone
        }
        view = null
        host = null
    }

    override fun onState(state: AssistantState, message: String?) {
        if (view == null) return
        if (state == this.state && pendingState == null) {
            // Same look again (e.g. one more "working" step): nothing to redraw, just keep it alive.
            idleTicks = 0
            return
        }
        val sinceChange = SystemClock.uptimeMillis() - lastChange
        if (isBusy(this.state) && isBusy(state) && sinceChange < MIN_HOLD_MS) {
            pendingState = state
            handler.removeCallbacks(applyPending)
            handler.postDelayed(applyPending, MIN_HOLD_MS - sinceChange)
            return
        }
        handler.removeCallbacks(applyPending)
        pendingState = null
        applyState(state)
    }

    private fun applyState(state: AssistantState) {
        if (view == null) return
        lastChange = SystemClock.uptimeMillis()
        idleTicks = 0
        handler.removeCallbacks(backToIdle)
        this.state = state
        if (state != AssistantState.IDLE && state != AssistantState.DONE) {
            handler.removeCallbacks(clearEmotion)
            emotionKey = null
        }
        refresh()
        play(state)
        if (state == AssistantState.DONE || state == AssistantState.ERROR) {
            handler.postDelayed(backToIdle, DONE_MS)
        }
    }

    override fun onEmotion(emotion: AssistantEmotion) {
        if (view == null) return
        emotionKey = when (emotion) {
            AssistantEmotion.HAPPY -> "happy"
            AssistantEmotion.TSUNDERE -> "tsun"
            AssistantEmotion.CURIOUS -> "curious"
            AssistantEmotion.CONFUSED -> "confused"
            AssistantEmotion.SHY -> "shy"
            AssistantEmotion.PROUD -> "proud"
            AssistantEmotion.WORRIED -> "worried"
            AssistantEmotion.SLEEPY -> "sleepy"
            AssistantEmotion.ANGRY -> "angry"
            AssistantEmotion.SURPRISED -> "surprised"
            AssistantEmotion.SAD -> "sad"
            AssistantEmotion.HELPLESS -> "helpless"
        }
        handler.removeCallbacks(clearEmotion)
        handler.postDelayed(clearEmotion, EMOTION_MS)
        refresh()
    }

    /** Which picture to show right now: a quick reaction first, then an expression, then the state's own picture. */
    private fun currentKey(): String {
        reaction?.let { return it }
        if (state == AssistantState.IDLE || state == AssistantState.DONE) {
            emotionKey?.let { return it }
        }
        return when (state) {
            AssistantState.IDLE -> when {
                docked && dormant -> "sleep"
                docked -> "peek"
                else -> "idle"
            }
            AssistantState.THINKING -> "thinking"
            AssistantState.WORKING -> "working"
            AssistantState.DONE -> "done"
            AssistantState.LISTENING -> "listening"
            AssistantState.WAITING -> "waiting"
            AssistantState.ERROR -> "error"
            AssistantState.SLEEPING -> "sleep"
        }
    }

    private fun refresh() {
        val v = view ?: return
        try {
            app.fds.GptChan.sync(v.context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE))
            if (app.fds.GptChan.active != loadedGpt) {
                loadPictures(v.context)
                shownKey = null
            }
        } catch (e: Exception) {
            // keep the current pictures
        }
        val key = currentKey()
        if (key == shownKey) return
        val next = pictures[key] ?: pictures["idle"] ?: return
        val shown = v.drawable
        val old = if (shown is TransitionDrawable) shown.getDrawable(1) else shown
        shownKey = key
        if (old != null && old !== next) {
            val t = TransitionDrawable(arrayOf(old, next))
            t.isCrossFadeEnabled = true
            v.setImageDrawable(t)
            t.startTransition(160)
        } else {
            v.setImageDrawable(next)
        }
    }

    /** A short reaction picture (poked, welcome, ...), then back to normal. */
    private fun react(key: String, ms: Long) {
        reaction = key
        handler.removeCallbacks(clearReaction)
        handler.postDelayed(clearReaction, ms)
        refresh()
    }

    /** Poked: a little reaction; poked many times quickly she stomps her foot. */
    private fun pokeReaction(): Boolean {
        val now = System.currentTimeMillis()
        tapTimes.add(now)
        tapTimes.removeAll { now - it > 2200 }
        if (tapTimes.size >= 3) {
            tapTimes.clear()
            react("stomp", 2200)
            return true
        }
        if (state == AssistantState.DONE) {
            react("blush", 1500)
        } else {
            react("poked", 600)
        }
        return false
    }

    private fun screenHeight(): Int {
        val wm = host?.windowManager ?: return 0
        return if (Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.bounds.height()
        } else {
            view?.resources?.displayMetrics?.heightPixels ?: 0
        }
    }

    private fun systemInsetPx(name: String): Int {
        val r = view?.resources ?: return 0
        val id = r.getIdentifier(name, "dimen", "android")
        return if (id > 0) r.getDimensionPixelSize(id) else 0
    }

    /** Keeps her out of the status bar and the bottom gesture strip, where touches would never reach her. */
    private fun clampY(y: Int): Int {
        val d = view?.resources?.displayMetrics?.density ?: 2f
        val top = systemInsetPx("status_bar_height") + (8 * d).toInt()
        val bottom = screenHeight() - systemInsetPx("navigation_bar_height") - sizePx - (32 * d).toInt()
        return if (bottom > top) y.coerceIn(top, bottom) else y
    }

    private fun screenWidth(): Int = view?.resources?.displayMetrics?.widthPixels ?: 0

    private fun slideTo(targetX: Int) {
        val lp = params ?: return
        slide?.cancel()
        val a = ValueAnimator.ofInt(lp.x, targetX)
        a.duration = 200
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener {
            val v = view ?: return@addUpdateListener
            lp.x = it.animatedValue as Int
            try {
                host?.windowManager?.updateViewLayout(v, lp)
            } catch (e: Exception) {
                a.cancel()
            }
        }
        slide = a
        a.start()
    }

    /** After a drag: if she was let go next to a screen edge, tuck her in so only half shows. */
    private fun snapToEdge() {
        val lp = params ?: return
        val sw = screenWidth()
        if (sw <= 0) return
        val threshold = (view?.resources?.displayMetrics?.density ?: 2f) * 24
        if (lp.x <= threshold) {
            docked = true
            dormant = false
            refresh()
            slideTo(-sizePx / 2)
        } else if (lp.x + sizePx >= sw - threshold) {
            docked = true
            dormant = false
            refresh()
            slideTo(sw - sizePx / 2)
        } else {
            docked = false
        }
    }

    /** Come fully back onto the screen. */
    private fun undock() {
        val lp = params ?: return
        val sw = screenWidth()
        val margin = ((view?.resources?.displayMetrics?.density ?: 2f) * 4).toInt()
        docked = false
        dormant = false
        handler.removeCallbacks(wake)
        view?.alpha = AWAKE_ALPHA
        refresh()
        slideTo(if (lp.x < sw / 2 - sizePx / 2) margin else sw - sizePx - margin)
    }

    /** The user's own picture if they set one (character page), otherwise the built-in one. */
    private fun loadPictures(context: Context) {
        pictures.clear()
        val files: Set<String> = try { context.assets.list("pets")?.toSet() ?: emptySet() } catch (e: Exception) { emptySet() }
        loadedGpt = app.fds.GptChan.active
        if (loadedGpt && !LumiImages.hasCustom(context, "idle")) {
            // 彩蛋：OpenAI 模型 → GPT-chan 小G（用户给露米设的自定义图不用在她身上）
            pictures.clear()
            for (key in LumiImages.STATES) {
                val file = "gpt_" + app.fds.GptChan.spriteKey(key) + ".webp"
                if (file in files) pictures.loaders[key] = { fromAsset(context, file) }
            }
            if (pictures.isNotEmpty()) { pictures.prefetch(COMMON); return }
        }
        for (key in LumiImages.STATES) {
            val custom = LumiImages.load(context, key)
            if (custom != null) {
                pictures.loaders[key] = { BitmapDrawable(context.resources, custom) }
                continue
            }
            val file = "lumi_$key.webp"
            if (file in files) pictures.loaders[key] = { fromAsset(context, file) }
        }
        pictures.prefetch(COMMON)
    }

    /** The built-in pictures are small WebP files in assets (about a quarter of the size of the old PNGs). */
    private fun fromAsset(context: Context, file: String): Drawable? = try {
        context.assets.open("pets/$file").use { BitmapFactory.decodeStream(it) }?.let { BitmapDrawable(context.resources, it) }
    } catch (e: Exception) {
        null
    }

    private fun loop(a: ObjectAnimator, ms: Long): ObjectAnimator {
        a.duration = ms
        a.repeatCount = ObjectAnimator.INFINITE
        a.repeatMode = ObjectAnimator.REVERSE
        a.interpolator = AccelerateDecelerateInterpolator()
        return a
    }

    private fun play(state: AssistantState) {
        val v = view ?: return
        handler.removeCallbacks(restart)
        motion?.cancel()
        lastPlayed = state
        v.scaleX = 1f
        v.scaleY = 1f
        v.rotation = 0f
        v.translationY = 0f
        if (!screenOn) return
        // 设置里关掉“桌宠动画”后，角色静止，省电也最流畅
        val animOn = try { v.context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean("pet_anim", true) } catch (e: Exception) { true }
        if (!animOn) return
        val h = v.height.toFloat()
        val set = AnimatorSet()
        when (state) {
            AssistantState.IDLE -> set.playTogether(
                // breathing + a slow little sway
                loop(ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f, 1.035f), 1800),
                loop(ObjectAnimator.ofFloat(v, View.ROTATION, -2f, 2f), 3200)
            )
            AssistantState.THINKING -> set.playTogether(
                // quicker head-tilt sway
                loop(ObjectAnimator.ofFloat(v, View.ROTATION, -4f, 4f), 900),
                loop(ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f, 1.02f), 900)
            )
            AssistantState.LISTENING -> set.playTogether(
                // leaning in, listening
                loop(ObjectAnimator.ofFloat(v, View.ROTATION, -3f, 3f), 1100),
                loop(ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f, 1.03f), 700)
            )
            AssistantState.WAITING -> set.playTogether(
                loop(ObjectAnimator.ofFloat(v, View.ROTATION, -2f, 2f), 1600)
            )
            AssistantState.SLEEPING -> set.playTogether(
                // slow sleepy breathing
                loop(ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f, 1.025f), 2600)
            )
            AssistantState.ERROR -> {
                // a quick shake, then still
                val shake = ObjectAnimator.ofFloat(v, View.ROTATION, -6f, 6f).apply {
                    duration = 90
                    repeatCount = 7
                    repeatMode = ObjectAnimator.REVERSE
                }
                val settle = ObjectAnimator.ofFloat(v, View.ROTATION, 0f).apply { duration = 120 }
                set.playSequentially(shake, settle)
            }
            AssistantState.WORKING -> set.playTogether(
                // small busy bob
                loop(ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, 0f, -0.04f * h), 500),
                loop(ObjectAnimator.ofFloat(v, View.ROTATION, -1.5f, 1.5f), 700)
            )
            AssistantState.DONE -> {
                // a hop, then settle
                val up = ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, 0f, -0.18f * h).apply {
                    duration = 220
                    interpolator = DecelerateInterpolator()
                }
                val down = ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, -0.18f * h, 0f).apply {
                    duration = 260
                }
                val squash = ObjectAnimator.ofFloat(v, View.SCALE_Y, 0.94f, 1f).apply { duration = 160 }
                val hop = AnimatorSet()
                hop.playSequentially(up, down, squash)
                val wiggle = loop(ObjectAnimator.ofFloat(v, View.ROTATION, -3f, 3f), 500)
                set.playTogether(hop, wiggle)
            }
        }
        if (state == AssistantState.IDLE || state == AssistantState.SLEEPING) {
            // one calm cycle, then rest (no frames drawn while resting)
            for (c in set.childAnimations) (c as? ObjectAnimator)?.repeatCount = 1
            set.addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) handler.postDelayed(restart, REST_MS)
                }
            })
        }
        motion = set
        set.start()
    }

    private companion object {
        const val REST_MS = 6000L
        const val DONE_MS = 4000L
        const val MIN_HOLD_MS = 700L
        const val EMOTION_MS = 6000L
        const val TAP_OPEN_DELAY_MS = 750L
        const val WAKE_AFTER_MS = 3000L
        const val DOUBLE_TAP_MS = 400L
        val COMMON = listOf("idle", "sleep", "welcome", "happy", "thinking", "working", "poked", "done")
        const val AWAKE_ALPHA = 0.95f
        const val DORMANT_ALPHA = 0.45f
    }
}
