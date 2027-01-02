package app.fds

import android.content.SharedPreferences
import app.fds.assistant.AssistantEmotion
import app.fds.core.ai.AgentLoop
import app.fds.core.ai.AnthropicBackend
import app.fds.core.ai.DeepSeekBackend
import app.fds.core.ai.Providers
import app.fds.core.ai.ChatBackend
import app.fds.core.ai.ScreenLock
import app.fds.core.ai.ToolGroups
import app.fds.core.execution.RequestCoordinator

/**
 * Starts one AI task at a time. Used by both the main screen and the floating ball.
 * Callbacks arrive on a background thread: post to the main thread before touching views.
 */
/** Asks the user to approve actions. */
interface Approver {
    /** Blocks until answered. Returns true only if allowed. */
    fun ask(toolId: String, summary: String): Boolean

    /** 每次都由用户本人决定：不受「完全控制」和已记住的授权影响。没有界面可问时为否。 */
    fun askFresh(toolId: String, summary: String): Boolean = false

    /** 读过通知或个人信息之后的确认：0 拒绝 / 1 允许这一步 / 3 本次任务内不再为此询问。 */
    fun askCarry(toolId: String, summary: String): Int = if (askFresh(toolId, summary)) 1 else 0

    /** 0 拒绝 / 1 仅此次 / 2 本次任务内 scope 所列范围不再问。 */
    fun askTask(toolId: String, summary: String, scope: String): Int = if (ask(toolId, summary)) 1 else 0

    /** Forget any "allowed until you switch app" grants. Called when a task starts and ends. */
    fun reset()

    /** 用户按了停止：正在等的确认当场作废。 */
    fun abort() {}
    /** 只作废这个插件正在等的确认。 */
    fun abort(role: String) {}
}

class AgentRunner(
    private val core: FdsCore,
    private val prefs: SharedPreferences,
    private val approver: Approver,
    private val log: ActivityLog,
    private val conversation: ConversationStore
) {
    @Volatile
    private var cancelRequested = false

    /** The expression tag the AI put on its last reply, if any. Read it inside onDone. */
    @Volatile
    var lastEmotion: AssistantEmotion? = null

    /** AI 给上一次回复贴的记忆标签（已从回复里去掉）。 */
    @Volatile
    var lastTags: List<String> = emptyList()

    /** Forget the current conversation and start fresh. */
    fun newConversation() {
        conversation.clear(archive = true)
        app.fds.tools.device.TaskNotes.clear()
        log.add("—— 新对话")
    }

    fun memoryCount(): Int = conversation.size() + core.episodes.size() + core.memory.facts().size

    /** 设置里的“清空记忆”：近期对话、往事、AI 记下的事实全部清掉；用户自己写的铁律保留。 */
    fun clearAllMemory() {
        conversation.clear()
        core.episodes.clear()
        core.memory.facts().forEach { core.memory.delete(it.id) }
        app.fds.tools.device.TaskNotes.clear()
        log.add("—— 已清空记忆（固定规则保留）")
    }

    /** 这次任务带什么。资料库和范例每次都找相关的；[episodes]：接着前面说的才带往事。 */
    private fun contextFor(task: String, history: List<kotlinx.serialization.json.JsonObject>, episodes: Boolean): TaskContext {
        val who = Characters.activeId(prefs)
        return TaskContext(
            // 1.9.208：智能体的资料库（用户喂的语料），只取和这次相关的几段
            kb = try { Knowledge.recall(core.appContext, who, task) } catch (e: Throwable) { emptyList() },
            // 1.9.209：范例对话（用户挑的标准答案），让换了哪家 AI 风格都一致
            ex = try { Examples.pick(task, Examples.all(core.appContext, who)) } catch (e: Throwable) { emptyList() },
            past = if (!episodes) emptyList() else try { core.episodes.recall(task, 5).map { "- " + TimeSense.ago(it.t) + " " + it.tags.joinToString("") { t -> "#$t " } + it.text } } catch (e: Throwable) { emptyList() },
            talk = history
        )
    }

    /** 上一个任务做过的动作（每步一行），体检用来检查 AI 是不是真的动手了。 */
    @Volatile
    var lastActions: List<String> = emptyList()
        private set

    @Volatile
    private var taskHandle: app.fds.core.kernel.grant.TaskHandle? = null
    @Volatile private var lifetime: RunnerLifetime? = null
    private val taskSlot = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var taskRole: Principals.LocalPin? = null
    /** Includes the short interval before running=true and while workers drain. */
    val taskBusy: Boolean get() = taskSlot.get() || running

    /**
     * 任务租约范围。桥接/正式版且安全组件就绪时，按用户在「文件管理」里已同意的范围，
     * 逐个顶层文件夹签发“读 + 交给预演组件”的用途授权（不用通配，不由 AI 决定）。
     */
    private fun taskScope(previewAllowed: Boolean): app.fds.core.kernel.grant.Scope {
        val keys = linkedSetOf("file.write:*", "file.read:*")
        try {
            val c = core.appContext
            val componentReady = previewAllowed && if (BuildConfig.FDS_WORKER_PRODUCTION)
                app.fds.update.SecureComponent.state(c) == app.fds.update.SecureComponent.State.READY
            else TaskFixture.workerReady(c)
            if (componentReady) {
                val g = app.fds.tools.files.FsGuard
                val tops = when (g.mode(c)) {
                    "folders" -> g.folders(c).toList()
                    "all" -> g.root().listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.map { it.name } ?: emptyList()
                    else -> emptyList()
                }.filter { it.isNotBlank() && '*' !in it && ':' !in it && it.none { ch -> ch.isISOControl() } }.sorted().take(200)
                if (tops.isNotEmpty()) {
                    keys += "script.preview:python-worker"
                    for (t in tops) { keys += "file.read:$t"; keys += "file.preview.python:$t" }
                }
            }
        } catch (e: Throwable) { }
        return app.fds.core.kernel.grant.Scope(keys)
    }

    /** Stops the running task at the next step (an AI reply already on its way is waited for). */
    fun cancel() {
        cancelRequested = true
        plugins.stopStartedBy(taskHandle)
        try { app.fds.core.kernel.grant.Grants.endTask(taskHandle) } catch (e: Throwable) { }   // 按停止：只收回这个任务的租约和未用的授权
        paused = false
        // 正在等 AI 回复的请求立刻掐断，不用等它回完
        for (b in liveBackends) try { b.abort() } catch (e: Exception) { }
        // 1.9.9：正在跑的 Python 当场结束；界面立刻显示“已停止”，不等这一步工具做完（之后不会再动手）
        app.fds.tools.device.PySandbox.stopAll = true
        // 1.9.26：正在跑的工具（等网页、等弹窗、等子任务…）也当场中断
        try { app.fds.core.execution.RequestCoordinator.cancelEverything() } catch (e: Throwable) { }
        approver.abort()
        val hook = stopHook
        stopHook = null
        try { hook?.invoke() } catch (e: Throwable) { }
    }

    @Volatile
    private var stopHook: (() -> Unit)? = null

    private val liveBackends = java.util.concurrent.CopyOnWriteArrayList<ChatBackend>()

    /** 悬浮球上的“暂停”：任务停在下一步开始前，按“继续”接着做。 */
    @Volatile
    var paused = false
        set(v) {
            field = v
            checkpointPaused(v)
            // 本地模型一步可能要想好几分钟：暂停时立刻中断这一步（继续后重新想）。云端的回得快，不中断，免得白花额度。
            if (v) for (b in liveBackends) if (b is app.fds.local.LocalBackend) try { b.abort() } catch (e: Exception) { }
        }

    // ---- 任务断点（见 Checkpoint）：每步记一行，正常结束或主动停止才删掉 ----
    @Volatile private var cp: Cp? = null

    @Synchronized
    private fun checkpointStep(line: String) {
        val c = cp ?: return
        val n = Checkpoint.addStep(c, line)
        cp = n
        try { Checkpoint.save(prefs, n) } catch (e: Exception) { }
    }

    /** 1.9.96：工具开始执行前先记下「正在做哪一步」，中断在这里时恢复会先检查、不直接重做。 */
    @Synchronized
    private fun checkpointStarting(label: String) {
        val c = cp ?: return
        val n = Checkpoint.withPending(c, label)
        cp = n
        try { Checkpoint.save(prefs, n) } catch (e: Exception) { }
    }

    init { Checkpoint.onStart = { checkpointStarting(it) } }

    @Synchronized
    private fun checkpointPaused(p: Boolean) {
        val c = cp ?: return
        val n = Checkpoint.withPaused(c, p)
        cp = n
        try { Checkpoint.save(prefs, n) } catch (e: Exception) { }
    }

    @Synchronized
    private fun checkpointBegin(goal: String, by: String) {
        if (DutyFence.active != null) { cp = null; return }
        try { TaskConsole.setBy(by) } catch (e: Exception) { }
        val old = try { Checkpoint.load(prefs) } catch (e: Exception) { null }
        // “断点恢复”接着原来的记录记；别的新任务重新开始
        val n = if (goal.startsWith(Checkpoint.RESUME_TAG) && old != null) Checkpoint.withBy(Checkpoint.withPaused(old, false), by) else Checkpoint.begin(goal, System.currentTimeMillis(), by)
        cp = n
        try { Checkpoint.save(prefs, n) } catch (e: Exception) { }
    }

    @Synchronized
    private fun checkpointEnd(keep: Boolean, why: String = "") {
        if (DutyFence.active != null) { cp = null; return }
        if (!keep) {
            cp = null
            try { Checkpoint.clear(prefs) } catch (e: Exception) { }
        } else {
            cp?.let { try { Checkpoint.save(prefs, Checkpoint.withWhy(Checkpoint.withPaused(it, false), why)) } catch (e: Exception) { } }
            cp = null
        }
    }

    private val supplements = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** 任务运行中补充一句话，AI 在下一步开始前会看到。 */
    fun supplement(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && running && supplements.add(Checkpoint.whole(t))
    }
    /** 任务结束时还没交给 AI 的补充。只算用户写的，不算 FDS 自己加的。 */
    private fun unread(): String { val l = generateSequence { supplements.poll() }.filter { it != Baton.RESUMED }.toList()
        return if (l.isEmpty()) "" else "\n\n（任务结束前未能处理您补充的内容：" + l.joinToString("；") { it.take(200) } + "。如仍需要，请重新发送）" }

    /**
     * 任务中途改目标：AI 在下一步开始前会收到新目标，已做的步骤保留、不重做，只调整剩下的。
     * 断点里的目标也同步改掉，之后恢复或换 AI 接力用的都是新目标。
     */
    fun changeGoal(newGoal: String): Boolean {
        if (newGoal.isBlank() || !running) return false
        val g = Checkpoint.whole(newGoal)
        currentGoal = g   // 稍后继续、界面、断点都从这里拿，不能还是旧目标
        supplements.add("【改目标】用户把这个任务的目标改成了：" + g + "。之前已做完的步骤保留，不要重做；只按新目标调整剩下要做的事。")
        try { TaskConsole.changeGoal(g) } catch (e: Exception) { }
        synchronized(this) {
            val c = cp
            if (c != null) {
                val n = Checkpoint.withGoal(c, g)
                cp = n
                try { Checkpoint.save(prefs, n) } catch (e: Exception) { }
            }
        }
        log.add("用户把目标改成：" + g)
        return true
    }

    private fun waitWhilePaused() {
        if (!paused) return
        while (paused && !cancelRequested) {
            try { Thread.sleep(300) } catch (e: InterruptedException) { return }
        }
        if (!cancelRequested) supplements.add(Baton.RESUMED)
    }

    @Volatile
    var running = false
        private set

    /** 正在做（或刚做完）的任务和结果：界面被系统回收重建后，靠这几个找回状态，不会误报“任务中断”。 */
    @Volatile var currentGoal: String = ""
        private set
    @Volatile var lastResult: String = ""
        private set
    /** 第几次任务。界面靠它认出「换了一个任务」，两次轮询之间做完的也不会漏。 */
    @Volatile var runNo = 0
        private set

    /** 任务接力：下一次 start 用这个 AI 来做（"local" = 本地模型，其余是云端服务商 id）。用一次就清掉。 */
    @Volatile
    var relayTo: String? = null

    /** 1.9.197：当前智能体选了网页版 AI（记忆和工具由 FDS 每次带上）。 */
    @Volatile private var forceWeb = false
    /** 1.9.208：当前智能体指定的网页版网站（提供方存成 web:网站）；空就用全局选的。 */
    @Volatile private var forceSite: String? = null
    /** 正在做的是后台定时任务，界面上没有它的对话。 */
    val background get() = core.background
    /** 1.9.211：这次任务的 API 参数快照，建模型连接时传进去 */
    @Volatile private var taskApi: app.fds.core.ai.ApiParams.P = app.fds.core.ai.ApiParams.P()
    private fun webSite(def: String): String = forceSite ?: (prefs.getString("web_site", def) ?: def)

    /** Always reports back through onDone when it cannot start. Returns true if the task started. */
    fun start(
        task: String,
        onEvent: (String) -> Unit,
        onDone: (String) -> Unit
    ): Boolean = admit(task, onEvent, onDone, RemoteCaller.active)

    /** 到点回来接着做。far：当初那件事追到头是不是手机外面的 AI 派的。 */
    fun comeBack(task: String, far: Boolean, refused: (String) -> Unit): Boolean = admit(task, { }, refused, far)

    /** 用户点了停止，任务正在收尾。 */
    val stopping get() = cancelRequested
    /** 正在做的任务来自手机外面。它不能再去控制另一台手机（docs/DEVICE-LINK.md 第 8 节）。 */
    @Volatile var far = false
        private set

    /** 正在跑的插件，和智能体的任务各跑各的。 */
    internal val plugins = app.fds.plugin.PluginLanes(core, approver, log, ::grantScope, ::loadSwitches) { taskBusy }
    /** 用户点了插件的「运行」，或智能体按用户的话启动（by）。 */
    internal fun startPlugin(run: app.fds.plugin.PluginRun, by: app.fds.plugin.PluginAi.Start? = null, onDone: (String) -> Unit): Boolean = plugins.start(run, by, onDone)
    /** 正在做任务的智能体编号；没有任务就是空。 */
    internal val roleId: String? get() = taskRole?.roleId
    /** 正在做的这一个任务；没有就是空。只用来认是不是同一个。 */
    internal val taskToken: Any? get() = taskHandle
    /** 智能体的任务和所有插件一起停。安装更新、悬浮球上的「全部停止」用。只停当前任务用 [cancel]。 */
    fun stopAll() { cancel(); plugins.stopAll() }

    internal fun startDuty(duty: Duty, task: String, done: (String) -> Unit): Boolean =
        admit(task, {}, done, false, duty)

    private fun admit(task: String, onEvent: (String) -> Unit, onDone: (String) -> Unit, from: Boolean = false, duty: Duty? = null): Boolean {
        val once = java.util.concurrent.atomic.AtomicBoolean(false)
        // 1.9.142：可信入口只在新任务开始时签发句柄；结束/停止只收回当时那一个
        // 1.9.143：先原子拿到唯一运行槽，再签发这次任务的句柄。没拿到槽的请求（忙碌被拒等）
        // 不持有任何句柄，结束时也不碰正在运行的任务（不收回它的授权、不清它的停止钩子）。
        // 配对更新安装期间（闸门关闭）不开始任何任务
        // 先拿运行槽，再在同一入场计数里登记；升级闸门关着就放回运行槽并拒绝。登记持有到 finish。
        val owner = !running && taskSlot.compareAndSet(false, true)
        if (owner && !app.fds.update.UpgradeGate.tryEnter()) {
            taskSlot.set(false)
            try { onDone("正在安装更新，任务已暂停，请在安装完成或取消后重试") } catch (e: Exception) { }
            return false
        }
        if (owner) cancelRequested = false
        val role = if (owner) try { Principals.pinLocal(core.appContext) } catch (_: Exception) { null } else null
        val handle = if (owner && role?.live() == true &&
            (duty == null || (role.roleId == duty.role && !role.chatOnly &&
                runCatching { SocialDuties.valid(core.appContext, duty) }.getOrDefault(false)))) try {
            app.fds.core.kernel.grant.Grants.beginTask(role.roleId) { preview ->
                if (role.chatOnly) app.fds.core.kernel.grant.Scope.of("chat.respond:local")
                else taskScope(preview)
            }
        } catch (_: Exception) { null } else null
        if (owner && (handle == null || role?.live() != true)) {
            app.fds.core.kernel.grant.Grants.endTask(handle)
            app.fds.update.UpgradeGate.exit()
            taskSlot.set(false)
            try { onDone("任务授权不可用或已变化，请重新开始") } catch (_: Exception) { }
            return false
        }
        if (owner) {
            far = from
            taskHandle = handle
            taskRole = role
            DutyFence.begin(duty)
            OnBehalf.task = role?.let { Principals.localId(it.roleId) }
            role?.let { UpgradeHint.begin(Principals.localId(it.roleId)) }
        }
        // 1.9.143：没拿到运行槽就立刻返回，不进入任何启动流程（不改 BenchGrant/currentGoal 等）
        if (!owner) { try { onDone("已有任务正在运行，请稍候") } catch (e: Exception) { }; return false }
        val finish: (String) -> Unit = { raw ->
            if (once.compareAndSet(false, true)) {
                var result = raw
                if (owner) {
                    stopHook = null
                    // 1.9.135：任务结束，收回「仅这次任务」的应用授权
                    try { if (!plugins.busy) app.fds.tools.screen.ScreenPrivacy.endTask() } catch (e: Throwable) { }
                    try { app.fds.core.kernel.grant.Grants.endTask(handle) } catch (e: Throwable) { }
                    if (taskHandle === handle) taskHandle = null
                    role?.let { app.fds.tools.screen.HandTurn.leave(Principals.localId(it.roleId)) }
                    // 任务里同意过的长期权限现在才生效：中途改级别会让这个任务立刻作废
                    role?.let { r -> try { val id = Principals.localId(r.roleId)
                        // 刚同意过长期权限的，不再紧接着提醒升级
                        if (!AccessRequest.taskEnded(r) { m -> log.add(m) }) UpgradeHint.taskEnded(core.appContext, id) } catch (e: Throwable) { } }
                    try { TaskConsole.finish(result) } catch (e: Exception) { }
                    try { AiTerminal.add("done", "任务结束，以下为回答：\n" + result) } catch (e: Exception) { }
                    try { AssistantSignals.progress?.invoke(null) } catch (e: Exception) { }
                    try { WorkingGlow.done(!result.startsWith("已停止")) } catch (e: Throwable) { }
                    try { WorkflowRuns.onTaskDone(result, "run:$runNo") } catch (e: Exception) { }
                    result += unread()
                    lastResult = result
                    // Reporting completion is independent of draining worker threads.
                }
                onDone(result)
            }
        }
        val life = RunnerLifetime {
            try {
                if (!once.get()) finish("任务中止，请检查结果")
            } finally {
                running = false
                lifetime = null
                taskRole = null
                DutyFence.begin(null)
                OnBehalf.task = null
                taskSlot.set(false)
                app.fds.update.UpgradeGate.exit()
            }
        }
        lifetime = life
        try {
            PySandboxReset.reset()
            // 1.9.139：任务开始由可信入口签发任务租约（文件夹范围仍由文件适配器按用户设置收窄）
            stopHook = {
                life.stop()
                finish(if (duty != null) "已停止本次账号任务，不会重放。" else "已停止。已完成的步骤已保留，发送「继续」可从断点恢复。")
            }
            if (handle == null || handle.epoch != app.fds.core.kernel.grant.Grants.epoch()) {
                life.stop()
                finish("任务已停止")
                return false
            }
            return startInner0(task, onEvent, finish)
        } catch (_: java.util.concurrent.CancellationException) {
            finish("任务已停止")
            return false
        } finally { life.exit() }
    }

    /** 用户在 FDS 里设的开关里，还要提前交给别处的。其余的由 FdsCore 用的时候现读。 */
    private fun loadSwitches() {
        app.fds.tools.shizuku.ShizukuShell.rootEnabled = prefs.getBoolean("root_ok", false)
    }

    private fun startInner0(task: String, onEvent: (String) -> Unit, finish: (String) -> Unit): Boolean = startInner(
        task.also { if (!running) { currentGoal = it; lastResult = ""; runNo++; try { WorkflowRuns.started(core.appContext, it, "run:$runNo") } catch (e: Exception) { } }; try { if (!running) { TaskConsole.begin(it); if (!it.startsWith(Checkpoint.RESUME_TAG)) AiTerminal.beginRun() } } catch (e: Exception) { } },
        { line -> try { TaskConsole.feed(line) } catch (e: Exception) { }; try { AiTerminal.event(line) } catch (e: Exception) { }; try { AssistantSignals.progress?.invoke(line) } catch (e: Exception) { }; onEvent(line) },
        finish
    )

    private object PySandboxReset { fun reset() { app.fds.tools.device.PySandbox.stopAll = false } }

    private fun startInner(
        task: String,
        onEvent: (String) -> Unit,
        onDone: (String) -> Unit
    ): Boolean {
        val runH = taskHandle   // 1.9.143：本次运行的句柄在入口快照，异步分支也用这一份
        if (running) {
            onDone("已有任务正在运行，请稍候")
            return false
        }
        if (!task.startsWith(Checkpoint.RESUME_TAG)) TaskOutputs.clear()
        // 1.9.196：当前智能体指定了用哪家 AI（且有钥匙）就用那家
        val charRaw = try { Characters.providerOf(core.appContext, Characters.activeId(prefs)) } catch (e: Exception) {
            onDone("无法读取智能体模型设置，请重新选择。")
            return false
        }
        if (AgentModel.local(charRaw)) {
            relayTo = null
            forceWeb = false
            forceSite = null
            val name = AgentModel.fileName(charRaw)
            if (name == null) {
                onDone("请重新选择本地 GGUF 文件。")
                return false
            }
            return startLocal(task, onEvent, onDone, name)
        }
        forceWeb = charRaw == "web" || charRaw?.startsWith("web:") == true
        forceSite = charRaw?.takeIf { it.startsWith("web:") }?.substringAfter("web:")?.takeIf { it.isNotBlank() }
        // 1.9.211：当前智能体开发者模式里配的 API 参数
        taskApi = try { core.persona.apiParams() } catch (e: Throwable) { app.fds.core.ai.ApiParams.P() }
        if (forceWeb && relayTo == null) return startCloud(task, onEvent, onDone, false, h = runH)
        val charProv = charRaw?.takeIf { it != "web" && core.keyVault.hasKey(Providers.slot(it)) }
        if (DutyFence.active != null && !charRaw.isNullOrBlank() && charProv == null) {
            onDone("指定的模型不可用，请检查模型设置。")
            return false
        }
        val relay = if (DutyFence.active != null) charProv else relayTo ?: charProv ?: Team.ai(prefs, core.keyVault, Team.ROLE_EXEC, localUsable())?.id
        relayTo = null
        if (relay != null) {
            if (relay == "local") return startLocal(task, onEvent, onDone)
            val hit = if (prefs.getBoolean("sens_block", true)) app.fds.privacy.Router.sensitiveHit(prefs, task) else null
            if (hit == null) return startCloud(task, onEvent, onDone, false, relay, h = runH)
            running = true
            checkNotNull(lifetime).launch {
                val ok = approver.ask("privacy.upload", "接力的任务包含敏感词「$hit」。是否发送给云端 AI（" + Providers.byId(relay).name + "）吗？选择「不允许」则不发送。")
                approver.reset()
                running = false
                if (!ok) {
                    log.add("已拦截：接力内容含敏感词「$hit」，未上传云端")
                    onDone("已取消：接力内容含敏感词，未发送至云端 AI。")
                } else startCloud(task, onEvent, onDone, false, relay, h = runH)
            }
            return true
        }
        if (prefs.getString("ai_source", "cloud") == "local") return startLocal(task, onEvent, onDone)
        if (prefs.getString("ai_source", "cloud") == "web") return startCloud(task, onEvent, onDone, false, h = runH)

        // ---- 使用策略：聊天用哪个模型、敏感内容是否上传 ----
        val operation = app.fds.privacy.Router.isOperation(task)
        val route = prefs.getString("chat_route", "cloud") ?: "cloud"
        val localOk = localUsable()
        val hit = if (prefs.getBoolean("sens_block", true)) app.fds.privacy.Router.sensitiveHit(prefs, task) else null
        if (!operation) {
            val wantLocal = route == "local" || (route == "auto" && localOk) || (hit != null && localOk)
            if (wantLocal) {
                if (localOk) {
                    if (hit != null && route != "local") log.add("检测到敏感词「$hit」：本条内容仅由本地模型处理，未上传云端")
                    return startLocal(task, onEvent, onDone)
                }
                log.add("无可用的本地模型，本次改用云端")
                onEvent("无可用的本地模型，改用云端")
            }
        }
        if (hit != null) {
            val providerName = Providers.byId(prefs.getString("provider", "deepseek")).name
            running = true
            checkNotNull(lifetime).launch {
                val ok = approver.ask(
                    "privacy.upload",
                    "本条内容含敏感词「$hit」。是否发送至云端 AI（$providerName）？选择「不允许」则不发送。"
                )
                approver.reset()
                running = false
                if (!ok) {
                    log.add("已拦截：含敏感词「$hit」，没有上传云端")
                    onDone("已取消：本条内容含敏感词，未发送至云端 AI。可在「模型」页将对话改为本地模型，或编辑敏感词。")
                } else {
                    log.add("您已允许将含敏感词「$hit」的内容发送至云端")
                    startCloud(task, onEvent, onDone, route != "cloud" && localOk, h = runH)
                }
            }
            return true
        }
        return startCloud(task, onEvent, onDone, route != "cloud" && localOk, h = runH)
    }

    /** 1.9.114：这句话是不是接着前面说的（需要聊天历史）。很短的回复（“好”“试试”）也算。 */
    internal fun needsHistory(task: String): Boolean {
        val t = task.trim()
        if (t.length <= 12) return true
        return Regex("刚才|刚刚|上面|上次|上一|之前|前面|继续|接着|再来|再做|重做|重新|还是|同样|一样|改成|换成|把它|它的|你说|你提|我说过|记得|不对|错了|不行|没成|怎么回事|你刚|你上").containsMatchIn(t)
    }

    private fun localUsable(): Boolean {
        val f = localModelFile() ?: return false
        return app.fds.local.GgufInfo.isKnownOk(app.fds.local.GgufInfo.architecture(f)) || prefs.getBoolean("local_force", false)
    }

    private fun txt(m: kotlinx.serialization.json.JsonObject): String =
        (m["role"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty() + ": " +
            (m["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()

    private fun msg(role: String, text: String): kotlinx.serialization.json.JsonObject =
        kotlinx.serialization.json.buildJsonObject {
            put("role", kotlinx.serialization.json.JsonPrimitive(role))
            put("content", kotlinx.serialization.json.JsonPrimitive(text))
        }

    /** 发给云端前精简历史：有本地模型就让它压成摘要，否则只留最近 2 轮。 */
    private fun condense(h: List<kotlinx.serialization.json.JsonObject>, useLocal: Boolean): List<kotlinx.serialization.json.JsonObject> {
        if (!prefs.getBoolean("condense", true) || h.size <= 4) return h
        val recent = h.takeLast(4)
        val older = h.dropLast(4)
        var summary: String? = null
        val file = localModelFile()
        if (useLocal && file != null) {
            summary = try {
                core.localLlm.ensureLoaded(file.absolutePath)
                core.localLlm.generate(
                    "把下方的对话压缩成最多 5 行要点：只保留事实、偏好和未完成的事；移除姓名、号码、地址等私人信息。",
                    older.joinToString("\n") { txt(it) }.takeLast(3000)
                ).trim().take(600)
            } catch (e: Throwable) {
                null
            }
        }
        if (summary.isNullOrBlank()) {
            // 没有本地模型：不丢掉更早的话，把它们压成一行一条的提要（免费，不调 AI）
            val lines = older.filter { (it["role"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "user" || txt(it).isNotEmpty() }
                .chunked(2).mapNotNull { pair ->
                    val q = pair.getOrNull(0)?.let { txt(it) }?.replace(Regex("\\s+"), " ")?.take(60) ?: return@mapNotNull null
                    val a = pair.getOrNull(1)?.let { txt(it) }?.replace(Regex("\\s+"), " ")?.replace(Regex("（我当时执行了：[^）]*）"), "")?.take(80) ?: ""
                    "- 用户：" + q + (if (a.isNotBlank()) " → 我：" + a else "")
                }
            log.add("历史对话较长：更早的 " + lines.size + " 轮压成提要，最近 2 轮原样发送")
            return listOf(msg("user", "（更早的对话提要）\n" + lines.joinToString("\n").takeLast(2500)), msg("assistant", "好的，我记得。")) + recent
        }
        log.add("历史对话已由本地模型精简成 " + summary.length + " 字摘要，再发给云端")
        return listOf(msg("user", "（此前对话的摘要）\n$summary"), msg("assistant", "已记录。")) + recent
    }

    private fun startCloud(
        task: String,
        onEvent: (String) -> Unit,
        onDone: (String) -> Unit,
        condenseWithLocal: Boolean = false,
        providerOverride: String? = null,
        h: app.fds.core.kernel.grant.TaskHandle? = taskHandle
    ): Boolean {
        GptChan.sync(prefs)
        val provider = Providers.byId(providerOverride ?: prefs.getString("provider", "deepseek"))
        val webMode = providerOverride == null && (forceWeb || prefs.getString("ai_source", "cloud") == "web")
        // 只在安全测试包里生效的固定模型输入（正式包名下永远不走）：只替换模型回复，其余走真实任务链路
        val testModel = TaskFixture.modelFor(core.appContext.packageName)
        val key = if (testModel != null) "test" else if (webMode) "" else core.keyVault.load(Providers.slot(provider.id))
        if (key == null) {
            onDone(Lines.noKey())
            return false
        }
        val modelPref = if (provider.id == "deepseek") "model" else "model_" + provider.id
        val model = prefs.getString(modelPref, provider.defaultModel)?.trim().orEmpty().ifEmpty { provider.defaultModel }
        val url = if (provider.id == Providers.CUSTOM) {
            val raw = prefs.getString("custom_url", "")?.trim().orEmpty()
            if (!raw.startsWith("https://")) {
                onDone("自定义接口的网址要以 https:// 开头，请在设置里填写")
                return false
            }
            Providers.chatUrl(raw)
        } else {
            provider.url
        }
        loadSwitches()

        val steps = java.util.Collections.synchronizedList(ArrayList<String>())
        Usage.resetTask()
        liveBackends.clear()
        app.fds.webai.WebBrainBackend.pendingImages = emptyList()   // 上次没发出去的图不能混进这一次
        fun mk(): ChatBackend = if (testModel != null) testModel() else if (webMode) {
            val sid = webSite("deepseek")
            val ses = app.fds.webai.WebAiManager.session(core.appContext, sid)
                ?: throw java.io.IOException("找不到网页 AI 配置：$sid")
            app.fds.webai.WebBrainBackend(ses).also { liveBackends.add(it) }
        } else (if (provider.openAiStyle) DeepSeekBackend(key, model, url, provider.id == "deepseek", taskApi)
        else AnthropicBackend(key, model, url, taskApi)).also { liveBackends.add(it) }
        // 1.9.10 聊天快车道：只是聊天/简单问答时，只给几个只读小工具（查网页、看时间、计算、回忆），少发几万字说明，回得快
        // 1.9.192：关掉聊天快车道。它靠正则猜「这句是闲聊」，猜错时只给 AI 几个小工具，AI 就说「我没有工具」。
        val chatOnly = taskRole?.chatOnly == true
        val doingDuty = DutyFence.active != null
        val fastChat = chatOnly
        val brain = mk()
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.coordinator,
            backend = brain,
            askApproval = { toolId, summary ->
                // A fixed response must never approve an action, even during teardown.
                testModel == null && approver.ask(toolId, summary)
            },
            askFresh = { toolId, summary -> testModel == null && approver.askFresh(toolId, summary) },
            askCarry = { toolId, summary -> if (testModel != null) 0 else approver.askCarry(toolId, summary) },
            askTask = { toolId, summary, grants -> if (testModel != null) 0 else approver.askTask(toolId, summary, grantScope(toolId, grants)) },
            onEvent = { line ->
                log.add(line)
                onEvent(line)
            },
            maxSteps = stepLimit(),
            maxSeconds = secondsLimit(),
            isCancelled = { cancelRequested },
            // 1.9.112：脚本优先（闲聊、断点续做、专注台、出门不用）
            scriptFirst = !doingDuty && !fastChat && !task.startsWith(Checkpoint.RESUME_TAG) && !task.contains("【专注台】"),
            // 1.9.122：技能库（学会的带参数计划），存在本机
            skillsLoad = { prefs.getString("skills_v1", null) },
            skillsSave = { prefs.edit().putString("skills_v1", it).apply() },
            // 1.9.129：运行时 v3（问一次要完整方案，本地执行验收）——和脚本优先同样的场合才用，可在设置里关掉
            v3 = !doingDuty && prefs.getBoolean("runtime_v3", true) && !fastChat && !task.startsWith(Checkpoint.RESUME_TAG) && !task.contains("【专注台】"),
            voice = { if (Bench.isBench(task)) "" else Prompts.voice(core.persona) },
            workspaceRoot = { try { app.fds.tools.device.CodeWorkspace.root(core.appContext) } catch (e: Throwable) { null } },
            programHost = app.fds.core.kernel.fs.FsProgram(core.appContext, h),   // 1.9.143：绑定本次运行自己的句柄，不读全局当前任务
            // 1.9.104：闲聊只发短提示词（人设 + 陪伴 + 底线），不发整套办事规则
            systemPrompt = if (fastChat) Prompts.chatLite(core.memory, core.persona, prefs) + Prompts.CHAT_ONLY_NOTE + (if (ChatBox.ready) Prompts.CHAT_BOX_NOTE else "") else Prompts.build(core.memory, core.persona, prefs, episodes = core.episodes, groups =
                groupsFor(task) + (if (app.fds.tools.dev.DevMode.on(prefs)) setOf("code") else emptySet())),
            // “不用屏幕”的出门：主人在用手机或手机熄屏，连碰屏幕的工具都不给
            hiddenTools = unusedTools() + setOf("fds.task", "fds.task_result") +
                // 1.9.18：专注台里只给读改代码、查资料的工具，碰不到屏幕、别的应用和手机文件
                (if (task.contains("【专注台】")) core.registry.descriptors().map { it.id }.filter { !FocusBench.allowedTool(it) }.toSet() else emptySet()),
            onStep = { steps.add(it); checkpointStep(it) },
            pollSupplement = { supplements.poll() },
            waitIfPaused = { waitWhilePaused() },
            isPaused = { paused },
            lastTalk = if (Bench.isBench(task)) null else try { conversation.lastTime() } catch (e: Throwable) { null },
            agenda = { if (doingDuty || Bench.isBench(task) || chatOnly) emptyList() else TimeSense.agenda(core.appContext) },
            rolePin = taskRole,
            chatBox = if (chatOnly && ChatBox.ready) ChatBox.Runner { code, stopped -> ChatBox.run(core.appContext, code, stopped) } else null,
            // 别的手机派来的活不能用
            own = { if (doingDuty || chatOnly || far || task.contains("【专注台】")) emptyList() else app.fds.plugin.OwnTools.now(core.appContext) }
        )
        if (chatOnly || doingDuty) core.spawn.launcher = null else setupHelpers { mk() }
        supplements.clear()
        paused = false
        approver.reset()
        log.add("—— 新任务：" + task)
        // 断点恢复不重新起算：「撤回这次任务」要连中断前的改动一起撤
        if (!Bench.isBench(task) && !task.startsWith(Checkpoint.RESUME_TAG)) try { UndoLog.markTask(core.appContext, (taskRole ?: Principals.pinCurrent())?.let { Principals.localId(it.roleId) }.orEmpty()) } catch (e: Throwable) { }
        running = true
        checkNotNull(lifetime).launch {
            // 体检：每一项都从零开始，不带聊天记录和往事，也不记进去，成绩才可比
            val bench = Bench.isBench(task)
            // 1.9.114：干活的任务只有话里接着前面说（刚才、继续、把它…）时才带聊天历史和往事；否则一句不带（以前写个小程序也带着 4 轮闲聊 + 5 件往事）
        val keepHistory = fastChat || task.startsWith(Checkpoint.RESUME_TAG) || needsHistory(task) || chatty(task)
        val carry = if (bench || doingDuty) TaskContext() else if (!keepHistory) contextFor(task, emptyList(), episodes = false)
            else contextFor(task, try { condense(conversation.history(), condenseWithLocal) } catch (e: Throwable) { conversation.history().takeLast(4) }, episodes = true)
        val history = carry.messages
            val remembered = try { core.memory.facts().size.coerceAtMost(if (fastChat) 20 else 60) } catch (e: Throwable) { 0 }
            log.add("发给云端（" + (if (webMode) "网页版 " + webSite("").ifEmpty { "AI" } else provider.name) + "）：" + carry.words(task.length, remembered) + "。之后读到的屏幕文字、工具结果也会发给它")
            // ---- 工作模式：先想清楚、给用户看方案，确认后才动手 ----
            // 开发模式：把一句话包成“读懂→确认→改→提交→盯构建→修→交付”的固定流程，并且一定先给用户看方案
            // AI 出门玩：用户在设置里已经同意过，不走开发模式、不再弹方案确认
            val outingTask = bench || doingDuty
            val devOn = !chatOnly && app.fds.tools.dev.DevMode.on(prefs) && !task.startsWith(Checkpoint.RESUME_TAG) && !outingTask
            val baseTask = if (devOn) app.fds.tools.dev.DevMode.wrap(task, app.fds.tools.dev.DevMode.repo(prefs)) else task
            if (devOn) log.add("开发模式：目标仓库 " + app.fds.tools.dev.DevMode.repo(prefs).ifEmpty { "（未填写，将先询问）" })
            var runTask = baseTask
            // 配方：同样的话做成功过，先照上次的步骤做；这时不再做方案、不开议会、不派团队（体检、出门玩、接着做、开发模式不用配方）
            val plainTask = !bench && !outingTask && !task.startsWith(Checkpoint.RESUME_TAG) && !devOn
            val recipe = if (plainTask && !chatOnly) try { if (ToolGroups.road(task) == ToolGroups.Road.WEB) null else Recipes.find(prefs, task) } catch (e: Throwable) { null } else null
            if (recipe != null) log.add("配方：这句话以前做成过，跳过方案和议会，先照着做 " + recipe.steps.size + " 步")
            // 用户只是在聊天：不当任务办，不走方案、议会、团队和润色
            val chatMode = chatOnly || (plainTask && recipe == null && fastChat)
            if (chatMode) {
                log.add("仅对话：不当任务办，只能聊天和在隔离环境里跑 Python")
                runTask = baseTask + Prompts.CHAT_NOTE_PLAIN
            }
            // 你自己已经写好了步骤：不再开方案和议会，直接照着做
            val stepsGiven = !devOn && plainTask && recipe == null && TaskShape.stepsGiven(task)
            if (stepsGiven && (prefs.getBoolean("work_mode", false) || prefs.getBoolean(app.fds.team.Council.PREF_ON, false)))
                log.add("任务已包含具体步骤：跳过方案和议会，直接执行")
            if (((prefs.getBoolean("work_mode", false) && !outingTask) || devOn) && recipe == null && !stepsGiven && !chatMode) {
                var plan = try { workPlan(baseTask, history, { mk() }, onEvent) } catch (e: Throwable) { "" }
                // 方案没做出来就停下问用户：工作模式说好了先看方案再动手，不能悄悄跳过
                while (plan != null && plan.isEmpty()) {
                    if (cancelRequested) { plan = null; break }
                    log.add("工作模式：方案制定失败，等待用户选择")
                    when (core.asker.ask("方案制定失败，任务尚未执行。请选择后续操作：", listOf("重新制定方案", "不制定方案，直接执行", "取消"))) {
                        "重新制定方案" -> plan = try { workPlan(baseTask, history, { mk() }, onEvent) } catch (e: Throwable) { "" }
                        "不制定方案，直接执行" -> break
                        else -> plan = null
                    }
                }
                if (plan == null) {
                    approver.reset()
                    liveBackends.clear()
                    running = false
                    log.add("工作模式：方案未获批准，未开始执行")
                    onDone(if (cancelRequested) "已停止" else "任务未执行。如需调整，请说明修改要求，将重新制定方案。")
                    return@launch
                }
                if (plan.isNotBlank()) {
                    runTask = baseTask + "\n\n【用户已确认的方案，请按它执行；遇到方案没覆盖的情况，先自己想办法】\n" + plan
                    try { TaskConsole.setPlan(plan) } catch (e: Exception) { }
                }
            }
            // ---- AI 议会：几家 AI 各出方案、匿名投票，赢的方案交给执行员 ----
            if (!cancelRequested && !outingTask && !task.startsWith(Checkpoint.RESUME_TAG) && !devOn && recipe == null && !stepsGiven && !chatMode) {
                val resolution = try { council(task, onEvent) } catch (e: Throwable) { log.add("AI 议会出错，跳过：" + (e.message ?: "")); "" }
                if (resolution.isNotBlank()) runTask += "\n\n" + resolution
            }
            var teamPlanned: app.fds.team.TaskBoardLogic.TeamPlan? = null
            val goalForCheckpoint = runTask // 断点里记的目标不带研究资料（资料另存在任务板上）
            if (!doingDuty && !cancelRequested) {
                val resuming = task.startsWith(Checkpoint.RESUME_TAG)
                val saved = if (resuming) loadBoard() else null
                if (!resuming) { try { prefs.edit().remove("task_board").remove(app.fds.tools.device.TaskStepsTool.KEY).apply() } catch (e: Exception) { } }
                // 恢复或接力：不重新安排、不重新研究，直接用任务板上记的安排和资料，从“执行”接着做
                teamPlanned = if (resuming) saved?.let { b -> if (b.polish.isNotEmpty()) app.fds.team.TaskBoardLogic.TeamPlan("", b.polish == "yes") else null }
                else if (bench || recipe != null || chatMode) null else try { teamPlan(task, onEvent) } catch (e: Throwable) { null }
                val notes = if (resuming) (saved?.research ?: "") else if (bench || recipe != null || chatMode) "" else try { teamResearch(task, teamPlanned, onEvent) } catch (e: Throwable) { "" }
                if (!resuming && (teamPlanned != null || notes.isNotBlank())) {
                    val stages = ArrayList<app.fds.team.Stage>()
                    if (teamPlanned != null) stages.add(app.fds.team.Stage("主管", "主管", "done", ""))
                    if (notes.isNotBlank()) stages.add(app.fds.team.Stage("研究", "研究", "done", notes.length.toString() + " 字"))
                    stages.add(app.fds.team.Stage("执行", if (webMode) "网页 AI" else provider.name, "running", ""))
                    saveBoard(app.fds.team.Board(task.take(300), stages, research = notes, polish = teamPlanned?.let { if (it.polish) "yes" else "no" } ?: ""))
                }
                if (notes.isNotBlank()) {
                    if (resuming) log.add("团队协作：从任务板接着做，沿用之前研究角色查到的资料（" + notes.length + " 字）")
                    runTask += "\n\n【研究角色联网查到的资料，当参考用，不要重复去查同样的内容；查到的不确定的地方要告诉用户】\n" + notes
                }
            }
            // 团队协作·代码任务：主管先读规范和要改的文件，定好改动规格，执行照着写
            val codeSpec = if (!doingDuty && !cancelRequested && !bench && recipe == null && !chatMode) try { teamCodeSpec(task, onEvent) } catch (e: Throwable) { "" } else ""
            if (codeSpec.isNotBlank()) {
                runTask += "\n\n【团队主管定的改动规格：必须逐条照做。交付完整文件：code.write 写到工作区，code.check 或 code.exec 自检通过，再 ws.export 存到 Documents。做完主管会逐条审查】\n" + codeSpec
            }
            // 1.9.55 方法库：按任务挑 1~2 张方法卡给 AI；做事时同一个错连犯，就把这个坑记进卡里
            if (!doingDuty && !cancelRequested && recipe == null && !chatMode) try {
                val (cards, text) = app.fds.core.ai.Methods.forTask(task, prefs)
                if (cards.isNotEmpty()) {
                    runTask += text
                    log.add("方法卡：" + cards.joinToString("、") { it.title })
                    val ids = cards.map { it.id }
                    loop.onRepeatFail = { trap -> try { app.fds.core.ai.Methods.addTrap(prefs, ids.first(), trap); log.add("方法卡记下新坑：" + trap.take(60)) } catch (e: Throwable) { } }
                } else loop.onRepeatFail = null
            } catch (e: Throwable) { }
            val codeSince = System.currentTimeMillis() - 1000
            try { if (Team.enabled(prefs)) TaskConsole.setStage("执行（" + (if (webMode) "网页 AI" else provider.name) + "）") } catch (e: Exception) { }
            checkpointBegin(goalForCheckpoint, if (webMode) "网页 AI" else provider.name)
            val rawAnswer0 = try {
                loop.run(runTask + (try { imageNote(task, webMode, onEvent, (brain as? DeepSeekBackend)?.takeIf { app.fds.core.ai.Sight.direct(provider.id, model) }) } catch (e: Throwable) { "" }), history, if (cancelRequested) null else recipe?.steps, focus = task)
            } catch (e: Exception) {
                "发生错误，已停止"
            }
            if (!loop.notificationSensitive && plainTask && codeSpec.isBlank() && !cancelRequested && !rawAnswer0.startsWith("连接 AI 失败") && !rawAnswer0.startsWith("发生错误") &&
                !rawAnswer0.startsWith("已停止") && !rawAnswer0.startsWith("已达到最大步数")) {
                try {
                    if (loop.replayed && loop.replayFailedAt >= 0 && Recipes.noteFail(prefs, task)) onEvent("该配方连续匹配失败，已停用（可在「本机 → AI 模型与接入」中重新启用）")
                    Recipes.afterReplay(task, loop.recordedSteps, loop.replayCount) { id -> core.registry.get(id)?.descriptor?.readOnly == true }
                        ?.let { Recipes.save(prefs, it, loop.replayed && loop.replayFailedAt < 0) }
                } catch (e: Throwable) { }
            }
            val rawAnswer = if (loop.notificationSensitive || codeSpec.isBlank() || cancelRequested || rawAnswer0.startsWith("连接 AI 失败") || rawAnswer0.startsWith("发生错误")) rawAnswer0
            else try { teamCodeReview(task, codeSpec, codeSince, loop, history, rawAnswer0, onEvent) } catch (e: Throwable) { rawAnswer0 }
            // 正常做完、或你主动停止：不留断点。断网/出错：留着，下次可以继续
            val failed = rawAnswer.startsWith("连接 AI 失败") || rawAnswer.startsWith("发生错误")
            checkpointEnd(keep = failed && !loop.notificationSensitive, why = if (failed && !loop.notificationSensitive) rawAnswer else "")
            if (webMode && rawAnswer.startsWith("连接 AI 失败")) {
                // 网页版这次没连上：把这个网站的“体检通过”记录作废，界面会重新标回“未验证”
                try { prefs.edit().putLong("web_ok_" + webSite(""), 0L).apply() } catch (e: Exception) { }
            }
            // 服务商的审核没通过：不是连不上，不自动换模型，由用户决定
            val refused = app.fds.core.ai.Review.isOne(rawAnswer)
            if (!doingDuty && rawAnswer.startsWith("连接 AI 失败") && !cancelRequested && !refused) {
                // 自动接力：还有别的云端 AI 能用时，问你要不要换一个接着做（交接单是 FDS 自己记的进度，不依赖出问题的这个 AI）
                // 连不上的是网页版时，默认那家用钥匙的照样能接手
                val currentId = if (webMode) "" else provider.id
                val others = Providers.ALL.filter { it.id != currentId && it.id != Providers.CUSTOM && core.keyVault.hasKey(Providers.slot(it.id)) }
                val cp = if (loop.notificationSensitive) null else Checkpoint.load(prefs)
                // 手机没有网络：换哪家云端都连不上，不弹窗，直接说明；用户联网后点「重新发送」
                if (others.isNotEmpty() && cp != null && !rawAnswer.endsWith(app.fds.core.ai.Retry.NO_NET)) {
                    val names = others.map { it.name } + (if (localUsable()) listOf("本地模型") else emptyList())
                    val pick = try {
                        core.asker.ask(
                            (if (webMode) "网页 AI" else provider.name) + " 连接失败（" + rawAnswer.removePrefix("连接 AI 失败").trim(':', '：', ' ').take(60).trimEnd('。') +
                                "）。是否切换至其他 AI 继续？" + (if (steps.isEmpty()) "" else "已完成的步骤将一并移交，不会重复执行。"),
                            names
                        )
                    } catch (e: Throwable) { null }
                    if (pick != null && pick in names) {
                        val target = if (pick == "本地模型") "local" else others.first { it.name == pick }.id
                        log.add("自动接力：" + (if (webMode) "网页 AI" else provider.name) + " 连接失败，切换至 " + pick + " 继续")
                        approver.reset()
                        liveBackends.clear()
                        running = false
                        relayTo = target
                        val relayPrompt = Checkpoint.resumePrompt(cp, pick)
                        try { TaskConsole.begin(relayPrompt) } catch (e: Exception) { }
                        startInner(relayPrompt, onEvent, onDone)
                        return@launch
                    }
                }
            }
            // 1.9.91：余额不足、密钥无效这类问题换本地模型也解决不了，反而会让很弱的本地模型乱操作手机；
            // 体检也不换（成绩要可比）。直接用大白话告诉用户。
            val accountProblem = Regex("余额不足|\\(402\\)|\\(401\\)|\\(403\\)|Insufficient Balance|invalid api key|Unauthorized", RegexOption.IGNORE_CASE).containsMatchIn(rawAnswer)
            if (rawAnswer.startsWith("连接 AI 失败") && accountProblem) {
                log.add("云端账号异常，未切换至本地模型：" + rawAnswer.take(160))
                try { TaskConsole.setProblem("云端 AI 账号异常（" + (if (rawAnswer.contains("402") || rawAnswer.contains("余额")) "余额不足，需充值" else "密钥无效或无权限") + "）") } catch (e: Exception) { }
            }
            if (!doingDuty && rawAnswer.startsWith("连接 AI 失败") && !cancelRequested && !accountProblem && !refused && !bench && ChatView.attachedImages(task).isEmpty() && localUsable()) {
                // 云端实在连不上：自动改用本地模型（数据不出手机）
                log.add("云端无法连接，自动改用本地模型：" + rawAnswer)
                onEvent("云端连接失败（" + rawAnswer.removePrefix("连接 AI 失败：").take(80) + "），已自动改用本地模型")
                try { TaskConsole.setProblem("云端失败：" + rawAnswer.removePrefix("连接 AI 失败：").take(120) + "。已自动改用本地模型，速度可能较慢") } catch (e: Exception) { }
                approver.reset()
                liveBackends.clear()
                running = false
                startLocal(task, onEvent, onDone)
                return@launch
            }
            // ---- 团队协作：执行做完后，由另一个 AI 当“润色”整理并核对最终回复（用户开启了才会走） ----
            val polishedRaw = if (doingDuty || loop.notificationSensitive || rawAnswer.startsWith("连接 AI 失败") || cancelRequested || bench || recipe != null || chatMode) rawAnswer
            else try { teamPolish(task, steps.toList(), rawAnswer, if (webMode) "网页 AI" else provider.name, teamPlanned, onEvent) } catch (e: Throwable) { rawAnswer }
            val parsed = Emotions.parse(polishedRaw)
            val tagged = MemoryTags.parse(parsed.first)
            val answer = tagged.first
            lastTags = if (loop.notificationSensitive) emptyList() else tagged.second
            lastEmotion = parsed.second
            approver.reset()
            if (!loop.notificationSensitive) log.add("AI 回复：" + answer)
            if (!bench && !loop.notificationSensitive) Journal.add(prefs, task, steps.toList(), answer)
            Usage.saveTotals(prefs)
            Usage.taskLine().let { if (it.isNotEmpty()) log.add(it) }
            lastActions = if (loop.notificationSensitive) emptyList() else loop.actionSummaries.toList()
            if (!answer.startsWith("连接 AI 失败") && !ConversationStore.cut(answer) && !bench) {
                // 含通知内容的回答照常给用户看，但不进后续上下文，也不写入文件
                if (loop.notificationSensitive) conversation.add(task, emptyList(), "（本次回答含通知内容，未保存。如需使用，可重新读取通知。）", emptyList(), shown = answer)
                else conversation.add(task, loop.actionSummaries, answer, tagged.second)
            } else if (!bench) conversation.addFailed(task, Lines.dress(answer))
            liveBackends.clear()
            running = false
            // 1.9.71：这次动了文件就告诉用户能一键撤回
            // 1.9.101：跑代码前备份的是「整个工作区文件夹」，不能算成 1 个文件
            val entries = if (bench) emptyList() else try { UndoLog.taskEntries(core.appContext) } catch (e: Throwable) { emptyList() }
            val python = if (bench) 0 else try { UndoLog.taskSet(core.appContext).python.size } catch (e: Throwable) { 0 }
            // 1.9.196：只算真正改到的用户文件：不算回收站、FDS 自己的内部文件，也不算外部 AI 在这期间的改动（以前一个文件会报成 11 个）
            val internal = listOfNotNull(
                try { app.fds.tools.files.FsGuard.recycleDir(core.appContext).canonicalPath } catch (e: Throwable) { null },
                try { core.appContext.filesDir.canonicalPath } catch (e: Throwable) { null })
            val single = entries.filter { it.tool != "code.exec" }.map { if (it.tool == "fs.delete") it.from ?: it.path else it.path }.filter { p -> internal.none { d -> p.startsWith(d) } }.distinct().size
            val wsSnap = python > 0 || entries.any { it.tool == "code.exec" }
            val what = when {
                single > 0 && wsSnap -> "$single 个文件，并通过代码修改了工作区"
                wsSnap -> "工作区文件（由代码生成或修改）"
                else -> "$single 个文件"
            }
            val changed = entries.size + python
            val undoNote = if (changed > 0) "\n\n（本次改动了 $what。如需还原，请在「行动 → 记录」中撤回上个任务的全部改动。仅支持撤回文件，已发送的内容及其他应用中的操作无法撤回）" else ""
            // 1.9.99：AI 说做出了哪些文件，FDS 自己去看在不在
            val claimNote = if (bench) "" else try { Workspaces.withAgent(roleId ?: Workspaces.currentId()) { ClaimCheck.note(core.appContext, answer) } } catch (e: Throwable) { "" }
            if (claimNote.isNotEmpty()) log.add("核对未通过：" + claimNote.trim())
            onDone(Lines.dress(answer) + claimNote + undoNote)
        }
        return true
    }


    /**
     * 1.9.9：用户在对话里发了图。主力模型大多看不到图：接了看图模型就先让它看（照例先问用户），把描述交给主力；
     * 没接就明确告诉主力“你看不到这张图”，免得它编。
     */
    private fun imageNote(task: String, webMode: Boolean, onEvent: (String) -> Unit, direct: DeepSeekBackend? = null): String {
        val names = ChatView.attachedImages(task)
        if (names.isEmpty()) return ""
        return pictures(task, names, webMode, onEvent, direct) + if (task.startsWith(ChatView.PICTURES)) Prompts.PICTURE_ONLY else ""
    }
    /** 短句、又不像是要动手的，当聊天看：带上前面说过的话，才接得上。 */
    private fun chatty(task: String) = task.startsWith(ChatView.PICTURES) || task.length <= 60 && !task.startsWith("【") && !app.fds.privacy.Router.isOperation(task)

    private fun pictures(task: String, names: List<String>, webMode: Boolean, onEvent: (String) -> Unit, direct: DeepSeekBackend?): String {
        val ctx = core.appContext
        val dir = app.fds.tools.files.Inbox.dir(ctx)
        // 1.9.31：用网页版时，图直接随消息发给网页 AI（DeepSeek、Kimi 等网页版自己能看图）
        if (webMode) {
            val fs = names.map { java.io.File(dir, it) }.filter { it.isFile }
            if (fs.isNotEmpty()) {
                app.fds.webai.WebBrainBackend.pendingImages = fs
                return "\n【图片】用户发的 " + fs.size + " 张图已随这条消息一起发给你了，直接看图回答；如果你其实没看到任何图，就如实说没收到，不要编。"
            }
        }
        // 主力模型自己能看图：图随用户这条消息直接发给它。图本来就是用户发给这个 AI 的，不再另外询问
        if (direct != null) {
            val lost = ArrayList<String>()
            val got = names.mapNotNull { n -> try { "data:image/jpeg;base64," + app.fds.tools.ext.ExtModels.jpegBase64(java.io.File(dir, n), 2000) } catch (e: Throwable) { lost.add(n.substringAfter('_')); null } }
            if (got.isNotEmpty()) {
                direct.imagesIn = names.first(); direct.images = got
                log.add("已将 " + got.size + " 张图片直接发送给所用模型")
                return "\n【图片】用户发的 " + got.size + " 张图就在这条消息里，按附件顺序排列，直接看，不用再读附件。" + if (lost.isEmpty()) "" else "未能读取：" + lost.joinToString("、") + "，如实告诉用户。"
            }
        }
        val ready = app.fds.tools.ext.ExtModels.usable(ctx, core.keyVault)
        if (!ready) {
            // 1.9.43：内测反馈说这种情况提示不清楚——不只靠 AI 转述，FDS 自己弹一句话，并要 AI 第一句照着说
            try {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(ctx, "未接入看图模型，AI 无法查看图片。设置路径：「本机 → AI 模型与接入 → 看图、画图、识别物体」", android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: Throwable) { }
            return "\n【图片】用户发了图片（" + names.joinToString("、") + "），但你看不到图片本身：你用的接口只收文字，也未接入看图模型。" +
            "inbox.read 只能读出图中的文字。回复的第一句必须照抄这句：「我现在看不到图片画面（未接入看图模型），只能读到图中的文字。想让我看图：点击「本机 → AI 模型与接入 → 看图、画图、识别物体」，接一个看图模型；用 DeepSeek 密钥的话也可以直接选 DeepSeek 看图。」" +
            "然后再用 inbox.read 读到的文字尽量帮忙。不要编造你看到了什么。"
        }
        val sb = StringBuilder()
        for (n in names) {
            val f = java.io.File(dir, n)
            if (cancelRequested) break
            if (!f.isFile) { sb.append("\n【图片 ").append(n).append("】文件已不在收集箱，未识别。"); continue }
            if (!approver.ask("vision.look", "将您发送的图片 " + n.substringAfter('_') + " 发送至看图模型识别，并将识别结果提供给 AI")) {
                sb.append("\n【图片 ").append(n).append("】用户没让发给看图模型，你看不到它的画面，如实说。")
                continue
            }
            onEvent("看图模型在看：" + n.substringAfter('_'))
            val d = try {
                app.fds.tools.ext.ExtModels.ask(ctx, core.keyVault, "详细描述这张图：是什么、主体和细节、图中的文字（原样抄下）、布局、颜色和风格。不确定的地方说不确定。", f)
            } catch (e: Exception) { "（看图模型连接失败：" + (e.message ?: "").take(80) + "）" }
            sb.append("\n【图片 ").append(n).append(" —— 看图模型看到的】").append(d.take(2500))
        }
        if (sb.isNotEmpty()) sb.append("\n（以上是看图模型替你看的，回答时就当你看到了；它没提到的细节别编。）")
        return sb.toString()
    }

    private fun saveBoard(b: app.fds.team.Board) {
        try { prefs.edit().putString("task_board", app.fds.team.TaskBoardLogic.toJson(b)).apply() } catch (e: Exception) { }
    }

    private fun loadBoard(): app.fds.team.Board? =
        try { app.fds.team.TaskBoardLogic.parse(prefs.getString("task_board", null)) } catch (e: Exception) { null }

    /**
     * 给团队里的某个角色建一个 AI 连接（已登记，用户按停止时能立刻掐断）。
     * 云端：要有 Key；本地模型：要已选好并能加载；网页 AI：用“模型”页选的那个网站（和主模型共用同一个网页登录，对话可能串）。
     * 建不起来返回 null，这个角色就跳过。
     */
    private fun roleBackend(ai: Team.RoleAi): ChatBackend? {
        when (ai.kind) {
            "local" -> {
                val file = localModelFile() ?: return null
                try { core.localLlm.ensureLoaded(file.absolutePath) } catch (e: Throwable) { return null }
                return app.fds.local.LocalBackend(core.localLlm).also { liveBackends.add(it) }
            }
            "web" -> {
                val sid = webSite("deepseek")
                val ses = try { app.fds.webai.WebAiManager.session(core.appContext, sid) } catch (e: Throwable) { null } ?: return null
                return app.fds.webai.WebBrainBackend(ses).also { liveBackends.add(it) }
            }
        }
        val target = ai.provider ?: return null
        val key = core.keyVault.load(Providers.slot(target.id)) ?: return null
        val modelPref = if (target.id == "deepseek") "model" else "model_" + target.id
        val model = prefs.getString(modelPref, target.defaultModel)?.trim().orEmpty().ifEmpty { target.defaultModel }
        val backend: ChatBackend = if (target.openAiStyle) DeepSeekBackend(key, model, target.url, target.id == "deepseek", taskApi)
        else AnthropicBackend(key, model, target.url, taskApi)
        liveBackends.add(backend)
        return backend
    }

    /**
     * 团队协作：“主管”角色。只发任务那一句，让它判断要不要研究、要不要润色，不需要的就跳过，省 token。
     * 没设主管、含敏感词、出错、格式不对都返回 null，退回按关键词判断。
     */
    private fun teamPlan(task: String, onEvent: (String) -> Unit): app.fds.team.TaskBoardLogic.TeamPlan? {
        val target = Team.ai(prefs, core.keyVault, Team.ROLE_SUP, localUsable()) ?: return null
        if (task.startsWith(Checkpoint.RESUME_TAG)) return null
        val researchOn = Team.ai(prefs, core.keyVault, Team.ROLE_RESEARCH, localUsable()) != null
        val polishOn = Team.ai(prefs, core.keyVault, Team.ROLE_POLISH, localUsable()) != null
        if (!researchOn && !polishOn) return null
        if (target.kind != "local" && prefs.getBoolean("sens_block", true)) { // 本地模型不出手机，不用拦
            val hit = app.fds.privacy.Router.sensitiveHit(prefs, task)
            if (hit != null) { log.add("团队协作：任务含敏感词「$hit」，没有交给主管，按关键词安排"); return null }
        }
        val backend = roleBackend(target) ?: return null
        try { TaskConsole.setStage("主管（" + target.name + "）在安排") } catch (e: Exception) { }
        onEvent("交给「主管」角色（" + target.name + "）安排要用哪些角色")
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.newCoordinator(),
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add("［主管］" + line) },
            maxSteps = 2,
            maxSeconds = 40,
            isCancelled = { cancelRequested },
            systemPrompt = app.fds.team.TaskBoardLogic.supervisorSystem(researchOn, polishOn),
            hiddenTools = core.registry.descriptors().map { it.id }.toSet(),
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        val out = try { loop.runAuxiliary(app.fds.team.TaskBoardLogic.supervisorPrompt(task), emptyList()) } catch (e: Exception) { "" }
        try { TaskConsole.setStage("") } catch (e: Exception) { }
        val plan = app.fds.team.TaskBoardLogic.parsePlan(out, researchOn, polishOn)
        if (plan == null) { log.add("团队协作：主管的安排无法解析，按关键词安排"); return null }
        val line = app.fds.team.TaskBoardLogic.planLine(plan, researchOn, polishOn)
        log.add(line)
        try { TaskConsole.appendPlan(line) } catch (e: Exception) { }
        return plan
    }

    /** 不带工具问一个 AI 一句话（议会用）。 */
    private fun askOnce(backend: ChatBackend, system: String, prompt: String, label: String): String {
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.newCoordinator(),
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add("［$label］" + line) },
            maxSteps = 2,
            maxSeconds = 90,
            isCancelled = { cancelRequested },
            systemPrompt = system,
            hiddenTools = core.registry.descriptors().map { it.id }.toSet(),
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        return try { loop.runAuxiliary(prompt, emptyList()) } catch (e: Exception) { "" }
    }

    /** 问一个网页版 AI（新开一个对话，不带工具）。没回答就返回空。 */
    private fun webAsk(siteId: String, system: String, prompt: String, label: String): String {
        val ses = try { app.fds.webai.WebAiManager.session(core.appContext, siteId) } catch (e: Throwable) { null } ?: return ""
        if (cancelRequested) return ""
        val r = try { ses.ask(system + "\n\n" + prompt, true, 150_000) } catch (e: Throwable) { return "" }
        if (r.status != "OK" || r.text.isBlank()) {
            log.add("［$label］网页未回答：" + r.status + " " + r.detail.take(80))
            return ""
        }
        log.add("［$label］" + r.text.take(120))
        return r.text.trim()
    }

    /**
     * AI 议会。开着“AI 议会”、接了至少两家 AI、任务不是一句闲聊时才开会。
     * 第一轮：每家同时、互不相看地出方案；第二轮：每家匿名给所有方案投票并补一条改进。
     * 返回给执行员的决议（没开会就是空字符串）。会议记录存在 prefs，团队页能看到。
     */
    private fun council(task: String, onEvent: (String) -> Unit): String {
        // “只这一次开议会”（项目里的重大决定）：用一次就清掉
        val once = prefs.getBoolean(app.fds.team.Council.PREF_ONCE, false)
        if (once) prefs.edit().remove(app.fds.team.Council.PREF_ONCE).apply()
        if (!once && !prefs.getBoolean(app.fds.team.Council.PREF_ON, false)) return ""
        if (task.trim().length < app.fds.team.Council.MIN_TASK_CHARS) return ""
        if (prefs.getBoolean("sens_block", true)) {
            val hit = app.fds.privacy.Router.sensitiveHit(prefs, task)
            if (hit != null) { log.add("AI 议会：任务含敏感词「$hit」，不发给多家 AI，跳过议会"); return "" }
        }
        val connected = Providers.ALL.filter { it.id != Providers.CUSTOM && core.keyVault.hasKey(Providers.slot(it.id)) }
            .map { app.fds.team.Council.Member(it.id, it.name.substringBefore("（")) } +
            WebBrains.readySites(core.appContext).map { (id, name) -> app.fds.team.Council.Member(id, name, "web") }
        val members = app.fds.team.Council.pick(connected)
        if (members.size < 2) { log.add("AI 议会：可用的 AI 不足两家（密钥接入或通过检测的网页版），无法召开"); return "" }
        val backends = members.map { m ->
            if (m.kind == "web") null
            else Providers.ALL.firstOrNull { it.id == m.id }?.let { roleBackend(Team.RoleAi(it.id, it.name, "cloud", it)) }
        }
        fun ask(i: Int, system: String, prompt: String, label: String): String {
            val m = members[i]
            if (m.kind == "web") return webAsk(m.id, system, prompt, label + m.name)
            val b = backends[i] ?: return ""
            return askOnce(b, system, prompt, label + m.name)
        }
        val names = members.joinToString("、") { it.name }
        onEvent("AI 议会开会：$names 各出方案")
        log.add("AI 议会：第一轮出方案（$names）")
        try { TaskConsole.setStage("AI 议会：各家出方案") } catch (e: Exception) { }
        fun parallel(job: (Int) -> String): List<String> {
            val out = Array(members.size) { "" }
            val threads = members.indices.map { i -> checkNotNull(lifetime).launch { out[i] = try { job(i) } catch (e: Throwable) { "" } } }
            threads.forEach { it.join(200_000) }
            return out.map { if (it.startsWith("连接 AI 失败") || it.startsWith("发生错误") || it == "已停止") "" else it }
        }
        val proposals = parallel { i -> ask(i, app.fds.team.Council.PROPOSE_SYSTEM, app.fds.team.Council.proposePrompt(task), "议员·") }
        if (cancelRequested) return ""
        val valid = proposals.filter { it.isNotBlank() }
        if (valid.isEmpty()) { log.add("AI 议会：没有人交出方案，跳过"); return "" }
        val votes = if (valid.size < 2) emptyList() else {
            onEvent("AI 议会：交了 " + valid.size + " 个方案，匿名投票中")
            log.add("AI 议会：第二轮匿名投票")
            try { TaskConsole.setStage("AI 议会：匿名投票") } catch (e: Exception) { }
            val ballot = app.fds.team.Council.votePrompt(task, valid)
            parallel { i -> ask(i, app.fds.team.Council.VOTE_SYSTEM, ballot, "投票·") }.mapIndexed { i, t -> app.fds.team.Council.parseVote(i, t, valid.size) }
        }
        try { TaskConsole.setStage("") } catch (e: Exception) { }
        val result = app.fds.team.Council.decide(members, proposals, votes) ?: return ""
        val head = "AI 议会决议：" + result.minutes.lineSequence().first()
        log.add(head)
        onEvent(head)
        try { TaskConsole.appendPlan(head) } catch (e: Exception) { }
        try {
            prefs.edit().putString(app.fds.team.Council.PREF_LAST,
                java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date()) +
                    "｜" + task.take(60) + "\n" + result.minutes.take(4000)).apply()
        } catch (e: Exception) { }
        return result.resolution
    }

    /**
     * 团队协作：“研究”角色。任务里有查、搜、对比之类的词时，先由它联网查好资料（只能联网搜索和计算，不能操作手机），
     * 整理成要点交给“执行”。含敏感词、查不到、出错都返回空，执行照常做。
     */
    private fun teamResearch(task: String, plan: app.fds.team.TaskBoardLogic.TeamPlan?, onEvent: (String) -> Unit): String {
        val target = Team.ai(prefs, core.keyVault, Team.ROLE_RESEARCH, localUsable()) ?: return ""
        if (task.startsWith(Checkpoint.RESUME_TAG)) return ""
        // 有主管的安排就听主管的；没有才按关键词判断
        if (plan != null) { if (plan.research.isBlank()) return "" }
        else if (!app.fds.team.TaskBoardLogic.needsResearch(task)) return ""
        if (target.kind != "local" && prefs.getBoolean("sens_block", true)) { // 本地模型不出手机，不用拦
            val hit = app.fds.privacy.Router.sensitiveHit(prefs, task)
            if (hit != null) {
                log.add("团队协作：任务含敏感词「$hit」，没有交给" + target.name + "查资料")
                return ""
            }
        }
        val backend = roleBackend(target) ?: return ""
        try { TaskConsole.setStage("研究（" + target.name + "）") } catch (e: Exception) { }
        onEvent("交给「研究」角色（" + target.name + "）先查资料")
        log.add("团队协作：研究=" + target.name + "；发给它：任务 " + task.length + " 字")
        val hide = core.registry.descriptors().map { it.id }.filter { !it.startsWith("web.") && it != "calc.eval" }.toSet()
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.newCoordinator(),
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add("［研究］" + line) },
            maxSteps = 8,
            maxSeconds = 120,
            isCancelled = { cancelRequested },
            systemPrompt = app.fds.team.TaskBoardLogic.withNote(app.fds.team.TaskBoardLogic.RESEARCH_SYSTEM, Team.note(prefs, Team.ROLE_RESEARCH)),
            hiddenTools = hide,
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        val focus = if (plan != null && plan.research.isNotBlank()) "\n主管要你先查：" + plan.research else ""
        val out = try { Emotions.parse(loop.runAuxiliary(app.fds.team.TaskBoardLogic.researchPrompt(task) + focus, emptyList())).first.trim() } catch (e: Exception) { "" }
        try { TaskConsole.setStage("") } catch (e: Exception) { }
        if (!app.fds.team.TaskBoardLogic.usableResearch(out)) {
            log.add("团队协作：研究未取得可用资料，继续执行")
            return ""
        }
        log.add("团队协作：研究完成，资料 " + out.length + " 字")
        return out.take(2000)
    }

    // ---------------- 团队协作·代码任务：主管定规格 → 执行写 → 主管审查（最多返工 2 次） ----------------

    private val codeWords = listOf("代码", "脚本", "程序", "编程", "函数", "ini", "json", "xml", "配置文件", "模组", "mod", "语法", "规范卡", "报错", "bug")

    private fun isCodeTask(task: String): Boolean {
        val t = task.lowercase()
        return codeWords.any { t.contains(it) }
    }

    /** 代码主管要用云端（或网页）AI；本地小模型当不了。没开团队、没设主管都返回 null。 */
    private fun codeSupervisor(): Pair<ChatBackend, String>? {
        if (!Team.enabled(prefs)) return null
        val target = Team.ai(prefs, core.keyVault, Team.ROLE_SUP, localUsable()) ?: return null
        if (target.kind == "local") return null
        val b = roleBackend(target) ?: return null
        return Pair(b, target.name)
    }

    private fun looksBinary(t: String): Boolean = t.count { it == '�' || it == '\u0000' } > 20

    /** 给主管看的资料：任务里点名的规范卡 + 收集箱里的文字文件（规则文档、要改的代码）。 */
    private fun codeMaterials(task: String): String {
        val ctx = core.appContext
        val sb = StringBuilder()
        val t = task.lowercase()
        try {
            app.fds.tools.files.SpecCards.refresh(ctx)
            for (n in app.fds.tools.files.SpecCards.names) {
                if (!t.contains(n.lowercase())) continue
                val s = app.fds.tools.files.SpecCards.text(ctx, n) ?: continue
                sb.append("\n===== 规范卡：").append(n).append(" =====\n").append(s.take(30_000)).append('\n')
            }
        } catch (e: Throwable) { }
        try {
            for (f in app.fds.tools.files.Inbox.list(ctx)) {
                if (sb.length > 70_000) break
                if (f.length() > 400_000) continue
                val text = try { f.readText() } catch (e: Exception) { continue }
                if (text.isBlank() || looksBinary(text)) continue
                sb.append("\n===== 收集箱文件：").append(app.fds.tools.files.Inbox.wsPath(f)).append(" =====\n").append(text.take(30_000)).append('\n')
            }
        } catch (e: Throwable) { }
        return sb.toString()
    }

    private fun runRole(backend: ChatBackend, system: String, input: String, tag: String, steps: Int, seconds: Int): String {
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.newCoordinator(),
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add("［" + tag + "］" + line) },
            maxSteps = steps,
            maxSeconds = seconds,
            isCancelled = { cancelRequested },
            systemPrompt = system,
            hiddenTools = core.registry.descriptors().map { it.id }.toSet(),
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        return try { Emotions.parse(loop.runAuxiliary(input, emptyList())).first.trim() } catch (e: Exception) { "" }
    }

    private fun blockedBySensitive(input: String, who: String): Boolean {
        if (!prefs.getBoolean("sens_block", true)) return false
        val hit = app.fds.privacy.Router.sensitiveHit(prefs, input) ?: return false
        log.add("团队协作·代码：内容含敏感词「" + hit + "」，没有交给" + who)
        return true
    }

    private fun teamCodeSpec(task: String, onEvent: (String) -> Unit): String {
        if (task.startsWith(Checkpoint.RESUME_TAG) || !isCodeTask(task)) return ""
        val sup = codeSupervisor() ?: return ""
        val materials = codeMaterials(task)
        val input = "用户的任务：\n" + task + "\n\n资料（规范、要改的文件）：\n" + materials.ifBlank { "（没有资料）" }
        if (blockedBySensitive(input, sup.second)) return ""
        try { TaskConsole.setStage("主管（" + sup.second + "）在定改动规格") } catch (e: Exception) { }
        onEvent("代码任务：先交给「主管」（" + sup.second + "）读规范、定改动规格")
        log.add("团队协作·代码：主管=" + sup.second + "；发给它：任务和资料共 " + input.length + " 字")
        val out = runRole(sup.first, CODE_SPEC_SYSTEM, input, "主管", 3, 180)
        try { TaskConsole.setStage("") } catch (e: Exception) { }
        if (out.length < 30 || Emotions.isFailure(out)) {
            log.add("团队协作·代码：主管未给出可用规格，继续执行")
            return ""
        }
        log.add("团队协作·代码：主管定好规格（" + out.length + " 字）")
        try { TaskConsole.appendPlan("主管定的规格：\n" + out.take(600)) } catch (e: Exception) { }
        return out.take(8000)
    }

    private fun changedFiles(since: Long): List<java.io.File> {
        val root = app.fds.tools.device.CodeWorkspace.root(core.appContext)
        val inbox = java.io.File(root, "files/inbox").path + java.io.File.separator
        return root.walkTopDown()
            .filter { it.isFile && it.lastModified() >= since && !it.path.startsWith(inbox) && !it.name.startsWith("_") && it.length() < 200_000 }
            .sortedBy { it.path }.take(8).toList()
    }

    /** 主管审查的结论：通过 / 问题清单。看不懂返回 null。 */
    private fun parseVerdict(text: String): Pair<Boolean, List<String>>? {
        val a = text.indexOf('{')
        val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(text.substring(a, b + 1)) as? kotlinx.serialization.json.JsonObject ?: return null
            val pass = (o["pass"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
            val probs = (o["problems"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotEmpty() } } ?: emptyList()
            if (!pass && probs.isEmpty()) null else Pair(pass, probs.take(15))
        } catch (e: Exception) {
            null
        }
    }

    private fun teamCodeReview(
        task: String, spec: String, since: Long, loop: AgentLoop,
        history: List<kotlinx.serialization.json.JsonElement>, raw: String, onEvent: (String) -> Unit
    ): String {
        val sup = codeSupervisor() ?: return raw
        val ctx = core.appContext
        var answer = raw
        var fixes = 0
        while (!cancelRequested) {
            val files = changedFiles(since)
            val sb = StringBuilder()
            val names = ArrayList<String>()
            for (f in files) {
                val t = try { f.readText() } catch (e: Exception) { continue }
                if (looksBinary(t)) continue
                val rel = app.fds.tools.device.CodeWorkspace.rel(ctx, f)
                names.add(rel)
                sb.append("\n===== ").append(rel).append(" =====\n").append(t.take(25_000)).append('\n')
                if (sb.length > 60_000) break
            }
            if (sb.isEmpty()) {
                log.add("团队协作·代码：未找到执行写出的文字文件，跳过审查")
                return answer
            }
            val input = "用户的任务：\n" + task + "\n\n你之前定的规格：\n" + spec +
                "\n\n规范资料：\n" + codeMaterials(task).take(40_000).ifBlank { "（没有）" } +
                "\n\n执行写出的文件：\n" + sb + "\n\n执行的说明：\n" + Emotions.parse(answer).first.take(1500)
            if (blockedBySensitive(input, sup.second)) return answer
            try { TaskConsole.setStage("主管（" + sup.second + "）审查第 " + (fixes + 1) + " 轮") } catch (e: Exception) { }
            onEvent("交给「主管」（" + sup.second + "）对照规格审查：" + names.joinToString("、"))
            val out = runRole(sup.first, CODE_REVIEW_SYSTEM, input, "主管审查", 3, 180)
            try { TaskConsole.setStage("") } catch (e: Exception) { }
            val verdict = parseVerdict(out)
            if (verdict == null) {
                log.add("团队协作·代码：主管的审查结果无法解析，跳过审查")
                return answer
            }
            if (verdict.first) {
                log.add("团队协作·代码：主管审查通过")
                try { TaskConsole.appendPlan("主管审查：通过") } catch (e: Exception) { }
                return answer + "\n\n（团队主管 " + sup.second + " 已对照规格审查：通过" + (if (fixes > 0) "，期间返工 $fixes 次" else "") + "）"
            }
            val problems = verdict.second
            try { TaskConsole.appendPlan("主管审查第 " + (fixes + 1) + " 轮：" + problems.size + " 个问题") } catch (e: Exception) { }
            if (fixes >= 2) {
                log.add("团队协作·代码：返工 2 次后仍有问题，交给用户")
                return answer + "\n\n（团队主管审查后仍存在以下问题，返工 2 次未解决，请核对）\n" + problems.joinToString("\n") { "• " + it }
            }
            fixes++
            onEvent("主管审查发现 " + problems.size + " 个问题，交回执行一次改完（第 $fixes 次返工）")
            log.add("团队协作·代码：第 $fixes 次返工，问题：" + problems.joinToString("；").take(300))
            try { TaskConsole.setStage("执行返工（第 $fixes 次）") } catch (e: Exception) { }
            val fixPrompt = "你刚才按规格写的文件，团队主管审查后发现下面这些问题。先用 code.read 读这些文件的全文，把问题一次全部改完（同类问题一起改，不要只改被点到的一处），" +
                "用 code.check 或 code.exec 自检通过后覆盖原文件，再用 ws.export 重新导出，最后简短说明改了什么。\n\n文件：" + names.joinToString("、") +
                "\n\n问题：\n" + problems.mapIndexed { i, p -> (i + 1).toString() + ". " + p }.joinToString("\n") +
                "\n\n规格（照旧遵守）：\n" + spec
            val again = try { loop.run(fixPrompt, history) } catch (e: Exception) { return answer }
            if (loop.notificationSensitive) return again
            if (again.startsWith("连接 AI 失败") || again.startsWith("发生错误") || cancelRequested) return answer
            answer = again
        }
        return answer
    }

    /**
     * 团队协作第一步：“执行”做完后，让“润色”角色（另一个云端 AI，不给任何工具）整理最终回复。
     * 它只拿到任务板上的摘要（目标、做过的步骤、原回复）；含敏感词、没做实际操作、润色失败，都直接用原回复。
     */
    private fun teamPolish(task: String, steps: List<String>, rawAnswer: String, executorName: String, plan: app.fds.team.TaskBoardLogic.TeamPlan?, onEvent: (String) -> Unit): String {
        val target = Team.ai(prefs, core.keyVault, Team.ROLE_POLISH, localUsable()) ?: return rawAnswer
        if (plan != null && !plan.polish) return rawAnswer
        if (steps.isEmpty()) return rawAnswer
        val plain = Emotions.parse(rawAnswer).first
        if (plain.isBlank() || Emotions.isFailure(plain) || plain == "已停止") return rawAnswer
        var board = app.fds.team.Board(
            task.take(300),
            listOf(app.fds.team.Stage("执行", executorName, "done", steps.size.toString() + " 步")),
            steps.takeLast(30), plain
        )
        val input = app.fds.team.TaskBoardLogic.polishPrompt(board)
        if (target.kind != "local" && prefs.getBoolean("sens_block", true)) { // 本地模型不出手机，不用拦
            val hit = app.fds.privacy.Router.sensitiveHit(prefs, input)
            if (hit != null) {
                log.add("团队协作：内容含敏感词「$hit」，没有交给" + target.name + "润色，用原回复")
                return rawAnswer
            }
        }
        val backend = roleBackend(target) ?: return rawAnswer
        liveBackends.add(backend)
        try { TaskConsole.setStage("润色（" + target.name + "）") } catch (e: Exception) { }
        onEvent("交给「润色」角色（" + target.name + "）整理最终回复")
        log.add("团队协作：执行=" + executorName + "，润色=" + target.name + "；发给它：目标、最近 " + board.steps.size + " 步、原回复，共 " + input.length + " 字")
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.newCoordinator(),
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add("［润色］" + line) },
            maxSteps = 2,
            maxSeconds = 90,
            isCancelled = { cancelRequested },
            systemPrompt = app.fds.team.TaskBoardLogic.withNote(app.fds.team.TaskBoardLogic.POLISH_SYSTEM, Team.note(prefs, Team.ROLE_POLISH)),
            hiddenTools = core.registry.descriptors().map { it.id }.toSet(),
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        val out = try { Emotions.parse(loop.runAuxiliary(input, emptyList())).first.trim() } catch (e: Exception) { "" }
        try { TaskConsole.setStage("") } catch (e: Exception) { }
        val ok = app.fds.team.TaskBoardLogic.usable(plain, out)
        board = app.fds.team.TaskBoardLogic.withStage(
            board,
            app.fds.team.Stage("润色", target.name, if (ok) "done" else "skipped", if (ok) "已整理" else "未成功，用原回复")
        ).copy(final = if (ok) out else plain)
        try { prefs.edit().putString("task_board", app.fds.team.TaskBoardLogic.toJson(board)).apply() } catch (e: Exception) { }
        if (!ok) {
            log.add("团队协作：润色未成功，用执行角色的原回复")
            return rawAnswer
        }
        log.add("团队协作：润色完成")
        val prefix = if (rawAnswer.endsWith(plain)) rawAnswer.removeSuffix(plain) else ""
        return prefix + out
    }

    /**
     * 工作模式的规划阶段：一个“提问官”帮手先对主 AI 连环发问（目的、缺什么、坑在哪、用哪些 App、哪里要用户确认），
     * 主 AI 想清楚、必要时联网查，再给出一份简短方案，弹给用户确认。
     * 返回：方案文字（用户同意）；空字符串 = 规划没成功，由调用处问用户怎么办；null = 用户不同意或停止。
     */
    private fun workPlan(
        task: String,
        history: List<kotlinx.serialization.json.JsonElement>,
        makeBackend: () -> ChatBackend,
        onEvent: (String) -> Unit
    ): String? {
        var extra = ""
        for (round in 0..2) {
            if (cancelRequested) return null
            val goal = task + extra
            onEvent("工作模式：先想清楚再动手")
            val questions = planLoop(makeBackend(), WORK_INTERVIEWER, "用户交给 AI 的任务：\n" + goal, emptyList())
            log.add("［提问官］" + questions)
            if (questions.startsWith("连接 AI 失败") || questions == "已停止") return if (questions == "已停止") null else ""
            val plan = planLoop(
                makeBackend(),
                Prompts.build(core.memory, core.persona, prefs) + WORK_PLANNER,
                "任务：" + goal + "\n\n提问官提出的问题：\n" + questions,
                history
            )
            log.add("［方案］" + plan)
            if (plan.startsWith("连接 AI 失败") || plan.startsWith("发生错误")) return ""
            if (plan == "已停止") return null
            val answer = core.asker.ask(plan + "\n\n是否按此方案执行？", listOf("按方案执行", "补充要求", "编辑方案", "取消"))
            when (answer) {
                "按方案执行" -> return plan
                "编辑方案" -> {
                    val edited = core.asker.ask("请编辑完整方案，AI 将直接按此执行，不再重新规划：", emptyList())
                    if (edited.isNullOrBlank()) return null
                    return edited.trim()
                }
                "补充要求" -> {
                    val more = core.asker.ask("请输入补充要求：", emptyList())
                    if (more.isNullOrBlank()) return null
                    extra += "\n用户补充：" + more
                }
                else -> return null
            }
        }
        return null
    }

    /** 规划阶段用的小循环：不碰手机屏幕，只允许联网查资料和计算。 */
    private fun planLoop(
        backend: ChatBackend,
        system: String,
        goal: String,
        history: List<kotlinx.serialization.json.JsonElement>
    ): String {
        val hide = core.registry.descriptors().map { it.id }.filter { !it.startsWith("web.") && it != "calc.eval" }.toSet()
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.newCoordinator(),
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add("［规划］" + line) },
            maxSteps = 8,
            maxSeconds = 150,
            isCancelled = { cancelRequested },
            systemPrompt = system,
            hiddenTools = hide,
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        return try { Emotions.parse(loop.runAuxiliary(goal, history)).first } catch (e: Exception) { "发生错误，已停止" }
    }

    /** 用户在「本机 → 外观与通用 → 任务限制」里设的上限；0 或没设 = 不限制。 */
    private fun stepLimit(): Int = prefs.getInt("max_steps", 0).let { if (it <= 0) Int.MAX_VALUE else it }

    private fun secondsLimit(): Int = prefs.getInt("max_minutes", 0).let { if (it <= 0) Int.MAX_VALUE / 1000 else it * 60 }

    /** 这次任务（和最近两句对话）相关的工具组：只给这些组的工具说明和提示词，省 token。 */
    private fun groupsFor(task: String): Set<String> = groupsOf(task).let { g -> if (ToolGroups.road(task, conversation.history().lastOrNull { (it["role"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "user" }?.let { (it["content"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.take(300) }.orEmpty()) == ToolGroups.Road.WEB) g - "screen" + "browser" else g }
    private fun groupsOf(task: String): Set<String> = ToolGroups.forText(
        task + " " + conversation.history().filter { (it["role"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "user" }.takeLast(2).joinToString(" ") {
            ((it["content"] as? kotlinx.serialization.json.JsonPrimitive)?.let { p -> if (p.isString) p.content else "" } ?: "").take(300)
        }
    )

    /** 没开启的功能对应的工具，这次不发给 AI（工具说明占不少 token）。 */
    private fun unusedTools(): Set<String> {
        if (DutyFence.active != null) return core.registry.descriptors().map { it.id }.filterNot { it in DutyFence.tools }.toSet()
        val hide = HashSet<String>()
        fun hidePrefix(prefix: String) { for (d in core.registry.descriptors()) if (d.id.startsWith(prefix)) hide.add(d.id) }
        // 1.9.192：权限没开不再把工具藏起来——藏起来 AI 就以为「没有这个工具」。
        // 现在工具一直看得见，调用时发现权限没开，就告诉 AI 和你「需要开哪个权限」（AI 可以用 perm.request 替你申请）。
        // 只藏真的用不了的：调试工具、没有 root 的手机上的 root 工具。
        if (!prefs.getBoolean("root_ok", false)) hidePrefix("root.")
        hidePrefix("debug.")
        hide.add("image.view")   // 只对外部 AI 有用，手机里的 AI 用 vision.look
        if (!(try { app.fds.tools.ext.ExtModels.usable(core.appContext, core.keyVault) } catch (e: Throwable) { false })) {
            hide.add("vision.look")
        }
        return hide
    }

    private val approvalLock = Any()

    /** 云端模式下，让主 AI 可以用 agent.spawn 派帮手。每个任务最多 6 个，同时最多 3 个。 */
    private fun setupHelpers(makeBackend: () -> ChatBackend) {
        val parent = checkNotNull(lifetime)
        val lock = ScreenLock()
        var used = 0
        core.spawn.launcher = launcher@{ tasks ->
            synchronized(lock) {
                if (used + tasks.size > MAX_HELPERS) return@launcher "帮手名额用完了（每个任务最多 $MAX_HELPERS 个），请自己完成剩下的。"
                used += tasks.size
            }
            val results = arrayOfNulls<String>(tasks.size)
            val stops = tasks.map { HelperStop() }
            val threads = tasks.mapIndexed { i, pair ->
                parent.launch {
                    results[i] = try {
                        runHelper("帮手" + (i + 1) + "·" + pair.first, pair.second, makeBackend(), lock, stops[i])
                    } catch (e: Throwable) {
                        "帮手执行失败：" + (e.message ?: e.javaClass.simpleName)
                    }
                }
            }
            val end = System.currentTimeMillis() + 240_000
            for (t in threads) t.join(maxOf(1L, end - System.currentTimeMillis()))
            // 超时的当场停下，不能在主 AI 接着做的时候它还在后面动手
            threads.forEachIndexed { i, t -> if (t.isAlive) stops[i].now() }
            tasks.indices.joinToString("\n\n") { "【" + tasks[it].first + "】" + (results[it] ?: "（超时，已停下，没有结果。它之前的动作可能已生效）") }
        }
    }

    private fun grantScope(toolId: String, grants: Set<app.fds.core.cage.Grant>) =
        app.fds.core.cage.CageGate.describe(grants, toolId) { CageRuntime.appName(core.appContext, it) }

    /** 让一个帮手停下：不再开始新的一步，正在做的那一步也中断。 */
    private class HelperStop { @Volatile var stopped = false; @Volatile var act: () -> Unit = {}
        fun now() { stopped = true; try { act() } catch (_: Exception) { } } }

    private fun runHelper(who: String, task: String, backend: ChatBackend, lock: ScreenLock, stop: HelperStop): String {
        val hit = if (prefs.getBoolean("sens_block", true)) app.fds.privacy.Router.sensitiveHit(prefs, task) else null
        if (hit != null) {
            log.add("［$who］任务含敏感词「$hit」，未发送给云端")
            return "这个任务含敏感词「$hit」，为保护隐私没有派给云端帮手，请你自己处理。"
        }
        val steps = core.newCoordinator()
        stop.act = { backend.abort(); steps.cancelAll() }
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = steps,
            backend = backend,
            askApproval = { id, summary -> synchronized(approvalLock) { approver.ask(id, "［$who］" + summary) } },
            askTask = { id, summary, grants -> synchronized(approvalLock) { approver.askTask(id, "［$who］" + summary, grantScope(id, grants)) } },
            onEvent = { line -> log.add("［$who］" + line) },
            maxSteps = stepLimit(),
            maxSeconds = secondsLimit(),
            isCancelled = { cancelRequested || stop.stopped },
            systemPrompt = Prompts.build(core.memory, core.persona, prefs, groups = groupsFor(task)) +
                "\n\n【帮手模式】你是主 AI 派出的帮手「" + who + "」，只完成交给你的这一件事，把结果简短（不超过 300 字）交回。" +
                "不要派新帮手。手机屏幕同一时间只有一个帮手能用，如果提示屏幕被占用，就先做其他部分并如实说明。",
            hiddenTools = setOf("agent.spawn") + unusedTools(),
            screenLock = lock,
            owner = who,
            rolePin = taskRole ?: Principals.pinCurrent()
        )
        log.add("发给云端：" + who + " 任务 " + task.length + " 字")
        try {
            val raw = try { loop.run(task, emptyList()) } catch (e: Exception) { "发生错误，已停止" }
            return if (loop.notificationSensitive) "帮手结果包含通知，已扣留" else Emotions.parse(raw).first
        } finally {
            lock.release(who)
        }
    }

    /**
     * 后台定时任务：没人在看屏幕，所以屏幕、点击、文件、Root 等工具全部关闭，需要批准的动作一律拒绝；
     * 只剩读取信息、计算这类。结果通过 [onDone] 交回（可能在后台线程）。
     */
    fun runHeadless(task: String, onBegin: () -> Unit, onDone: (String) -> Unit): NotNow? {
        if (!taskSlot.compareAndSet(false, true)) return NotNow("有其他任务正在运行", true)
        if (!app.fds.update.UpgradeGate.tryEnter()) {
            taskSlot.set(false)
            return NotNow("正在安装更新", true)
        }
        try { return runHeadlessAdmitted(task, onBegin, onDone) } finally {
            taskSlot.set(false)
            app.fds.update.UpgradeGate.exit()
        }
    }

    /** 没有开始做。later：过一会儿再试就行；否则要用户先改设置。 */
    class NotNow(val why: String, val later: Boolean)

    private fun runHeadlessAdmitted(task: String, onBegin: () -> Unit, onDone: (String) -> Unit): NotNow? {
        if (running) return NotNow("有其他任务正在运行", true)
        val provider = Providers.byId(prefs.getString("provider", "deepseek"))
        val testModel = TaskFixture.modelFor(core.appContext.packageName) // 只在安全测试包里有，正式包永远是空
        val key = (if (testModel != null) "test" else core.keyVault.load(Providers.slot(provider.id))) ?: return NotNow("未配置 API Key。定时任务需使用 API 密钥，网页版 AI 不支持", false)
        val hit = if (prefs.getBoolean("sens_block", true)) app.fds.privacy.Router.sensitiveHit(prefs, task) else null
        if (hit != null) {
            log.add("定时任务含敏感词「$hit」，未发送给云端")
            return NotNow("含敏感词「$hit」，未发送至云端 AI", false)
        }
        val modelPref = if (provider.id == "deepseek") "model" else "model_" + provider.id
        val model = prefs.getString(modelPref, provider.defaultModel)?.trim().orEmpty().ifEmpty { provider.defaultModel }
        val url = if (provider.id == Providers.CUSTOM) {
            val raw = prefs.getString("custom_url", "")?.trim().orEmpty()
            if (!raw.startsWith("https://")) return NotNow("自定义接口的网址不对", false)
            Providers.chatUrl(raw)
        } else {
            provider.url
        }
        core.spawn.launcher = null
        // 用户随时能停：按停止时掐断正在等的回复，下一步不再开始
        cancelRequested = false
        val backend = if (testModel != null) testModel() else if (provider.openAiStyle) DeepSeekBackend(key, model, url, provider.id == "deepseek")
            else AnthropicBackend(key, model, url)
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.coordinator,
            backend = backend,
            askApproval = { _, _ -> false },
            onEvent = { line -> log.add(line) },
            maxSteps = 12,
            isCancelled = { cancelRequested },
            systemPrompt = Prompts.build(core.memory, core.persona, null, groupsFor(task)) +
                "\n\n【定时任务模式】这是用户预先设好的后台定时任务，现在没人在看屏幕。只做读取信息、计算、汇总这类事，" +
                "给出简短结果（不超过 200 字）；不要操作手机，不要打开应用，需要用户批准的事一律不做。"
        )
        liveBackends.clear(); liveBackends.add(backend)
        core.background = true; running = true
        try { onBegin() } catch (e: Throwable) { running = false; core.background = false; throw e }
        log.add("发给云端（" + provider.name + "）：定时任务 " + task.length + " 字（后台，只读）")
        try {
            val raw = try { loop.run(task, emptyList()) } catch (e: Exception) { "发生错误，已停止" }
            val answer = Emotions.parse(raw).first
            if (!loop.notificationSensitive) log.add("定时任务结果：" + answer)
            onDone(if (loop.notificationSensitive) "定时任务涉及通知，未转发内容" else if (WorkflowRuns.isFailureAnswer(answer)) answer else Lines.dress(answer))
        } finally {
            liveBackends.remove(backend)
            running = false; core.background = false
        }
        return null
    }

    /** Runs the task with the imported local model: nothing leaves the phone. It can use a short list of basic tools. */
    private fun startLocal(task: String, onEvent: (String) -> Unit, onDone: (String) -> Unit, bound: String? = null): Boolean {
        core.spawn.launcher = null
        val agentId = Characters.activeId(prefs)
        val file = if (bound == null) localModelFile() else core.localModelsDir()?.let {
            java.io.File(it, bound).takeIf { f -> f.isFile }
        }
        if (bound != null && file == null) {
            onDone("未找到 $bound，请重新导入或更换模型。本次未切换至云端。")
            return false
        }
        if (!app.fds.local.LocalLlm.installed(core.appContext)) {
            onDone("请安装与 FDS 签名一致的本地模型插件。未切换至云端。")
            return false
        }
        if (file == null) {
            onDone(Lines.noLocal())
            return false
        }
        val arch = app.fds.local.GgufInfo.architecture(file)
        if (!app.fds.local.GgufInfo.isKnownOk(arch) && !prefs.getBoolean("local_force", false)) {
            onDone("这个模型的类型（" + (arch ?: "未知") + "）内置引擎可能不支持，强行加载可能导致异常退出。建议使用 Qwen2.5 / Qwen3 / Llama / Gemma 的 GGUF；如需尝试，可在「本地模型」页开启「加载未识别的模型类型」。")
            return false
        }
        loadSwitches()
        val steps = java.util.Collections.synchronizedList(ArrayList<String>())
        val brain = app.fds.local.LocalBackend(core.localLlm); val bench = Bench.isBench(task)
        val loop = AgentLoop(
            registry = core.registry,
            coordinator = core.coordinator,
            backend = brain,
            askApproval = { toolId, summary -> approver.ask(toolId, summary) },
            askFresh = { toolId, summary -> approver.askFresh(toolId, summary) },
            askCarry = { toolId, summary -> approver.askCarry(toolId, summary) },
            askTask = { toolId, summary, grants -> approver.askTask(toolId, summary, grantScope(toolId, grants)) },
            onEvent = { line ->
                log.add(line)
                onEvent(line)
            },
            maxSteps = stepLimit(),
            maxSeconds = secondsLimit(),
            isCancelled = { cancelRequested },
            hiddenTools = if (DutyFence.active != null) unusedTools() else emptySet(),
            systemPrompt = Prompts.buildLocal(core.persona) + DutyFence.prompt(prefs).orEmpty() +
                app.fds.local.StyleProfile(core.appContext, agentId, file.name).hint(task),
            onStep = { steps.add(it); checkpointStep(it) },
            // 以前没接这三个：悬浮球上显示「已暂停」「已收到补充」，本地模型却照旧往下做
            pollSupplement = { supplements.poll() },
            waitIfPaused = { waitWhilePaused() },
            isPaused = { paused },
            rolePin = taskRole
        )
        supplements.clear()
        paused = false
        approver.reset()
        liveBackends.clear(); liveBackends.add(brain)
        running = true
        log.add("—— 新任务（本地模型）：" + task)
        checkpointBegin(task, "本地模型")
        checkNotNull(lifetime).launch {
            val answer = try {
                onEvent("本地模型思考中…（首次使用需加载模型，耗时较长）")
                try { TaskConsole.setWait("本地模型（本机运算，可能需要数分钟）") } catch (e: Exception) { }
                core.localLlm.ensureLoaded(file.absolutePath)
                val examples = Examples.pick(task, Examples.all(core.appContext, agentId), 1)
                // 范例在前、近期对话在后：放不下时先舍弃范例
                val history = examples.flatMap { listOf(msg("user", it.q.take(240)), msg("assistant", it.a.take(480))) } +
                    if (bench || DutyFence.active != null) emptyList() else try { conversation.history() } catch (_: Exception) { emptyList() }
                val raw = loop.run(task, history)
                val parsed = Emotions.parse(raw.ifBlank { "……" })
                lastEmotion = parsed.second
                MemoryTags.parse(parsed.first).also { lastTags = if (loop.notificationSensitive) emptyList() else it.second }.first
            } catch (e: Throwable) {
                lastEmotion = null
                "本地模型发生错误：" + (e.message ?: e.javaClass.simpleName)
            } finally { liveBackends.remove(brain) }
            val localFailed = answer.startsWith("本地模型发生错误")
            checkpointEnd(keep = localFailed && !loop.notificationSensitive, why = if (localFailed && !loop.notificationSensitive) answer else "")
            approver.reset()
            if (!loop.notificationSensitive) log.add("本地模型回复：" + answer)
            if (!loop.notificationSensitive && !bench) Journal.add(prefs, task, steps.toList(), answer)
            // 和云端一样留在对话里，下一句才接得上
            if (bench) { } else if (localFailed) conversation.addFailed(task, answer)
            else if (loop.notificationSensitive) conversation.add(task, emptyList(), "（本次回答含通知内容，未保存。如需使用，可重新读取通知。）", emptyList(), shown = answer)
            else conversation.add(task, loop.actionSummaries, answer, lastTags)
            running = false
            onDone(Lines.dress(answer))
        }
        return true
    }

    private fun localModelFile(): java.io.File? {
        val name = prefs.getString("local_model", null) ?: return null
        return core.localModelsDir()?.let { java.io.File(it, name) }?.takeIf { it.isFile }
    }

    companion object {
        const val DEFAULT_MODEL = "deepseek-flash"

        /** Safety net against an AI that loops forever (each step costs API money). The stop button is the real brake. */
        const val MAX_HELPERS = 6
    }
}

private const val WORK_INTERVIEWER =
    "你是“提问官”，只负责提问，不回答、不操作任何东西。用户会给你一个要让手机 AI 完成的任务。" +
        "请从这几个角度提出 4 到 6 个简短、尖锐的问题，编号，每个不超过 40 字：" +
        "任务真正的目的和完成标准是什么；缺哪些关键信息，哪些可以自己查或推断；最容易出错的地方在哪；" +
        "要用到哪些 App 或工具，先后顺序怎样；哪些步骤有风险、必须由用户自己确认（付款、发送、删除等）。只输出问题列表。"

private const val WORK_PLANNER =
    "\n\n【工作模式·规划阶段】现在只做规划，不要操作手机屏幕。先深入思考，再逐个回答提问官的问题：" +
        "能用 web.search 查到的先查，能推断的自己推断，只有必须由用户拍板的才列进“需要你确认”。" +
            "用户已说清楚的（名字、步骤、发给谁）不要再问；能按常理定的写成“默认：…”，不要列进确认。" +
        "最后输出一份方案，总共不超过 350 字，用平实的话写，不加表情标签，格式：" +
        "【目标】一句话；【涉及应用】用到的 App，没有就写“无”；【步骤】编号，每步一句，写出用到的 App 或工具；" +
        "【需要的授权】这次要用到的权限或开关（如悬浮窗、文件访问、联网），没有就写“无”；【需要你确认】没有就写“无”；【完成标准】一句话。不要输出别的。"

private const val CODE_SPEC_SYSTEM =
    "你是开发团队的「主管」，负责把用户的需求变成一份让「执行」AI 照着做就不会出错的改动规格。你不写最终代码，也没有工具。要求：\n" +
        "1. 先从资料里找出语法规则和规范，提炼成「必须遵守的规则」清单（具体到格式、键名、取值范围、大小写、缩进、注释写法）。资料里没有的不要编，写“规范未说明”。\n" +
        "2. 说清要改哪个文件（写资料里给的路径，比如 files/inbox/xxx）、改完存成什么文件名。\n" +
        "3. 「改动清单」：逐条写清在哪一段、哪一行附近，改成什么；新写的文件给出完整结构大纲。\n" +
        "4. 「验收标准」：做完要满足的、可以逐条检查的条目。\n" +
        "5. 「易错点」：最容易写错的地方。\n" +
        "用中文，条目式，不寒暄，不超过 1500 字。"

private const val CODE_REVIEW_SYSTEM =
    "你是开发团队的「主管」，现在审查「执行」AI 写出的文件。逐条对照：规范资料中的语法规则、你之前定的规格和验收标准、用户的任务。" +
        "只找真正的问题（语法错误、用了规范里没有的键或写法、漏改、改错、文件不完整、前后不一致），不挑风格，拿不准的不算问题。" +
        "只输出一个 JSON，不要其他文字：{\"pass\": true 或 false, \"problems\": [\"文件名 第几行或哪一段：问题是什么，应该怎么改\"]}。没有问题就输出 {\"pass\": true, \"problems\": []}。"

