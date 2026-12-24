package app.fds

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.assistant.AssistantHost
import app.fds.assistant.AssistantSkin
import app.fds.assistant.AssistantEmotion
import app.fds.assistant.AssistantState
import app.fds.assistant.SkinRegistry
import java.util.Calendar
import kotlin.random.Random

/**
 * The floating ball: a small draggable icon over all apps. The look of the assistant is a replaceable skin (see assistant/AssistantSkin.kt).
 * Runs as a foreground service so the system does not kill it in the background.
 * The input panel is removed BEFORE the task starts, otherwise the panel (not the app
 * underneath) would be the "active window" and screen reading would read the wrong thing.
 */
class FloatingBallService : Service(), AssistantHost {
    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private var skin: AssistantSkin? = null
    private var panel: View? = null
    private var panelInput: EditText? = null
    /** 没发出去就关掉的话，下次打开还在。任务前的和补充的分开留。 */
    private val drafts = arrayOf("", ""); private var draftAt = 0
    private var bubble: TextView? = null
    private var bubbleFull = ""
    private var bubbleExpanded = false
    private val hideBubbleTask = Runnable { bubble?.visibility = View.GONE }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        alive = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // 任务进行时，通知栏显示当前进度，结束后恢复原样。
        AssistantSignals.progress = { text -> ui.post { showProgress(text) } }
        // While an approval box or a question is open, the character shows its "waiting" look.
        AssistantSignals.waiting = { waiting ->
            ui.post {
                // Only a running task may look busy: a late "done waiting" must never bring the working look back.
                if (waiting) skin?.onState(AssistantState.WAITING, null)
                else if (isRunning) skin?.onState(AssistantState.WORKING, null)
            }
        }
        val filter = IntentFilter(ACTION_CARE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(careReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(careReceiver, filter)
        }
    }

    // ---- App reactions: once a minute, ask AppWatcher whether Lumi should say something. Off by default. ----
    private val appTick = object : Runnable {
        override fun run() {
            val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            if (!Talk.quiet(this@FloatingBallService)) {
                if (prefs.getBoolean("app_react", false) && !isRunning) {
                    val r = AppWatcher.tick()
                    if (r != null) {
                        val core = (application as FdsApp).core
                        val call = core.persona.callUser.trim().let { if (it.isEmpty() || it == "你") "" else "$it，" }
                        val fixed = call + r.lines[Random.nextInt(r.lines.size)]
                        speak(r.scene, fixed, r.emotion, 12_000, true)
                    }
                }
                maybeGreet(prefs)
            }
            ui.postDelayed(this, 60_000)
        }
    }

    /**
     * 说一句话：开了「AI 说话」就让模型现编（后台线程），失败或没开就用固定台词 [fixed]。
     * 任务运行中不打断。[scene] 为空时不调用模型。
     */
    private fun speak(scene: String, fixed: String, emotion: AssistantEmotion, durationMs: Long, limited: Boolean, onShown: ((String) -> Unit)? = null) {
        val app = application as FdsApp
        if (scene.isNotEmpty() && Talk.enabled(this)) {
            Thread {
                val said = try { Talk.say(app, scene, limited) } catch (e: Throwable) { null }
                ui.post {
                    if (!isRunning) {
                        val text = said?.text ?: fixed
                        showBubble(text, durationMs)
                        skin?.onEmotion(said?.emotion ?: emotion)
                        onShown?.invoke(text)
                    }
                }
            }.start()
        } else if (!isRunning) {
            showBubble(fixed, durationMs)
            skin?.onEmotion(emotion)
            onShown?.invoke(fixed)
        }
    }

    /** 每天第一次（6~22 点）：开了「AI 说话」就用记忆问候一下。 */
    private fun maybeGreet(prefs: android.content.SharedPreferences) {
        if (isRunning || !Talk.enabled(this)) return
        val c = Calendar.getInstance()
        val h = c.get(Calendar.HOUR_OF_DAY)
        if (h < 6 || h > 22) return
        val today = c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
        if (prefs.getInt("greet_day", 0) == today) return
        prefs.edit().putInt("greet_day", today).apply()
        val app = application as FdsApp
        Thread {
            val said = try { Talk.say(app, Talk.greetingScene(app), false) } catch (e: Throwable) { null }
            // 现编失败也要打招呼：用固定台词（不花 token），隔了好几天没来会说“好久不见”
            val text = said?.text ?: Lines.greeting(h, Bond.gapDays(app))
            ui.post {
                if (!isRunning) {
                    showBubble(text, 14_000)
                    skin?.onEmotion(said?.emotion ?: AssistantEmotion.HAPPY)
                }
            }
        }.start()
    }

    /** Never interrupts a task: it waits, and is dropped if a task is running when its turn comes. */
    private fun levelUp(level: Int?, delayMs: Long) {
        if (level == null) return
        ui.postDelayed({
            if (!isRunning && !Talk.quiet(this)) {
                showBubble("我们的关系更近一步啦～现在是 Lv.$level！", 6_000)
                skin?.onEmotion(AssistantEmotion.HAPPY)
            }
        }, delayMs)
    }

    // ---- Care reminders: Lumi occasionally speaks up by herself. Off by default; the user switches it on. ----

    private val careReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            fireCare()
        }
    }

    private fun careIntent(): PendingIntent = PendingIntent.getBroadcast(
        this, 7, Intent(ACTION_CARE).setPackage(packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Sets (or cancels) the next reminder at a random time. [force] = pick a new random time even if one is pending. */
    private fun scheduleCare(force: Boolean) {
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        // 1.8.9 起：主动来找你交给「她的生活」（不开悬浮球也行），这里的旧闹钟不再用
        try { am.cancel(careIntent()) } catch (e: Exception) { }
        if (true) return
        if (!prefs.getBoolean("care", false)) {
            am.cancel(careIntent())
            prefs.edit().remove("care_next").apply()
            return
        }
        val now = System.currentTimeMillis()
        var next = prefs.getLong("care_next", 0L)
        if (force || next <= now) {
            val range = when (prefs.getInt("care_mode", 1)) {
                0 -> 20..50
                2 -> 90..180
                else -> 45..120
            }
            val minutes = range.first + Random.nextInt(range.last - range.first + 1)
            next = now + minutes * 60_000L
            prefs.edit().putLong("care_next", next).apply()
        }
        try {
            // Inexact on purpose: needs no special permission, and the system may shift it a little to save battery.
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, careIntent())
        } catch (e: Exception) {
            // ignore: the next app start schedules again
        }
    }

    private fun careLine(): String {
        val core = (application as FdsApp).core
        val call = core.persona.callUser.trim().let { if (it.isEmpty() || it == "你") "" else "$it，" }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val options: List<String> = when (hour) {
            in 0..4 -> listOf(
                "${call}已经这么晚了，还不睡吗？再熬下去明天会很难受的哦。",
                "${call}都${hour}点了，快去休息吧，身体更重要。"
            )
            in 5..8 -> listOf(
                "${call}早上好～今天也要好好吃早饭哦。",
                "${call}早安。先喝点水，再慢慢开始今天吧。"
            )
            in 9..10 -> listOf(
                "${call}坐了有一会儿了吧？起来活动一下，喝口水吧。",
                "${call}别一直盯着屏幕啦，看看远处，让眼睛歇一歇。"
            )
            in 11..12 -> listOf(
                "快到饭点了，${call}想好吃什么了吗？",
                "${call}中午记得好好吃饭，别随便对付过去哦。"
            )
            in 13..14 -> listOf(
                "${call}饭后歇一会儿再忙吧，不要马上又投入进去啦。",
                "${call}有点困了吗？闭眼休息几分钟也好。"
            )
            in 15..16 -> listOf(
                "下午茶时间到～${call}要不要来一杯喝的，再配点小点心？",
                "${call}忙了一下午了，吃点甜的休息一下吧。"
            )
            in 17..19 -> listOf(
                "傍晚了，${call}晚饭打算吃什么呢？别太随便哦。",
                "${call}天快黑了，今天有好好吃饭吗？"
            )
            in 20..22 -> listOf(
                "${call}今天辛苦了。差不多可以放松一下了，早点休息。",
                "${call}晚上好。如果还有事没做完，也可以留到明天呀。"
            )
            else -> listOf(
                "已经很晚了，${call}该准备休息了哦。",
                "${call}夜深了，放下手机去休息吧，明天再继续。"
            )
        }
        return options[Random.nextInt(options.size)]
    }

    private fun fireCare() {
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("care", false)) return
        if (!isRunning && !Talk.quiet(this)) {
            val cal = Calendar.getInstance()
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val todayKey = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
            if (hour in 19..22 && Fortune.today(this) == null && prefs.getInt("fortune_nudge_day", 0) != todayKey) {
                // 晚上还没抽签：提醒一次（和“关心提醒”同一个开关，一天最多一次）
                prefs.edit().putInt("fortune_nudge_day", todayKey).apply()
                speak("", Lines.fortuneNudge(), AssistantEmotion.HAPPY, 15_000, false) { notifyCare(it) }
            } else if (Random.nextInt(100) < 30) {
                // 随机小事件：发呆、哼歌、伸懒腰……不需要模型
                val ev = Talk.IDLE_EVENTS[Random.nextInt(Talk.IDLE_EVENTS.size)]
                speak("", ev.first, ev.second, 12_000, false) { notifyCare(it) }
            } else {
                val emotion = when (hour) {
                    in 0..4, 23 -> AssistantEmotion.SLEEPY
                    in 5..8, in 15..16 -> AssistantEmotion.HAPPY
                    else -> AssistantEmotion.CURIOUS
                }
                val part = when (hour) {
                    in 0..4 -> "深夜"
                    in 5..8 -> "早晨"
                    in 9..11 -> "上午"
                    in 12..13 -> "中午"
                    in 14..17 -> "下午"
                    in 18..22 -> "晚上"
                    else -> "深夜"
                }
                speak(
                    "到了随机关心的时间（$part），你想自然地关心用户一句：吃饭、喝水、休息、护眼、早点睡之类，选合适的，别说教。",
                    careLine(), emotion, 15_000, true
                ) { notifyCare(it) }
            }
        }
        scheduleCare(true)
    }

    private fun notifyCare(line: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CARE_CHANNEL, "关心提醒", NotificationManager.IMPORTANCE_LOW)
            )
            val tap = PendingIntent.getActivity(
                this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(this, CARE_CHANNEL)
                .setContentTitle((application as FdsApp).core.persona.name.ifBlank { "FDS" })
                .setContentText(line)
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            nm.notify(CARE_NOTIFICATION_ID, n)
        } catch (e: Exception) {
            // the bubble above is enough
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (skin == null) {
            val id = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("skin", null)
            val created = SkinRegistry.create(id)
            skin = created
            try {
                created.attach(this, this)
            } catch (e: Exception) {
                // A broken skin must not take the service down.
                skin = null
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (intent?.action == ACTION_SAY) {
            val line = intent.getStringExtra("line").orEmpty()
            val emo = try { AssistantEmotion.valueOf(intent.getStringExtra("emotion").orEmpty()) } catch (e: Exception) { AssistantEmotion.HAPPY }
            if (line.isNotEmpty()) speak("", line, emo, 15_000, false)
            return START_STICKY
        }
        scheduleCare(intent?.action == ACTION_CARE_UPDATE)
        ui.removeCallbacks(appTick)
        ui.postDelayed(appTick, 60_000)
        levelUp(Bond.checkIn(this), 5_000)
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false
        AssistantSignals.waiting = null
        AssistantSignals.progress = null
        try {
            unregisterReceiver(careReceiver)
        } catch (e: Exception) {
            // not registered
        }
        stopVoice()
        ui.removeCallbacksAndMessages(null)
        try {
            skin?.detach()
        } catch (e: Exception) {
            // ignore
        }
        skin = null
        for (v in listOf<View?>(panel, bubble)) {
            if (v != null) {
                try {
                    wm.removeView(v)
                } catch (e: Exception) {
                    // already gone
                }
            }
        }
        panel = null
        bubble = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private var lastProgressAt = 0L

    /** 把任务进度写进常驻通知（最多每秒一次）；text 为 null 表示任务结束，恢复默认文字。 */
    private fun showProgress(text: String?) {
        val now = android.os.SystemClock.uptimeMillis()
        if (text != null && now - lastProgressAt < 1000) return
        lastProgressAt = now
        try {
            val tap = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val line = text?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(60)
            val n = Notification.Builder(this, CHANNEL)
                .setContentTitle(if (line == null) "FDS 运行中" else "FDS 正在执行任务")
                .setContentText(line ?: "悬浮球已开启，可在 FDS 里关闭")
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentIntent(tap)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
        } catch (e: Exception) {
            // the notification is only a convenience
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "FDS 悬浮球", NotificationManager.IMPORTANCE_LOW)
        )
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("FDS 运行中")
            .setContentText("悬浮球已开启，可在 FDS 里关闭")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(tap)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            // The microphone type may only be requested once the user has granted the permission.
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            try {
                startForeground(NOTIFICATION_ID, notification, type)
            } catch (e: SecurityException) {
                // Not allowed to hold the microphone right now: keep the ball working, just without voice.
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun overlayParams(width: Int, height: Int, flags: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )

    override val windowManager: WindowManager
        get() = wm

    override val isRunning: Boolean
        get() = (application as FdsApp).runner.running

    override fun showMessage(text: String, durationMs: Long) = showBubble(text, durationMs)

    override fun openInput() {
        if (panel != null) return
        if (isRunning) {
            // 任务在跑时点一下角色/悬浮球：弹出控制面板，可以补充一句、暂停或停止
            showStopPanel()
            return
        }
        val edit = EditText(this)
        edit.hint = "想让 AI 做什么？"
        edit.setTextColor(ViewLook.text())
        edit.setHintTextColor(ViewLook.hint())
        edit.minLines = 2
        edit.maxLines = 4
        edit.gravity = Gravity.TOP or Gravity.START
        edit.setBackgroundColor(ViewLook.field())
        edit.setPadding(dp(12), dp(8), dp(12), dp(8))

        fun share(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val run = ViewLook.button(this, true)
        run.text = "执行"
        run.setOnClickListener { submit(edit.text.toString()) }
        draftAt = 0; edit.setText(drafts[0]); edit.setSelection(edit.text.length)
        val close = ViewLook.button(this)
        close.text = "关闭"
        close.setOnClickListener { hidePanel() }
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.END
        for (b in listOf(close)) { b.minWidth = 0; b.minimumWidth = 0; b.textSize = 13f }
        // “工作”开关：开着时，AI 先想清楚、给你看方案，你确认后才动手（更费 token）。
        val workPrefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val workTip = TextView(this)
        workTip.setTextColor(ViewLook.hint())
        workTip.textSize = 12f
        workTip.text = "工作模式：先想清楚、列方案给你确认，再动手。会更消耗 token"
        val work = ViewLook.button(this)
        work.minWidth = 0; work.minimumWidth = 0; work.textSize = 13f
        fun refreshWork() {
            val on = workPrefs.getBoolean("work_mode", false)
            work.text = if (on) "工作模式：开" else "工作模式：关"
            workTip.visibility = if (on) View.VISIBLE else View.GONE
        }
        refreshWork()
        work.setOnClickListener {
            workPrefs.edit().putBoolean("work_mode", !workPrefs.getBoolean("work_mode", false)).apply()
            refreshWork()
        }
        if (workPrefs.getString("ai_source", "cloud") == "web") {
            // 订阅模式：随时把网页 AI 展开（全屏）看一眼，比如要登录、过验证、看它在说什么
            val web = ViewLook.button(this)
            web.minWidth = 0; web.minimumWidth = 0; web.textSize = 13f
            web.text = "网页"
            web.setOnClickListener {
                hidePanel()
                val id = workPrefs.getString("web_site", "") ?: ""
                try { app.fds.webai.WebAiManager.session(this, id)?.show(true) } catch (e: Exception) { }
            }
            row.addView(web, share())
        }
        row.addView(work, share())
        row.addView(close, share())

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(16), dp(16), dp(8))
        box.background = GradientDrawable().apply {
            setColor(ViewLook.panel()); setStroke(2, ViewLook.stroke())
            cornerRadius = dp(16).toFloat()
        }
        box.addView(
            edit,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        box.addView(workTip)
        box.addView(
            row,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        // “执行”单独占一整行：多一个“网页”按钮时也不会被挤出屏幕
        box.addView(
            run,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val baton = ViewLook.button(this)
        baton.text = "我做到一半，你接着做"
        baton.setOnClickListener { submit(Baton.take(edit.text.toString())) }
        box.addView(baton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (app.fds.plugin.Plugins.all(this).isNotEmpty()) {
            val plugins = ViewLook.button(this)
            plugins.text = "插件"
            plugins.setOnClickListener { hidePanel(); app.fds.plugin.PluginFloatService.open(this, null)?.let { showBubble(it, 6000) } }
            box.addView(plugins, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        // Focusable on purpose (no FLAG_NOT_FOCUSABLE) so the keyboard can open.
        val lp = overlayParams(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(100)
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        wm.addView(box, lp)
        panel = box
        panelInput = edit

        edit.requestFocus()
        ui.postDelayed({
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    private var recognizer: SpeechRecognizer? = null
    private var voiceIntents: List<Intent> = emptyList()
    private var voiceTry = 0

    /** Some phones' recognizers refuse a language we name (error 12/13), so try the phone's own default first. */
    private fun voiceIntent(language: String?): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (language != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }

    @Volatile private var localVoice = false
    @Volatile private var localStop = false

    /** 本地离线识别：录音 → 手机上识别 → 当作输入框里打的字去执行。录音不上传。 */
    private fun startLocalVoice() {
        if (localVoice) return
        localVoice = true
        localStop = false
        skin?.onState(AssistantState.LISTENING, null)
        showBubble("我在听…说完会自动执行", 0)
        Thread {
            var text = ""
            var err: String? = null
            try {
                val pcm = app.fds.voice.LocalAsr.recordUntilSilence(20) { localStop }
                if (pcm == null) err = "录音失败，麦克风可能被占用"
                else if (pcm.isNotEmpty() && !localStop) {
                    ui.post { showBubble("识别中…", 0) }
                    text = app.fds.voice.LocalAsr.transcribe(this@FloatingBallService, pcm)
                }
            } catch (e: Throwable) {
                err = "离线识别出错：" + (e.message ?: e.javaClass.simpleName)
            }
            ui.post {
                localVoice = false
                if (localStop) {
                    skin?.onState(AssistantState.IDLE, null)
                } else if (err != null) {
                    showBubble(err, 6000)
                    skin?.onState(AssistantState.IDLE, null)
                } else if (text.isBlank()) {
                    showBubble("没听清，再长按一次试试", 5000)
                    skin?.onState(AssistantState.IDLE, null)
                } else {
                    showBubble("听到：$text", 0)
                    submitCommand(text)
                }
            }
        }.start()
    }

    private fun stopVoice() {
        localStop = true
        val r = recognizer ?: return
        recognizer = null
        try {
            r.cancel()
            r.destroy()
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Long-press on the character: listen, show what was heard, then run it like a typed command. */
    override fun startVoice() {
        if (panel != null || recognizer != null || localVoice) return
        if (isRunning) {
            showStopPanel()
            return
        }
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("voice", false) ||
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            showBubble("语音输入还没开：请在 FDS 主屏打开“语音输入”开关", 6000)
            return
        }
        if (app.fds.voice.LocalAsr.isReady(this)) {
            startLocalVoice()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showBubble("这台手机没有可用的语音识别服务，请先用输入框键盘上的麦克风", 8000)
            return
        }
        val r = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (e: Exception) {
            showBubble("语音识别启动失败", 6000)
            return
        }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                showBubble("我在听…说完会自动执行", 0)
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) showBubble("听到：$t", 0)
            }

            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                ui.post { stopVoice() }
                if (t.isNullOrBlank()) {
                    showBubble("没听清，再长按一次试试", 5000)
                    skin?.onState(AssistantState.IDLE, null)
                } else {
                    showBubble("听到：$t", 0)
                    submitCommand(t)
                }
            }

            override fun onError(error: Int) {
                val unsupported = error == 12 || error == 13 // language not supported / unavailable
                if (unsupported && voiceTry + 1 < voiceIntents.size) {
                    voiceTry++
                    try {
                        r.cancel()
                        r.startListening(voiceIntents[voiceTry])
                        return
                    } catch (e: Exception) {
                        // fall through to the normal error message
                    }
                }
                ui.post { stopVoice() }
                val text = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        "没听清，再长按一次试试"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限"
                    12, 13 -> "这台手机的系统语音识别不支持中文，已为你打开输入框，请点键盘上的🎤说话"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "语音识别需要联网，但网络不通"
                    else -> "语音识别出错了（代码 $error）"
                }
                showBubble(text, 6000)
                skin?.onState(AssistantState.IDLE, null)
                // This phone cannot recognise Chinese: open the input box so the keyboard's own microphone can be used.
                if (unsupported) ui.postDelayed({ openInput() }, 800)
            }
        })
        skin?.onState(AssistantState.LISTENING, null)
        voiceIntents = listOf(
            voiceIntent(null),
            voiceIntent(java.util.Locale.getDefault().toLanguageTag()),
            voiceIntent("zh-CN"),
            voiceIntent("cmn-Hans-CN")
        )
        voiceTry = 0
        try {
            r.startListening(voiceIntents[0])
        } catch (e: Exception) {
            stopVoice()
            showBubble("语音识别启动失败", 6000)
            skin?.onState(AssistantState.IDLE, null)
        }
    }

    /** Shown instead of the input box when a task is already running. */
    private fun showStopPanel() {
        if (panel != null) return
        val runner = (application as FdsApp).runner
        val title = TextView(this)
        title.text = "AI 正在执行任务"
        title.setTextColor(ViewLook.text())
        title.textSize = 16f

        val edit = EditText(this)
        edit.hint = "想补充什么？写完点“补充”"
        edit.setTextColor(ViewLook.text())
        edit.setHintTextColor(ViewLook.hint())
        edit.minLines = 1
        edit.maxLines = 3
        edit.gravity = Gravity.TOP or Gravity.START
        edit.setBackgroundColor(ViewLook.field())
        edit.setPadding(dp(12), dp(8), dp(12), dp(8))

        draftAt = 1; edit.setText(drafts[1]); edit.setSelection(edit.text.length)
        val add = ViewLook.button(this, true)
        add.text = "补充"
        add.setOnClickListener {
            val t = edit.text.toString().trim()
            if (t.isNotEmpty()) {
                runner.supplement(t)
                edit.setText("")
                showBubble("收到，下一步会看到你的补充。", 4_000)
                hidePanel()
            }
        }
        val pause = ViewLook.button(this)
        fun refreshPause() { pause.text = if (runner.paused) "继续" else "暂停" }
        refreshPause()
        pause.setOnClickListener {
            runner.paused = !runner.paused
            refreshPause()
            showBubble(if (runner.paused) "已暂停，做完手上这一步就停下。" else "继续啦。", 4_000)
        }
        val stop = ViewLook.button(this)
        stop.text = "停止"
        stop.setOnClickListener {
            runner.cancel()
            showBubble("正在停止…", 0)
            hidePanel()
        }
        val close = ViewLook.button(this)
        close.text = "关闭"
        close.setOnClickListener { hidePanel() }

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.END
        fun share() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        for (b in listOf(close, stop, pause)) { b.minWidth = 0; b.minimumWidth = 0; b.textSize = 13f; row.addView(b, share()) }

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(16), dp(16), dp(8))
        box.background = GradientDrawable().apply {
            setColor(ViewLook.panel()); setStroke(2, ViewLook.stroke())
            cornerRadius = dp(16).toFloat()
        }
        val wide = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        box.addView(title)
        box.addView(edit, LinearLayout.LayoutParams(wide).apply { topMargin = dp(8) })
        box.addView(row, LinearLayout.LayoutParams(wide))
        // 和输入面板一样单独占一行：四个按钮挤在一排，最后一个会被压扁
        box.addView(add, LinearLayout.LayoutParams(wide))

        // 可以输入文字，所以不能带 FLAG_NOT_FOCUSABLE
        val lp = overlayParams(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(100)
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        wm.addView(box, lp)
        panel = box
        panelInput = edit
    }

    private fun hidePanel() {
        val p = panel ?: return
        val input = panelInput
        if (input != null) {
            drafts[draftAt] = input.text.toString()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(input.windowToken, 0)
        }
        try {
            wm.removeView(p)
        } catch (e: Exception) {
            // already gone
        }
        panel = null
        panelInput = null
    }

    private fun submit(text: String) {
        if (text.isNotBlank()) panelInput?.setText("")
        hidePanel()
        submitCommand(text)
    }

    override fun submitCommand(text: String) {
        val task = text.trim()
        if (task.isEmpty()) return
        val runner = (application as FdsApp).runner
        showBubble("AI 思考中…", 0)
        skin?.onState(AssistantState.THINKING, null)
        runner.start(
            task = task,
            onEvent = { line ->
                ui.post {
                    showBubble(line, 0)
                    skin?.onState(AssistantState.WORKING, line)
                }
            },
            onDone = { answer ->
                ui.post {
                    showBubble(answer, 10_000)
                    val failed = Emotions.isFailure(answer)
                    skin?.onState(if (failed) AssistantState.ERROR else AssistantState.DONE, answer)
                    val emotion = runner.lastEmotion
                    if (!failed && emotion != null) skin?.onEmotion(emotion)
                    if (!failed) levelUp(Bond.add(this@FloatingBallService, 2), 12_000)
                }
            }
        )
    }

    /** A small text strip near the top. Not touchable, so it never blocks the app underneath. */
    private fun showBubble(text: String, hideAfterMs: Long) {
        var view = bubble
        if (view == null) {
            val tv = TextView(this)
            tv.setTextColor(ViewLook.text())
            tv.textSize = 13f
            tv.maxLines = 6
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(dp(12), dp(8), dp(12), dp(8))
            tv.background = GradientDrawable().apply {
                setColor(ViewLook.bubble()); setStroke(2, ViewLook.stroke())
                cornerRadius = dp(12).toFloat()
            }
            // 点一下展开看全部（可上下滑），再点一下收起；长按复制全文
            tv.setOnClickListener {
                if (bubbleExpanded) {
                    bubbleExpanded = false
                    tv.visibility = View.GONE
                } else if (bubbleFull.length > 70) {
                    bubbleExpanded = true
                    tv.maxLines = 20
                    tv.ellipsize = null
                    tv.movementMethod = android.text.method.ScrollingMovementMethod()
                    tv.text = bubbleFull
                    ui.removeCallbacks(hideBubbleTask)
                    ui.postDelayed(hideBubbleTask, 90_000)
                } else {
                    tv.visibility = View.GONE
                }
            }
            tv.setOnLongClickListener {
                try {
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("FDS", bubbleFull))
                    android.widget.Toast.makeText(this, "已复制全文", android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                }
                true
            }
            val lp = overlayParams(
                (resources.displayMetrics.widthPixels * 0.8).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            )
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.y = dp(60)
            wm.addView(tv, lp)
            bubble = tv
            view = tv
        }
        bubbleFull = text
        bubbleExpanded = false
        view.maxLines = 6
        view.ellipsize = TextUtils.TruncateAt.END
        view.scrollTo(0, 0)
        view.text = if (text.length > 70) text + "\n（点一下看全部，长按复制）" else text
        view.visibility = View.VISIBLE
        ui.removeCallbacks(hideBubbleTask)
        if (hideAfterMs > 0) ui.postDelayed(hideBubbleTask, hideAfterMs)
    }

    companion object {
        private const val CHANNEL = "fds_ball"
        private const val NOTIFICATION_ID = 1001
        private const val CARE_CHANNEL = "fds_care"
        private const val CARE_NOTIFICATION_ID = 1002
        private const val ACTION_CARE = "app.fds.CARE"

        /** Send this action to the service after the care settings change. */
        const val ACTION_CARE_UPDATE = "app.fds.CARE_UPDATE"

        /** 让悬浮球说一句话（extras：line、emotion）。 */
        const val ACTION_SAY = "app.fds.SAY"

        /** 悬浮球现在开着没（「她来找你」开着时顺便让桌宠冒泡）。 */
        @Volatile var alive = false
    }
}
