package app.fds.core.ai

import app.fds.core.command.CommandError
import app.fds.core.command.FdsCommand
import app.fds.core.execution.RequestCoordinator
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolRegistry
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/** 屏幕“所有权”：第一个用屏幕的帮手拿到，做完（run 结束）才放掉。 */
class ScreenLock {
    private var holder: String? = null

    @Synchronized
    fun tryAcquire(who: String): Boolean {
        if (holder == null) holder = who
        return holder == who
    }

    @Synchronized
    fun release(who: String) {
        if (holder == who) holder = null
    }

    companion object {
        fun isScreenTool(id: String): Boolean =
            id.startsWith("screen.") || id == "device.open_app" || id.startsWith("game.")
    }
}

/** 能在任务循环里直接运行脚本的工具（手机脚本）。callTool 把脚本里的一次调用交给任务循环按原规则执行。 */
interface ScriptCapable {
    /** 脚本内容：直接给的 code，或工作区里 path 指的脚本文件。 */
    fun resolveCode(arguments: JsonObject): String

    fun runScript(arguments: JsonObject, callTool: (String, JsonObject) -> String, isCancelled: () -> Boolean): JsonObject
}

/** Talks to some AI service. Returns the assistant message (an OpenAI-style JSON object). */
interface ChatBackend {
    fun complete(messages: JsonArray, tools: JsonArray): JsonObject

    /** 用户按了停止：立刻中断正在等待的请求（别等 AI 慢慢回完）。默认什么都不做。 */
    fun abort() {}
}

/**
 * Lets an AI plan with FDS tools. The AI only ever asks; every request goes through
 * RequestCoordinator, so policy and user approval apply exactly as for any other caller.
 * Blocking: call it from a background thread.
 */
class AgentLoop(
    private val registry: ToolRegistry,
    private val coordinator: RequestCoordinator,
    private val backend: ChatBackend,
    /** Blocks until the user decides. Gets the tool id and a one-line summary. Return true = allow. */
    private val askApproval: (String, String) -> Boolean,
    /** 同上，但必须由用户本人当场决定，不受完全控制和已记住的授权影响。没有接上就是不允许。 */
    private val askFresh: (String, String) -> Boolean = { _, _ -> false },
    /** 读过通知或个人信息之后的确认。0 拒绝 / 1 这一步 / 3 本次任务内不再为此询问。 */
    private val askCarry: (String, String) -> Int = { _, _ -> 0 },
    /** Core 给出了可以按「本次任务」放行的范围时用这个问。0 拒绝 / 1 仅此次 / 2 本次任务。 */
    private val askTask: ((String, String, Set<app.fds.core.cage.Grant>) -> Int)? = null,
    private val onEvent: (String) -> Unit = {},
    private val maxSteps: Int = 6,
    /** Checked before every AI call and tool call; true means the user pressed stop. */
    private val isCancelled: () -> Boolean = { false },
    /** The full instructions for the AI (safety rules, character, memories). */
    private val systemPrompt: String = SYSTEM_PROMPT,
    /** 这些工具不给这个 AI（例如帮手不能再派帮手）。 */
    private val hiddenTools: Set<String> = emptySet(),
    /** 帮手模式：同一时刻只有一个帮手能用屏幕。 */
    private val screenLock: ScreenLock? = null,
    private val owner: String = "",
    /** 一个任务最长跑这么久（秒），到点自动停止。 */
    private val maxSeconds: Int = 900,
    /** 每做完一个工具调用，给“露米做了什么”记录一行人话。 */
    private val onStep: (String) -> Unit = {},
    /** 用户中途补充的一句话（没有就返回 null）；每一步开始前取一次。 */
    private val pollSupplement: () -> String? = { null },
    /** 用户按了“暂停”时在这里等着，直到继续或停止。 */
    private val waitIfPaused: () -> Unit = {},
    /** 现在是不是处于“暂停”：暂停时中断的这一步，等继续后重新想，不算失败。 */
    private val isPaused: () -> Boolean = { false },
    /** 上次和用户说话的时间（时间观念：告诉 AI 过了多久）。 */
    private val lastTalk: Long? = null,
    /** 接下来的日程（用户允许时才有）。 */
    private val agenda: () -> List<String> = { emptyList() },
    /** 1.9.112：脚本优先——第一步就让 AI 写一个完整脚本一口气做完，成功就直接交付，失败才一步步接管。 */
    private val scriptFirst: Boolean = false,
    /** 1.9.122：技能库的存取（没有就不用技能）。 */
    private val skillsLoad: () -> String? = { null },
    private val skillsSave: (String) -> Unit = {},
    /** 1.9.129：运行时 v3——先问一次要完整方案，本地执行并验收；做不成再走一步一问。 */
    private val v3: Boolean = false,
    /** 工作区根目录（验收方案生成的文件用）。 */
    private val workspaceRoot: () -> java.io.File? = { null },
    /** 1.9.132：程序即行动·文件地基（预演 → 变更清单 → 批准 → 执行 → 可撤回）。 */
    private val programHost: app.fds.core.kernel.fs.ProgramHost? = null,
    /** Role is captured before execution, never inferred from a model's request. */
    private val rolePin: app.fds.Principals.LocalPin? = app.fds.Principals.pinCurrent(),
    /** 仅对话时唯一能用的：隔离环境里的 Python。没有就只能聊天。 */
    private val chatBox: app.fds.ChatBox.Runner? = null,
    /** 用户自己添加的工具（插件、外部服务）。执行时改写成 plugin.call 或 mcp.call，权限按那两个判断。 */
    private val own: () -> List<app.fds.plugin.OwnTools.Entry> = { emptyList() }
) {
    private fun owned() = try { own().filter { it.to !in hiddenNow() } } catch (_: Exception) { emptyList() }
    /** 智能体看得到的全部工具。 */
    private fun offered(): List<app.fds.core.tool.ToolDescriptor> = registry.descriptors() + owned().map { it.descriptor }
    private val notificationGuard by lazy { app.fds.core.cage.NotificationDelivery.local(rolePin, backend) }
    internal val notificationSensitive: Boolean get() = notificationGuard.sensitive
    private fun saveSafeSkill(value: String) {
        if (!notificationSensitive) skillsSave(value)
    }
    private fun roleLive(): Boolean = rolePin?.live() ?: true
    private fun restrictedApps(): Boolean = rolePin?.let { app.fds.Principals.hasAppExclusions(it.policy) } == true
    private fun stopped(): Boolean = isCancelled() || !roleLive()
    /** 是用户按了停止，还是权限中途变了：两件事分开说。 */
    private fun stopWords() = if (isCancelled()) "已停止" else "已停止：这个智能体的权限刚刚变了，手里的任务不能接着用旧权限做。请再说一次。"
    /** 这次任务用户的原话（技能要能匹配它）。 */
    private var goalText = ""
    /** 1.8.18：用户在任务中途开了开关（perm.request），对应工具立刻放出来。 */
    private val reopened = HashSet<String>()
    private fun hiddenNow(): Set<String> = if (reopened.isEmpty()) hiddenTools else hiddenTools - reopened

    private val nameToId: Map<String, String>
        get() = offered().filter { it.id !in hiddenNow() }.associate { apiName(it.id) to it.id } + (MORE_NAME to MORE_ID) + (HELP_NAME to HELP_ID) + (SEARCH_NAME to SEARCH_ID) +
            (if (commandsOn()) mapOf(COMMAND_ID to COMMAND_ID) else emptyMap())

    /** 已经打开的工具组（见 ToolGroups）。没打开的组，工具说明不发给 AI，省 token。 */
    private val unlocked = HashSet<String>()

    private val actions = ArrayList<String>()

    /** 真手机上原地打转的检测（同一个动作连续没反应，或一连几个动作都没反应）。 */
    private val stuck = StuckWatch()

    /** 最后一个手机动作做完屏幕没变、之后也没再看过屏幕：AI 想收尾时先提醒它核对一次（每次任务最多一次）。 */
    private var unverified: String? = null
    private var verifyNudged = false

    /** 时间观念：任务从什么时候开始、上次告诉 AI“已经做了多久”是什么时候。 */
    private var startedAt = 0L
    private var lastTimeNote = 0L

    /** Short lines about what was done in the last run, for the conversation memory. */
    val actionSummaries: List<String>
        get() = actions.toList()

    /** 这次任务里每一个工具调用（工具、参数、成没成），做配方用。 */
    private val recorded = ArrayList<Triple<String, JsonObject, Boolean>>()
    val recordedSteps: List<Triple<String, JsonObject, Boolean>>
        get() = recorded.toList()

    /** 这次是不是照配方做的、配方有没有一路做通。 */
    var replayed = false
        private set
    var replayFailedAt = -1
        private set
    /** 配方重做时记下了几条（recordedSteps 里前这么多条是配方做的）。 */
    var replayCount = 0
        private set
    /** 这次任务问了 AI 几次。 */
    private var asked = 0
    /** 等用户确认花掉的时间，不算进任务和命令的时限。waitedAll 从不清零，给命令计时用。 */
    private var waitedMs = 0L
    private var waitedAll = 0L

    /** [history] = earlier turns of the same conversation (plain user/assistant messages). [recipe] = 上次做成功的步骤，先照着做。 */
    internal fun runAuxiliary(goal: String, history: List<JsonElement>): String {
        val answer = run(goal, history)
        return if (notificationSensitive) "" else answer
    }

    fun run(goal: String, history: List<JsonElement> = emptyList(), recipe: List<Pair<String, JsonObject>>? = null, focus: String? = null): String =
        // 这一趟里做的事都记在这个智能体头上
        app.fds.Doer.run(rolePin?.let { app.fds.Principals.localId(it.roleId) }) { runHere(goal, history, recipe, focus) }

    private fun runHere(goal: String, history: List<JsonElement>, recipe: List<Pair<String, JsonObject>>?, focus: String?): String {
        actions.clear()
        recorded.clear()
        seenPaths.clear(); lastFailSig = ""; sameFailCount = 0; toolFails.clear(); shownManuals.clear()
        replayed = false
        replayFailedAt = -1
        replayCount = 0
        asked = 0
        stuck.reset()
        unverified = null
        verifyNudged = false
        startedAt = System.currentTimeMillis()
        lastTimeNote = startedAt
        goalText = (focus ?: goal).trim()
        val messages = mutableListOf<JsonElement>()
        messages.add(message("system", systemPrompt))
        messages.addAll(history)
        if (stopped()) return "任务已停止或角色权限已变化，请重新开始。"
        // CHAT is an execution boundary, not just hiding tools. Do not enter
        // recipe replay, skills, v3 file preview, scripts, or the tool loop.
        if (rolePin?.chatOnly == true) {
            messages.add(message("user", goal + "\n（当前角色仅对话，不可操作设备。）"))
            return try { chat(messages) } catch (e: Exception) {
                if (stopped()) "已停止" else "连接 AI 失败：" + explainFailure(e)
            }
        }
        // 时间观念：每个任务开头写上“现在”是什么时候
        val road = ToolGroups.road(focus ?: goal, history.lastOrNull { roleOf(it) == "user" }?.let { textOf(it).take(300) }.orEmpty())
        messages.add(message("user", app.fds.TimeSense.header(lastTalk, startedAt, agenda = try { agenda() } catch (e: Throwable) { emptyList() }) +
            (try { app.fds.TimeSense.relHints(goal.take(600), startedAt) } catch (e: Throwable) { "" }) + goal +
            (if (scriptFirst && recipe.isNullOrEmpty()) when (road) { ToolGroups.Road.WEB -> WEB_FIRST; ToolGroups.Road.PHONE -> PLAN_FIRST; else -> SCRIPT_FIRST } else "")  /* 1.9.117：操作屏幕的任务要看一步做一步，不套脚本优先 */))
        unlocked.clear()
        // 只看用户自己说的话来打开工具组（方案、议会决议里的字会把一大堆工具都打开，每步白发几万字）
        // 只看用户自己最近说的话，AI 之前的长回复里什么词都有，会把工具组全打开
        unlocked.addAll(ToolGroups.pick((focus ?: goal) + " " + history.filter { roleOf(it) == "user" }.takeLast(2).joinToString(" ") { textOf(it).take(300) }, { groupCost(it) }))
        // 网页的事：浏览器一定带上，点手机屏幕的那一大组不带，免得它顺手去开应用
        if (road == ToolGroups.Road.WEB) { unlocked.remove("screen"); unlocked.add("browser") }
        if (owned().size in 1..app.fds.plugin.OwnTools.ALWAYS) unlocked.add(app.fds.plugin.OwnTools.GROUP)
        var tools = buildTools()
        term("task", "开始：" + goal.substringBefore("\n\n（这是聊天，不是任务").take(600))
        term("sys", "提示词 " + systemPrompt.length + " 字 · 工具 " + tools.size + " 个（说明 " + tools.toString().length + " 字）· 已打开工具组：" + (if (unlocked.isEmpty()) "无" else unlocked.joinToString("、")))
        try {
            if (!v3) onEvent("每步都会发送：提示词约 " + systemPrompt.length + " 字，工具说明约 " + tools.toString().length + " 字（共 " + tools.size + " 个工具）")
        } catch (e: Exception) {
        }
        // 配方：先照上次做成功的步骤做（不问 AI，每步照常走批准和拦截），做完或对不上时再交给 AI
        if (!recipe.isNullOrEmpty()) {
            replayed = true
            onEvent("照配方做：共 " + recipe.size + " 步，先不问 AI")
            for ((i, s) in recipe.withIndex()) {
                waitIfPaused()
                if (isCancelled()) return "已停止"
                val name = apiName(s.first)
                val callId = "recipe_" + i
                val out = execute(s.first, name, s.second.toString())
                messages.add(buildJsonObject {
                    put("role", "assistant")
                    put("content", "")
                    put("tool_calls", JsonArray(listOf(buildJsonObject {
                        put("id", callId)
                        put("type", "function")
                        put("function", buildJsonObject { put("name", name); put("arguments", s.second.toString()) })
                    })))
                })
                messages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", callId); put("content", out) })
                if (out.contains("\"ok\":false")) { replayFailedAt = i; break }
            }
            replayCount = recorded.size
            // 做完就替 AI 看一眼屏幕，省掉它自己再要一次的来回
            if (replayFailedAt < 0 && !isCancelled()) {
                val readOut = execute("screen.read", apiName("screen.read"), "{}")
                messages.add(buildJsonObject {
                    put("role", "assistant")
                    put("content", "")
                    put("tool_calls", JsonArray(listOf(buildJsonObject {
                        put("id", "recipe_look")
                        put("type", "function")
                        put("function", buildJsonObject { put("name", apiName("screen.read")); put("arguments", "{}") })
                    })))
                })
                messages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", "recipe_look"); put("content", readOut) })
            }
            messages.add(message("user", if (replayFailedAt < 0)
                "【FDS 配方】上面这些步骤是 FDS 照你上次做成功的办法自动做的。FDS 已经替你读了一次屏幕（最后一个工具结果），不用再读。屏幕上已经有答案（哪怕是预览的结果）就直接回答；只差最后一两步（比如还没按等号）就只补这一两步。绝对不要从头重做。"
            else "【FDS 配方】FDS 照上次的办法做到第 " + (replayFailedAt + 1) + " 步时没成（见上），可能是应用改版或屏幕不一样了。先看一眼屏幕，从这里接着把任务做完。"))
            onEvent(if (replayFailedAt < 0) "配方做完了，让 AI 看一眼结果" else "配方第 " + (replayFailedAt + 1) + " 步对不上，交给 AI 接着做")
        }
        var skillRan = false
        // 1.9.122：本地技能库命中就不问 AI，直接按学会的计划做；没做成再交给 AI 从现场接着做
        if (scriptFirst && recipe.isNullOrEmpty() && road != ToolGroups.Road.WEB) try {  // 学会的技能都是点手机屏幕的
            val list = app.fds.core.plan.Skills.load(skillsLoad())
            val hit = app.fds.core.plan.Skills.match(list, goalText)
            if (hit != null) {
                onEvent("命中技能（学自：" + hit.skill.goal.take(30) + "）：不问 AI，直接按计划做")
                val out = runPlan(buildJsonObject {
                    put("goal", hit.skill.goal); put("steps", app.fds.core.plan.Skills.relax(hit.skill.steps)); put("answer", hit.skill.answer)
                }, hit.vars)
                val ans = planAnswerOf(out)
                if (ans != null) {
                    hit.skill.ok++
                    saveSafeSkill(app.fds.core.plan.Skills.save(list))
                    // 1.9.192：技能做完也交回 AI 确认，不替它收工
                    term("plan", "技能做完了，结果交回 AI")
                    messages.add(message("user", "【FDS 技能】FDS 按以前学会的技能做了一遍，结果：" + out.take(1500) + "\n做完了就直接回答用户；没做完就接着做，做过的不要重做。"))
                    skillRan = true
                } else {
                hit.skill.fail++
                saveSafeSkill(app.fds.core.plan.Skills.save(list))
                onEvent("技能这次没做成，交给 AI 接着做")
                messages.add(message("user", "【FDS 技能】FDS 按以前学会的技能先做了一遍，没成功：" + out.take(1500) + "\n从现在的屏幕接着把任务做完，做完的步骤不要重做。"))
                skillRan = true
                }
            }
        } catch (e: Throwable) { }
        // 1.9.129：运行时 v3：问一次要完整方案，本地执行、验收；做不成才往下走老办法
        if (v3 && !skillRan && recipe.isNullOrEmpty() && !isCancelled() && road != ToolGroups.Road.WEB) {  // 网页要看一步做一步，没法一次写完
            v3Committing = false
            val r = try { runV3(goal, messages) } catch (e: Throwable) {
                contract = null
                if (v3Committing) {
                    onEvent("执行中出错：" + (e.message ?: e.javaClass.simpleName).take(60))
                    return "执行到一半出错了（" + (e.message ?: e.javaClass.simpleName).take(80) + "）。为了不重复动手，没有换办法继续；已做的改动可以说「撤回刚才的整理」，或去「记录 → 撤回改动」里看。"
                }
                onEvent("新流程出错，改用老办法：" + (e.message ?: e.javaClass.simpleName).take(60))
                messages.add(message("user", "【FDS】刚才的完整方案没做成：" + (e.message ?: "").take(600) +
                    "\n现在一步步做。找不到文件就先用 fs.search 按名字搜（名字可能有空格或大小写不同），搜不到再用 ask_user 问用户，不要直接放弃。"))
                null
            }
            if (r != null) return r
        }
        var deadline = System.currentTimeMillis() + maxSeconds * 1000L
        waitedMs = 0
        var stepCap = maxSteps
        // 1.9.192：步数和时间到了不再替用户停，问用户要不要继续（用户不在、没回答才停）
        var extensions = 0
        fun keepGoing(why: String): Boolean {
            // 自动批准（完全控制、测试）时不能无限续下去烧钱：最多续 5 轮，之后必须用户重新发话
            if (extensions >= 5) return false
            extensions++
            term("sys", why + "，问你要不要继续")
            val ok = try { askApproval("task.continue", why + "。已经问了 AI $asked 次、用了 " + recorded.size + " 次工具。要继续吗？") } catch (e: Throwable) { false }
            if (ok) { stepCap += maxSteps; deadline = System.currentTimeMillis() + maxSeconds * 1000L; waitedMs = 0 }
            return ok
        }
        var step = 0
        while (true) {
            step++
            if (step > stepCap && !keepGoing("已经做了 $stepCap 步")) return "已经做了 $stepCap 步，你选择不继续（或没有回答）。做完的步骤都留着，说「继续」就接着做。"
            waitIfPaused()
            if (stopped()) return stopWords()
            if (System.currentTimeMillis() > deadline + waitedMs && !keepGoing("已经做了 " + (maxSeconds / 60) + " 分钟")) return "已经做了很久，你选择不继续（或没有回答）。做完的步骤都留着，说「继续」就接着做。"
            while (true) {
                val extra = pollSupplement() ?: break
                messages.add(message("user", "【用户补充】" + extra + "\n请根据这句补充调整接下来的做法；和原来的目标冲突时，以补充为准。"))
                onEvent("收到你的补充：" + extra.take(40))
                term("user", "补充：" + extra)
            }
            compactOld(messages)
            tools = buildTools()
            var reply: JsonObject? = null
            var lastError: Exception? = null
            var attempt = 0
            // 1.9.108：服务商说「太忙 / 请求太频繁」（429，免费模型常见）时多等几次、每次等更久，而不是 6 秒就放弃
            var maxTry = 2
            while (attempt <= maxTry) {
                try {
                    try { app.fds.TaskConsole.setWait(waitLabel()) } catch (x: Throwable) { }
                    val before = app.fds.Usage.snapshot()
                    term("ask", "第 " + (asked + 1) + " 次问 AI：发 " + messages.size + " 条消息、" + tools.size + " 个工具" + (if (attempt > 0) "（重试第 $attempt 次）" else ""))
                    reply = notificationGuard.sending { backend.complete(JsonArray(messages), tools) }
                    asked++
                    try { app.fds.Usage.stepLine(asked, before, app.fds.Usage.snapshot()).let { onEvent(if (it.isNotEmpty()) it else "第 " + asked + " 次问 AI：服务方没有给用量数据（网页版、本地模型常见）") } } catch (x: Throwable) { }
                    try { app.fds.TaskConsole.setWait(null); app.fds.TaskConsole.clearProblem() } catch (x: Throwable) { }
                    break
                } catch (e: Exception) {
                    try { app.fds.TaskConsole.setWait(null) } catch (x: Throwable) { }
                    if (isCancelled()) return "已停止"
                    if (isPaused() || (e.message ?: "").contains("已中断")) {
                        onEvent("已暂停：这一步先放下，继续时重新想")
                        waitIfPaused()
                        if (isCancelled()) return "已停止"
                        continue
                    }
                    lastError = e
                    val busy = (e.message ?: "").let { it.contains("429") || it.contains("访问量过大") || it.contains("太频繁") }
                    if (busy) maxTry = 5
                    if (attempt >= maxTry || !isTransient(e)) break
                    val waitSec = if (busy) minOf(30, 5 * (attempt + 1)) else (attempt + 1) * 2
                    try { app.fds.TaskConsole.setProblem((if (busy) "AI 服务商这会儿太忙（" else "连接不稳（") + explainFailure(e) + "），" + waitSec + " 秒后自动重试第 " + (attempt + 1) + " 次") } catch (x: Throwable) { }
                    onEvent((if (busy) "服务商太忙，" else "连接不稳，") + waitSec + " 秒后自动重试（" + (attempt + 1) + "/" + maxTry + "）")
                    // 1.9.26：重试前等待时也随时能停（每 0.1 秒看一次有没有按停止）
                    val until = System.currentTimeMillis() + waitSec * 1000L
                    while (System.currentTimeMillis() < until) {
                        if (isCancelled()) return "已停止"
                        try { Thread.sleep(100) } catch (ie: InterruptedException) { return "已停止" }
                    }
                    attempt++
                }
            }
            if (reply == null) {
                term("err", "连接 AI 失败：" + explainFailure(lastError))
                try { app.fds.TaskConsole.setProblem("连接 AI 失败：" + explainFailure(lastError)) } catch (x: Throwable) { }
                return "连接 AI 失败：" + explainFailure(lastError)
            }
            val content = (reply["content"] as? JsonPrimitive)?.contentOrNull
            val calls = reply["tool_calls"] as? JsonArray
            if (!content.isNullOrBlank()) term("ai", content)
            // 1.9.11：干活中途她说的话不再丢掉，放进“过程”里（对话页可以展开看）
            if (!content.isNullOrBlank() && calls != null && calls.isNotEmpty()) {
                if (actions.size < 40) actions.add(THOUGHT + content.trim().replace(Regex("\\s+"), " ").take(200))
                // 1.9.12：实时显示在对话页（边做边汇报）
                try { app.fds.TaskConsole.addThought(content) } catch (x: Throwable) { }
            }

            if (calls == null || calls.isEmpty()) {
                val pending = unverified
                if (pending != null && !verifyNudged && !content.isNullOrBlank()) {
                    // 真手机的反馈要用起来：最后一步没看到效果就别急着说“做好了”
                    verifyNudged = true
                    onEvent("FDS 提醒 AI：最后一步还没看到效果，先核对")
                    messages.add(message("assistant", content))
                    messages.add(message("user", "【FDS 核对】你最后一个手机操作（" + pending + "）之后屏幕没有变化，之后也没再看过屏幕，现在还不能确定做成了。" +
                        "先用 screen.read 或 screen.wait_for 看一眼真实结果：确实做成了再回答；没做成就换办法继续，或者如实说明卡在哪。"))
                    continue
                }
                term("done", "这一轮结束：问了 AI $asked 次，用了 " + recorded.size + " 次工具")
                return if (content.isNullOrBlank()) "（AI 没有返回内容）" else content
            }

            messages.add(buildJsonObject {
                put("role", "assistant")
                put("content", content ?: "")
                put("tool_calls", calls)
            })

            for (element in calls) {
                waitIfPaused()
                if (isCancelled()) return "已停止"
                if (System.currentTimeMillis() > deadline + waitedMs && !keepGoing("已经做了 " + (maxSeconds / 60) + " 分钟")) return "已经做了很久，你选择不继续（或没有回答）。做完的步骤都留着，说「继续」就接着做。"
                val call = element as? JsonObject ?: continue
                val callId = (call["id"] as? JsonPrimitive)?.contentOrNull ?: UUID.randomUUID().toString()
                val function = call["function"] as? JsonObject
                val name = (function?.get("name") as? JsonPrimitive)?.contentOrNull ?: ""
                val argText = (function?.get("arguments") as? JsonPrimitive)?.contentOrNull ?: "{}"
                var resultText = execute(nameToId[name], name, argText)
                if (nameToId[name] == "code.exec") try {
                    val why = app.fds.UndoLog.lastSkip
                    if (why.isNotEmpty()) {
                        resultText += "\n【注意】这次跑代码前没能备份（" + why + "），它改动的工作区文件撤回不了。要批量改、删用户的文件时，先告诉用户这一点。"
                        onEvent("⚠ 这次跑代码前没能备份（" + why + "），改动撤回不了")
                    }
                } catch (e: Throwable) { }
                // 1.9.44：同一个工具报同一种错，连续第 3 次起就明确叫它换做法（日志里常见同一个错重试几十次）
                val failSig = if (resultText.contains("\"ok\":false") && app.fds.tools.screen.HandWatch.NOT_A_FAILURE !in resultText) name + "|" + resultText.replace(Regex("\\d+"), "#").take(120) else ""
                if (failSig.isNotEmpty() && failSig == lastFailSig) sameFailCount++ else { sameFailCount = if (failSig.isEmpty()) 0 else 1; lastFailSig = failSig }
                if (sameFailCount == 3) try {
                    val msg = Regex("\"message\"\\s*:\\s*\"([^\"]{4,100})").find(resultText)?.groupValues?.get(1) ?: ""
                    if (!notificationSensitive && msg.isNotEmpty()) onRepeatFail?.invoke("用 " + (nameToId[name] ?: name) + " 时反复碰到「" + msg + "」，要换做法，别重试同样的参数")
                } catch (e: Throwable) { }
                // 1.9.195：同一个工具不管参数怎么换，这个任务里已经失败 3 次以上：大概率是路子错了
                if (failSig.isNotEmpty()) {
                    val n = (toolFails[name] ?: 0) + 1
                    toolFails[name] = n
                    if (n >= 3 && sameFailCount < 3) resultText += "\n【注意】" + name + " 在这个任务里已经失败 $n 次了（换了参数也没用）。停下来想一想：用 tools_search 找别的工具、先查看现状，或用 user.ask 问用户；不要再用这个工具硬试。"
                }
                if (sameFailCount >= 3) resultText += "\n【注意】同样的错误已经连续出现 $sameFailCount 次。不要再用同样的参数重试：先读懂上面的报错，换一个做法（换工具、先查看当前内容、或把参数写完整）；实在不行就停下来告诉用户卡在哪。"
                messages.add(buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", callId)
                    put("content", resultText)
                })
            }
        }
    }

    /** 仅对话：只聊天，外加隔离环境里的 Python。别的工具一概不认，也不进 [execute]。 */
    private fun chat(messages: MutableList<JsonElement>): String {
        val tools = JsonArray(if (chatBox == null) emptyList() else listOf(app.fds.ChatBox.TOOL)); val made = LinkedHashMap<String, String>(); var runs = 0
        while (true) {
            val reply = notificationGuard.sending { backend.complete(JsonArray(messages), tools) }; asked++
            if (stopped()) return "任务已停止或角色权限已变化，请重新开始。"
            val text = (reply["content"] as? JsonPrimitive)?.contentOrNull.orEmpty(); val calls = reply["tool_calls"] as? JsonArray
            if (calls.isNullOrEmpty()) return text.ifBlank { "（AI 没有返回内容）" } + app.fds.ChatBox.mark(made.values)
            if (chatBox == null) return "当前角色仅对话，未执行任何工具。"
            if (runs >= app.fds.ChatBox.RUNS) return text.ifBlank { "代码改了 $runs 次还没有跑成，先停在这里。" } + app.fds.ChatBox.mark(made.values)
            if (text.isNotBlank()) { if (actions.size < 40) actions.add(THOUGHT + text.trim().replace(Regex("\\s+"), " ").take(200)); try { app.fds.TaskConsole.addThought(text) } catch (x: Throwable) { } }
            messages.add(buildJsonObject { put("role", "assistant"); put("content", text); put("tool_calls", calls) })
            for (c in calls) {
                val f = (c as? JsonObject)?.get("function") as? JsonObject; val name = (f?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty()
                val code = try { ((Json.parseToJsonElement((f?.get("arguments") as? JsonPrimitive)?.contentOrNull.orEmpty()) as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull } catch (e: Exception) { null }
                val out = when {
                    stopped() -> return "任务已停止或角色权限已变化，请重新开始。"
                    name != app.fds.ChatBox.NAME -> "没有执行：现在是「仅对话」，只能用 " + app.fds.ChatBox.NAME + "。"
                    code == null -> "没有执行：参数不完整，要写成 {\"code\":\"完整的代码\"}。"
                    runs >= app.fds.ChatBox.RUNS -> "没有执行：这次回答里跑的次数已经用完，直接回答用户。"
                    else -> { runs++
                        term("call", "隔离环境里的 Python（全文）：\n" + code.take(6000)); onEvent("在隔离环境里运行 Python")
                        val r = chatBox.run(code) { stopped() }
                        term(if (r.ok) "ok" else "err", r.text.take(2000)); val line = "在隔离环境里运行 Python → " + if (r.ok) "成功" else "出错"
                        onEvent(line); try { onStep(line) } catch (e: Exception) { }; if (actions.size < 40) actions.add(line)
                        // 改了再跑，同名的用新的
                        for (x in r.files) { val n = x.substringAfter('/'); made.remove(n); made[n] = x }
                        r.text }
                }
                messages.add(buildJsonObject { put("role", "tool"); put("tool_call_id", ((c as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull ?: UUID.randomUUID().toString()); put("content", out) })
            }
        }
    }

    private val toolFails = HashMap<String, Int>()
    private var lastFailSig = ""
    /** 1.9.113：这个任务里已经附过的细则。 */
    private val shownManuals = HashSet<String>()
    private var sameFailCount = 0
    /** 1.9.55：同一个错连犯 3 次时把这个坑交给方法库记下（下次同类任务的方法卡里会带上） */
    var onRepeatFail: ((String) -> Unit)? = null
    /** 1.9.55：这次任务里读过或写过的文件。没读过就精确替换，弱模型常常凭想象写 old，所以先要求读原文。 */
    private val seenPaths = HashSet<String>()
    private fun pathKey(p: String?) = p.orEmpty().trim().removePrefix("/storage/emulated/0/").removePrefix("/sdcard/").trimStart('/')

    private fun textOf(el: JsonElement): String = ((el as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull ?: ""
    private fun roleOf(el: JsonElement): String = ((el as? JsonObject)?.get("role") as? JsonPrimitive)?.contentOrNull ?: ""

    /**
     * 每一步都要把整段对话重新发给 AI，越往后越长、越慢、越容易“忘了前面”。所以：
     *  1. 较早的工具结果（比如整屏文字）：只保留最近 4 条完整内容，更早的缩成开头一小段；
     *  2. 较早的 AI 调用参数（比如写进文件的整篇文档、整段代码）：只保留最近 2 次的原文，
     *     更早的长字段缩成开头一小段——事情已经做完，原文在文件里，需要时 AI 可以重新读。
     * 缩法是固定的，前面的内容每一步都一样，不影响 AI 服务商的“缓存命中”省钱。
     */
    private fun compactOld(messages: MutableList<JsonElement>) {
        // 1.9.114：对话还不长时不动历史（每轮改写会让改写处之后的缓存失效）；超过阈值才压
        var total = 0
        for (m in messages) { total += m.toString().length; if (total > COMPACT_AT) break }
        if (total <= COMPACT_AT) return
        val asstIdx = messages.indices.filter {
            val m = messages[it] as? JsonObject
            (m?.get("role") as? JsonPrimitive)?.contentOrNull == "assistant" && m["tool_calls"] is JsonArray
        }
        for (i in asstIdx.dropLast(KEEP_FULL_CALLS)) {
            val m = messages[i] as JsonObject
            val calls = m["tool_calls"] as JsonArray
            var changed = false
            val slim = JsonArray(calls.map { c ->
                val co = c as? JsonObject ?: return@map c
                val fn = co["function"] as? JsonObject ?: return@map c
                val args = (fn["arguments"] as? JsonPrimitive)?.contentOrNull ?: return@map c
                // 1.9.41：写文件类的调用不缩——弱模型会照抄自己以前的调用格式，缩成什么样就抄成什么样（上次 51 次失败）。
                // 历史开头不变，缓存命中不受影响，多出的字几乎都按缓存价算。
                val fname = (fn["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (fname == COMMAND_ID || fname.startsWith("code_write") || fname.startsWith("code.write") || fname.startsWith("code_edit") || fname.startsWith("code.edit") ||
                    fname.startsWith("file_write") || fname.startsWith("file.write") || fname.startsWith("file_edit") || fname.startsWith("file.edit") ||
                fname.startsWith("fs_write") || fname.startsWith("fs.write") || fname.startsWith("files_write") || fname.startsWith("files.write")) return@map c
                val shrunk = shrinkArgs(args)
                if (shrunk == args) return@map c
                changed = true
                buildJsonObject {
                    for ((k, v) in co) if (k != "function") put(k, v)
                    put("function", buildJsonObject {
                        for ((k, v) in fn) if (k != "arguments") put(k, v)
                        put("arguments", shrunk)
                    })
                }
            })
            if (changed) messages[i] = buildJsonObject {
                for ((k, v) in m) if (k != "tool_calls") put(k, v)
                put("tool_calls", slim)
            }
        }
        val toolIdx = messages.indices.filter { ((messages[it] as? JsonObject)?.get("role") as? JsonPrimitive)?.contentOrNull == "tool" }
        for (i in toolIdx.dropLast(KEEP_FULL_RESULTS)) {
            val m = messages[i] as JsonObject
            val c = (m["content"] as? JsonPrimitive)?.contentOrNull ?: continue
            if (c.length <= COMPACT_OVER) continue
            messages[i] = buildJsonObject {
                for ((k, v) in m) if (k != "content") put(k, v)
                put("content", compactText(c))
            }
        }
    }

    private fun buildMoreTool(locked: List<ToolGroups.Group>): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", MORE_NAME)
            put("description", "需要的工具不在列表里时，按组名打开更多工具（打开后下一步就能用）。可打开的组：" +
                locked.joinToString("；") { it.id + "=" + it.title })
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("group", buildJsonObject { put("type", "string") }) })
                put("required", JsonArray(listOf(JsonPrimitive("group"))))
            })
        })
    }

    /** tools_help：给出几个工具的完整说明和参数（平时只发第一句，省 token）。 */
    private fun toolHelp(names: List<String>): String {
        val out = names.take(6).map { n ->
            val id = nameToId[n.trim()] ?: n.trim()
            val d = offered().firstOrNull { it.id == id && it.id !in hiddenNow() }
            if (d == null) "$n：没有这个工具"
            else apiName(d.id) + "：" + d.description + "\n参数：" + d.inputSchema.toString().take(1500)
        }
        return buildJsonObject { put("help", JsonArray(out.map { JsonPrimitive(it) })) }.toString()
    }

    // 1.9.195：按一句话搜工具（不用知道在哪个组），直接返回最匹配的几个工具的完整说明和参数，并顺手打开它们
    private fun buildSearchTool(): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", SEARCH_NAME)
            put("description", "用一句话描述你要做的事，搜出最合适的工具（完整用法）。不确定用哪个工具、或觉得没有合适的工具时先搜，没搜过不要说没有工具。")
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) })
                put("required", JsonArray(listOf(JsonPrimitive("query"))))
            })
        })
    }

    private fun searchTools(query: String): String {
        val ds = offered().filter { it.id !in hiddenNow() }
        val hits = ToolSearch.rank(query, ds.map { Triple(it.id, it.name, it.description) }, 5)
        for (id in hits) ToolGroups.groupOf(id)?.let { if (it.id != ToolGroups.LEGACY) unlocked.add(it.id) }
        return buildJsonObject {
            put("ok", true)
            put("tools", JsonArray(hits.mapNotNull { id -> ds.firstOrNull { it.id == id } }.map { d ->
                buildJsonObject {
                    put("name", apiName(d.id)); put("what", d.name); put("description", d.description.take(600))
                    put("parameters", compactSchema(d.inputSchema))
                }
            }))
            put("note", if (hits.isEmpty()) "没搜到，换个说法再搜，或用 user.ask 问用户" else "这些工具已经可以直接调用")
        }.toString()
    }

    private fun buildHelpTool(): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", HELP_NAME)
            put("description", "工具说明大多只给了第一句。要用不熟的工具、参数拿不准、或调用报错时，先用它看这几个工具的完整说明和参数（names 填工具名，最多 6 个）。")
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("names", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                })
                put("required", JsonArray(listOf(JsonPrimitive("names"))))
            })
        })
    }

    private fun openGroup(id: String): String {
        val g = ToolGroups.byId(id.trim())
            ?: return failure("unknown_group", "没有这个组。可用：" + ToolGroups.ALL.joinToString("、") { it.id })
        unlocked.add(g.id)
        val lines = offered().filter { it.id !in hiddenNow() && ToolGroups.groupOf(it.id)?.id == g.id }.map { d ->
            val params = (d.inputSchema["properties"] as? JsonObject)?.keys?.joinToString(",") ?: ""
            apiName(d.id) + "(" + params + ") — " + d.description.take(120)
        }
        // 这个组的详细做法（提示词里一开始没放，打开时才给，省 token）
        val how = try { app.fds.Prompts.groupManual(g.id).trim() } catch (e: Throwable) { "" }
        return buildJsonObject {
            put("ok", true)
            put("opened", g.id)
            put("tools", JsonArray(lines.map { JsonPrimitive(it) }))
            if (how.isNotEmpty()) put("how", how)
        }.toString()
    }

    // ===================== 命令（1.9.295，见 docs/COMMAND-LAYER.md）=====================

    /** 命令能做的事里至少有一样对这个智能体开放，才给它这个工具。 */
    private fun commandsOn(): Boolean = hiddenNow().let { hide -> COMMAND_STEPS.any { it !in hide && registry.get(it) != null } }

    private fun buildCommandTool(): JsonObject = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", COMMAND_ID)
            put("description", COMMAND_DESC)
            put("parameters", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("command", buildJsonObject { put("type", "string"); put("description", "一条或几条 fds 命令") }) })
                put("required", JsonArray(listOf(JsonPrimitive("command"))))
            })
        })
    }

    /** 命令只做翻译：每一步都重新走 [execute]，方案契约、权限、弹窗、通知保护、备份和日志与直接调用那个工具完全相同。 */
    private fun runCommand(argText: String): String {
        val args = try { Json.parseToJsonElement(argText.ifBlank { "{}" }) as? JsonObject } catch (e: Exception) { null }
        val text = listOf("command", "cmd", "text").firstNotNullOfOrNull { (args?.get(it) as? JsonPrimitive)?.contentOrNull }
            ?: return failure("invalid_arguments", "fds 工具只有一个参数 command，写要执行的命令，例如 {\"command\":\"fds file ls /sdcard/Download\"}")
        val hints = LinkedHashSet<String>(); val manuals = StringBuilder()
        val (ok, out) = steps(text, "AI 命令：", hints, manuals) { _, _ -> null }
        val all = out + hints.joinToString("") { "\n" + it }
        // 失败也用统一的格式：连着犯同一个错时，外层会提醒换做法
        return (if (ok) all else failure("command_failed", all)) + manuals
    }

    /** 插件的一条命令。和智能体写命令走同一条路，只是不附给 AI 看的细则和提醒。closed 返回理由就是这个插件没有申请这项能力。 */
    internal fun pluginCommand(text: String, closed: (String, JsonObject) -> String?): Pair<Boolean, String> =
        steps(text, "插件命令：", HashSet(), StringBuilder(), closed = closed)

    /** 插件要直接用的一个工具（问用户），同样走 [execute]。 */
    internal fun pluginStep(id: String, args: JsonObject): Pair<Boolean, String> {
        var got: Pair<Boolean, String>? = null
        val out = execute(id, apiName(id), args.toString(), raw = { r, _ -> got = r })
        return got ?: (false to reasonOf(out))
    }

    internal fun pluginTools(): List<app.fds.core.tool.ToolDescriptor> = registry.descriptors()

    /** 插件连续看屏幕时，每换一个应用都按它自己的权限重新判断。 */
    internal fun pluginVerdict(id: String): app.fds.core.cage.CageGate.Decision = rolePin?.let { coordinator.preview(id, it) } ?: app.fds.core.cage.CageGate.Decision(app.fds.core.cage.CageGate.Verdict.DENY, "权限不可用")
    internal fun <T> pluginScope(block: () -> T): T = rolePin?.let { coordinator.asRole(it, block) } ?: block()

    private fun reasonOf(out: String): String = try { ((Json.parseToJsonElement(out) as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull } catch (e: Exception) { null } ?: out.take(300)

    private fun steps(text: String, label: String, hints: MutableSet<String>, manuals: StringBuilder, exact: Boolean = false, closed: (String, JsonObject) -> String?): Pair<Boolean, String> {
        val shown = if (notificationSensitive) "（读过通知，命令不记录）" else text
        onEvent(label + shown.take(300)); term("call", shown.take(600))
        fun step(id: String, a: JsonObject): Pair<Boolean, String> = closed(id, a)?.let { false to it } ?:
            if (registry.get(id) == null || id in hiddenNow()) false to "这项能力（$id）现在没有对你开放。"
            else {
                var got: Pair<Boolean, String>? = null
                val out = execute(id, apiName(id), a.toString(), raw = { r, manual -> got = r; manuals.append(manual) })
                val o = try { Json.parseToJsonElement(out) as? JsonObject } catch (e: Exception) { null }
                (o?.get("fds_hint") as? JsonPrimitive)?.contentOrNull?.let { hints.add(it) }
                (o?.get("fds_time") as? JsonPrimitive)?.contentOrNull?.let { hints.add(it) }
                // 没走到执行就被拦下的，原因在返回的文字里
                got ?: (false to reasonOf(out))
            }
        val cmd = FdsCommand(::step, COMMAND_BUDGET_MS) { System.currentTimeMillis() - waitedAll }
        cmd.local = true; cmd.exact = exact
        cmd.peek = FdsCommand.Port { id, a -> if (closed(id, a) == null) peekTool(id, a) else false to "" }
        cmd.apps = { name ->
            // 查应用名也是一步，和直接调用查应用工具一样过权限；没让查就照实说，不能说成没装
            val (ok, t) = step("device.list_apps", buildJsonObject { put("query", name.take(60)) })
            if (!ok) throw CommandError(t)
            val list = try { Json.parseToJsonElement(t) as? JsonObject } catch (e: Exception) { null }
            val found = (list?.get("apps") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { ((it["label"] as? JsonPrimitive)?.contentOrNull ?: "") to ((it["package"] as? JsonPrimitive)?.contentOrNull ?: "") }.filter { it.second.isNotEmpty() }.distinctBy { it.second }
            app.fds.relay.RelayLogic.matchApps(found, name) { false }
        }
        return cmd.run(text)
    }

    /** 只看不问：要弹窗的一律当作看不了。只给出错提示用，不为这个去打扰用户。 */
    private fun peekTool(id: String, args: JsonObject): Pair<Boolean, String> {
        if (stopped() || notificationSensitive || contract != null || registry.get(id) == null || id in hiddenNow()) return false to ""
        val call = ToolCall(UUID.randomUUID().toString(), id, args)
        return when (val r = rolePin?.let { coordinator.submit(call, it) } ?: coordinator.submit(call)) {
            is ToolResult.Success -> true to r.data.toString()
            is ToolResult.PendingApproval -> { coordinator.deny(call.requestId); false to "" }
            else -> false to ""
        }
    }

    /** raw：命令层要的是工具的原始结果（成功没，数据或原因）；第二个是该附上的细则，由命令层放到最后。 */
    private fun execute(toolId: String?, apiName: String, argText: String, inner: Boolean = false, raw: ((Pair<Boolean, String>, String) -> Unit)? = null): String {
        if (stopped() || rolePin?.chatOnly == true)
            return failure("not_permitted", "角色权限不可用、已撤销或仅对话；未执行工具。")
        if (toolId == null) {
            term("err", "AI 想调用不存在的工具：$apiName " + argText.take(300))
            onEvent("AI 想调用不存在的工具：$apiName")
            return failure("unknown_tool", "unknown tool")
        }
        if (toolId == HELP_ID) {
            val names = try {
                (((Json.parseToJsonElement(if (argText.isBlank()) "{}" else argText) as? JsonObject)?.get("names")) as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            } catch (e: Exception) { emptyList() }
            onEvent("AI 查看工具说明：" + names.joinToString("、"))
            term("call", "tools_help " + names.joinToString("、"))
            return toolHelp(names)
        }
        if (toolId == SEARCH_ID) {
            val q = try { ((Json.parseToJsonElement(if (argText.isBlank()) "{}" else argText) as? JsonObject)?.get("query") as? JsonPrimitive)?.contentOrNull } catch (e: Exception) { null } ?: ""
            onEvent("AI 搜工具：" + q.take(40))
            term("call", "tools_search " + q.take(200))
            return searchTools(q)
        }
        if (toolId == MORE_ID) {
            val g = try { ((Json.parseToJsonElement(if (argText.isBlank()) "{}" else argText) as? JsonObject)?.get("group") as? JsonPrimitive)?.contentOrNull } catch (e: Exception) { null }
            onEvent("AI 请求：打开工具组 " + (g ?: "?"))
            term("call", "打开工具组 " + (g ?: "?"))
            return openGroup(g ?: "")
        }
        if (toolId == COMMAND_ID) return runCommand(argText)
        // 1.9.129：执行契约——正在执行一份方案时，只能做方案里声明过的事（统一工具改写后的那一下不重复计数）
        if (!inner) contract?.let { c ->
            c.check(toolId)?.let { why ->
                term("err", "方案契约拦下：" + toolId + "：" + why)
                onEvent("拦下了方案以外的动作：" + toolId)
                return failure("target_not_allowed", why)
            }
        }
        ToolGroups.groupOf(toolId)?.let { if (it.id != ToolGroups.LEGACY) unlocked.add(it.id) }
        val parsed: JsonObject? = try {
            Json.parseToJsonElement(if (argText.isBlank()) "{}" else argText) as? JsonObject
        } catch (e: Exception) {
            null
        }
        if (parsed == null) {
            term("err", toolId + " 的参数不是 JSON：" + argText.take(300))
            return failure("invalid_arguments", "arguments must be a JSON object")
        }

        if (toolId.startsWith(app.fds.plugin.OwnTools.PREFIX)) {
            val e = owned().firstOrNull { it.id == toolId } ?: return failure("unknown_tool", "这个工具已经被用户关掉或删除了，不要再用。")
            val (id, args) = e.route(parsed); return execute(id, apiName, args.toString(), inner = true, raw = raw)
        }
        // 1.9.53：统一工具（file.* / memory）改写成原来的工具再执行
        if (toolId in Unified.IDS) {
            val routed = try { Unified.route(toolId, parsed).let { r -> app.fds.tools.files.AppDataPath.reroute(r?.first ?: toolId, r?.second ?: parsed) ?: r } } catch (e: app.fds.core.tool.ToolException) {
                term("err", toolId + "：" + e.message)
                return failure(e.code, e.message)
            }
            if (routed != null) return execute(routed.first, apiName, routed.second.toString(), inner = true, raw = raw)
        }
        var released = false
        if (notificationSensitive && !notificationGuard.released) when (app.fds.core.cage.NotificationDelivery.after(toolId, parsed, app.fds.core.cage.NotificationDelivery.keyboardOpen())) {
            app.fds.core.cage.NotificationDelivery.After.DIRECT -> {}
            app.fds.core.cage.NotificationDelivery.After.DENY ->
                return failure("target_not_allowed", "这一轮读过通知或个人信息，不能再用 " + toolId + "。不要换路重试，把已知结果告诉用户。")
            app.fds.core.cage.NotificationDelivery.After.ASK -> {
                val what = if (restrictedApps()) toolId else try { registry.get(toolId)?.describeAction(parsed) } catch (e: Exception) { null } ?: toolId
                val choice = askCarry(toolId, app.fds.core.cage.NotificationDelivery.carryText(what, parsed))
                val ok = choice == 1 || choice == 3
                if (stopped()) return failure("not_permitted", "任务已停止或角色权限已变化；未执行工具。")
                if (!ok) return failure("denied_by_user", "这一轮读过通知或个人信息，用户没有同意 " + toolId + " 使用这些参数。不要换路重试，把已知结果告诉用户。")
                if (choice == 3) notificationGuard.release()
                released = true
            }
        }
        if (toolId == "code.phone") return runPhoneScript(parsed)
        if (toolId == "plan.run") return runPlan(parsed)
        if (toolId == "code.write" || toolId == "code.edit" || toolId == "code.rm") {
            val ps = ((parsed["paths"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()) +
                listOfNotNull((parsed["path"] as? JsonPrimitive)?.contentOrNull)
            ps.firstNotNullOfOrNull { p -> Protect.blocked(p)?.let { p to it } }?.let { (p, why) ->
                term("err", toolId + "：禁区 " + p)
                return failure("protected", p + " 属于禁区（" + why + "），AI 不能改。如果确实需要，停下来告诉用户要改什么、为什么，由用户决定。")
            }
        }
        if (toolId == "code.edit" || toolId == "fs.edit") {
            val p = pathKey((parsed["path"] as? JsonPrimitive)?.contentOrNull)
            // 插件的原文是作者写死的，不是凭印象写的
            if (p.isNotEmpty() && p !in seenPaths && rolePin?.roleId?.startsWith(app.fds.plugin.Plugins.ROLE) != true) {
                term("err", toolId + "：还没读过 " + p)
                return failure("read_first", "还没读过 " + p + "：先用 file.read 看原文，再按原文一字不差地写 old")
            }
        }
        if (screenLock != null && ScreenLock.isScreenTool(toolId) && !screenLock.tryAcquire(owner)) {
            return failure("screen_busy", "屏幕正被另一个帮手使用，先做不需要屏幕的部分，或等它做完。")
        }
        if (!notificationSensitive) try { app.fds.AutoReport.onStep(toolId, parsed) } catch (x: Throwable) { }
        // 读过通知之后，参数里可能带着通知内容，不写进日志
        val logged = if (notificationSensitive) "（读过通知，参数不记录）" else parsed.toString()
        onEvent("AI 请求：$toolId $logged")
        term("call", "$toolId $logged")
        // Bound to the originating local role, not the tab open at approval time.
        if (rolePin != null && (!rolePin.live() || rolePin.chatOnly)) {
            term("err", toolId + "：该智能体为「仅对话」")
            return failure("not_permitted", "该智能体的访问级别为「仅对话」，不能操作设备。如需操作，请用户在「设置 → AI 权限 → 权限管理」中调整。")
        }
        val requestId = UUID.randomUUID().toString()
        val call = ToolCall(requestId, toolId, parsed)
        val deliveryBefore = notificationGuard.before(toolId, parsed)
        val first = rolePin?.let { coordinator.submit(call, it) } ?: coordinator.submit(call)
        var rawResult: ToolResult = if (first is ToolResult.PendingApproval) {
            onEvent("等待你批准：" + first.summary)
            term("wait", "等你批准：" + first.summary)
            val t0 = System.currentTimeMillis()
            var forTask = false
            // 该不该问由 Core 决定，这里只负责去问
            val yes = if (first.cageAsk) {
                when {
                    released && !toolId.startsWith("screen.") && first.grants.isNotEmpty() -> true
                    first.grants.isNotEmpty() && askTask != null -> {
                        rolePin?.let { app.fds.UpgradeHint.asked(app.fds.Principals.localId(it.roleId)) }
                        askTask.invoke(toolId, first.summary, first.grants).let { forTask = it == 2; it == 1 || it == 2 }
                    }
                    else -> askFresh(toolId, first.summary)
                }
            } else
                // 用户刚看着完整参数同意过，不重复问；屏幕操作和必须每次确认的工具仍走原来的检查
                if (released && !toolId.startsWith("screen.") && registry.get(toolId)?.descriptor?.approval != app.fds.core.tool.ApprovalMode.ALWAYS) true
                else if (first.grants.isNotEmpty() && askTask != null) askTask.invoke(toolId, first.summary, first.grants).let { forTask = it == 2; it > 0 }
                else askApproval(toolId, first.summary)
            (System.currentTimeMillis() - t0).let { waitedMs += it; waitedAll += it }
            // 1.9.45：「本任务不再问」时是自动同意的，日志里说清楚，不算“等你批准”
            if (yes && System.currentTimeMillis() - t0 < 400) onEvent("已自动同意（不用你点）")
            if (yes && !stopped()) (if (forTask) coordinator.approveForTask(requestId) else coordinator.approve(requestId)) else coordinator.deny(requestId)
        } else {
            first
        }
        (rawResult as? ToolResult.Success)?.takeIf { toolId == "code.exec" }?.let { app.fds.tools.device.FdsScript.take(it.data) }?.let { rawResult = runFdsCode(requestId, it) }
        val done = rawResult
        val result = if (done is ToolResult.Success)
            done.copy(data = notificationGuard.filter(toolId, parsed, done.data, deliveryBefore))
        else done
        onEvent("$toolId → " + outcomeText(result))
        try {
            // Describers can inspect a live window or a shared node cache. A denied
            // restricted call must not invoke one after the Coordinator refuses it.
            val what = if (restrictedApps()) toolId else registry.get(toolId)?.describeAction(parsed) ?: toolId
            if (!notificationSensitive) onStep(what.take(100) + " → " + humanOutcome(result))
        } catch (e: Exception) {
        }
        if (result is ToolResult.Success) {
            if (!notificationSensitive) try { app.fds.TaskOutputs.onTool(toolId, parsed, resultToJson(result)) } catch (e: Throwable) { }
            if (toolId in setOf("code.read", "code.write", "code.edit", "fs.read", "fs.write", "fs.edit", "doc.read", "file.inspect"))
                pathKey((parsed["path"] as? JsonPrimitive)?.contentOrNull).takeIf { it.isNotEmpty() }?.let { seenPaths.add(it) }
            if (toolId == "perm.request") try {
                val en = Regex("\"enabled\"\\s*:\\s*\"([^\"]*)\"").find(resultToJson(result).toString())?.groupValues?.get(1) ?: ""
                val pre = app.fds.tools.user.PermSwitches.prefixesFor(en)
                for (d in registry.descriptors()) if (pre.any { d.id.startsWith(it) }) reopened.add(d.id)
            } catch (e: Throwable) { }
        }
        if (recorded.size < 60) recorded.add(Triple(toolId, parsed, result is ToolResult.Success))
        if (actions.size < 40) {
            val argsBrief = if (parsed.isEmpty()) "" else " " + parsed.toString().take(80)
            actions.add(toolId + argsBrief + " → " + outcomeText(result))
        }
        val wsHint = if (result is ToolResult.Success) null else wsPathHint(toolId,
            ((parsed["path"] ?: parsed["from"]) as? JsonPrimitive)?.contentOrNull.orEmpty())
        // 1.9.113：第一次用到某类工具时，把提示词里只留了一行目录的细则全文附在结果后面
        val manual = try { app.fds.Manuals.forTool(toolId, parsed.toString(), shownManuals, systemPrompt) } catch (e: Throwable) { "" }
        if (raw != null) {
            raw(when (result) { is ToolResult.Success -> true to result.data.toString(); is ToolResult.Failure -> false to result.message; is ToolResult.Denied -> false to DENIED_TEXT; else -> false to outcomeText(result) }, manual)
            val plain = withTime(afterAction(toolId, parsed, resultToJson(result)))
            term(if (result is ToolResult.Success) "ok" else "err", if (notificationSensitive) "通知相关结果已隐藏" else plain)
            return plain
        }
        if (manual.isNotEmpty()) term("sys", "附上细则：" + Regex("【细则·([^】]+)】").findAll(manual).joinToString("、") { it.groupValues[1] })
        val finalOut = withTime(afterAction(toolId, parsed, resultToJson(result))) + (wsHint?.let { "\n" + it } ?: "") + manual
        term(if (result is ToolResult.Success) "ok" else "err", if (notificationSensitive) "通知相关结果已隐藏" else finalOut)
        return finalOut
    }

    /** 写进 AI 终端（只读的过程记录）。帮手的行会带上它的名字。 */
    private fun term(kind: String, text: String) {
        try { app.fds.AiTerminal.add(kind, text, owner) } catch (x: Throwable) { }
    }

    /** 时间观念：任务做了一分半钟以上，每隔一分半钟在工具结果里写一句“现在几点、已经做了多久”。 */
    private fun withTime(out: String): String {
        val now = System.currentTimeMillis()
        if (startedAt == 0L || now - lastTimeNote < 90_000L) return out
        lastTimeNote = now
        val obj = try { Json.parseToJsonElement(out) as? JsonObject } catch (e: Exception) { null } ?: return out
        val c = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val hm = String.format(java.util.Locale.US, "%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
        return JsonObject(obj + ("fds_time" to JsonPrimitive("现在 " + hm + "，这个任务已经做了 " + app.fds.TimeSense.span(now - startedAt)))).toString()
    }

    /** 看动作的真实反馈：没反应就记下来；原地打转时在结果里加一句 fds_hint，让 AI 换办法。 */
    private fun afterAction(toolId: String, args: JsonObject, out: String): String {
        if (toolId in LOOK_TOOLS) {
            unverified = null
            stuck.reset()
            return out
        }
        if (toolId !in ACTION_TOOLS) return out
        val noChange = out.contains("\"screen_changed\":false") ||
            (toolId == "device.open_app" && out.contains("\"verified\":false"))
        unverified = if (noChange) toolId else null
        val hint = stuck.note(toolId + args.toString(), noChange) ?: return out
        val obj = try { Json.parseToJsonElement(out) as? JsonObject } catch (e: Exception) { null } ?: return out
        return JsonObject(obj + ("fds_hint" to JsonPrimitive(hint))).toString()
    }

    /**
     * 手机脚本：先请用户确认整段脚本，再直接运行（不经过协调器，避免脚本里的工具调用和它互相等锁）。
     * 脚本里每一步仍然走 execute()：同样的权限、确认、屏幕占用检查，同样记进任务进度。
     */
    /** 1.9.119：按计划操作手机——计划里每一步都用本循环的 execute 执行（安全闸、批准、日志照旧）。 */
    // ===================== 运行时 v3（1.9.129）=====================
    // 模型只交一份完整方案；FDS 先做静态检查、给用户看方案、按契约执行（每一下仍过硬禁令/批准/备份/审计）、自己验收。
    // 失败只把错误发回去要修正方案；结果不确定或被拦下时不重做，停下来告诉用户。

    @Volatile private var contract: app.fds.core.runtime.Contract? = null

    /** D03：已经开始真实提交；之后出任何异常都不允许退回老办法续跑。 */
    @Volatile private var v3Committing = false

    /** 上一次 v3 的度量（给日志和验收套件用）。 */
    var v3Stats: String = ""
        private set

    private fun v3Known(): Set<String> = offered().filter { it.id !in hiddenNow() }.map { it.id }.toSet()

    private fun v3Catalog(): List<String> = offered()
        .filter { d -> d.id !in hiddenNow() && d.id != "plan.run" && d.id != "code.exec" && (ToolGroups.groupOf(d.id)?.id?.let { it in unlocked } ?: true) }
        .sortedBy { if (it.id in FULL_PLAN) -2 else ToolGroups.order(it.id) }
        .map { d ->
            val props = ((d.inputSchema["properties"] as? JsonObject)?.keys ?: emptySet()).joinToString(",")
            (if (d.readOnly) "[只读] " else "") + d.id + " — " + (if (d.id in FULL_PLAN) d.description else shortDesc(d.description).take(70)) + (if (props.isNotEmpty()) "（" + props + "）" else "")
        }

    private fun worldActing(ids: Collection<String>): List<String> = ids.filter { id ->
        val d = offered().firstOrNull { it.id == id }
        d != null && !d.readOnly && id !in app.fds.core.runtime.Contract.SCRIPT_BASE
    }

    /** 可视化：把方案说成人话，执行前给用户看。 */
    private fun showPlan(e: app.fds.core.runtime.Envelope, problems: List<String>) {
        val lines = ArrayList<String>()
        lines.add("【方案】" + e.summary.ifBlank { goalText.take(40) })
        when (e.kind) {
            "script" -> lines.add("做法：在工作区运行一段 Python（" + e.code.lines().size + " 行），改文件前自动备份")
            "plan" -> e.steps.forEachIndexed { i, st ->
                val o = st as? JsonObject
                val op = (o?.get("do") as? JsonPrimitive)?.contentOrNull ?: "?"
                val t = listOf("app", "text", "tool", "keys", "pattern").firstNotNullOfOrNull { k -> o?.get(k)?.toString()?.trim('"')?.takeIf { it.isNotBlank() } } ?: ""
                if (i < 12) lines.add("  " + (i + 1) + ". " + op + " " + t.take(40))
            }
            "answer" -> lines.add("做法：直接回答，不动手")
        }
        if (e.outputs.isNotEmpty()) lines.add("会生成：" + e.outputs.joinToString("、").take(200))
        val acting = worldActing(e.tools + (if (e.kind == "plan") app.fds.core.runtime.Envelopes.stepTools(e.steps) else emptySet()))
        if (acting.isNotEmpty()) lines.add("会动手机：" + acting.joinToString("、").take(200) + "（每一下照样要过安全检查）")
        if (problems.isNotEmpty()) lines.add("✗ 方案不合格，没有执行：" + problems.joinToString("；").take(200))
        val text = lines.joinToString("\n")
        onEvent(text)
        term("plan", text)
    }

    private fun planKind(out: String): String? = try {
        val top = Json.parseToJsonElement(out.substringBefore("\n【")) as? JsonObject
        ((top?.get("data") as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull
    } catch (e: Exception) { null }

    /** 给用户看的原因：只说停在哪、为什么。完整结果在终端里。 */
    private fun stopReason(out: String): String = try {
        val top = Json.parseToJsonElement(out.substringBefore("\n【")) as JsonObject; val d = top["data"] as? JsonObject
        fun s(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val why = s(d, "why").ifEmpty { s(top, "message") }.ifEmpty { s(d, "error") }
        if (why.isEmpty()) "执行结果：" + out.take(600) else (if (s(d, "failed_step").isEmpty()) "" else "停在第 " + s(d, "failed_step") + " 步。") + "原因：" + why.take(400)
    } catch (_: Exception) { "执行结果：" + out.take(600) }

    private fun stoppedByGuard(out: String): Boolean =
        listOf("denied_by_user", "target_not_allowed", "cancelled", "pending_approval", "硬禁令").any { out.contains(it) }

    private fun runV3(goal: String, fallback: MutableList<JsonElement>): String? {
        v3Committing = false
        val t0 = System.currentTimeMillis()
        // 1.9.137：「撤回刚才的整理」是内核的事，不问 AI：直接按账本撤回，如实报告撤了几条
        if (isUndoRequest(goalText)) {
            val host = programHost
            // C07：撤回也是一次改动，先问你（内核写的说明），同意了才做
            val ok = host != null && try { askApproval("files.undo_last", "把最近一次按清单整理的文件恢复原样：挪走的挪回来、新建的删掉、进回收站的放回去；之后被你改过的文件会跳过。") } catch (e: Exception) { false }
            if (host != null && !ok) return "你没有同意撤回，什么都没动。"
            val r = if (!ok) null else try { host?.undoLast() } catch (e: Exception) { onEvent("撤回出错：" + (e.message ?: "").take(60)); null }
            if (host != null) {
                v3Stats = "v3 内核撤回 · 问 AI 0 次"
                term("sys", v3Stats)
                if (r == null) return "没有可以撤回的文件整理（最近没有按清单改过文件，或者已经撤回过了）。如果是更早的改动，去「记录 → 撤回改动」里找。"
                val (n, problems) = r
                return "已按账本撤回 " + n + " 条改动，文件回到了整理前的样子。" +
                    (if (problems.isEmpty()) "" else "\n没撤成的 " + problems.size + " 条：" + problems.take(5).joinToString("；"))
            }
        }
        val known = v3Known()
        val lines = v3Catalog()
        val shown = HashSet<String>()
        val man = StringBuilder()
        for (l in lines) {
            if (man.length > 2500) break
            val m = try { app.fds.Manuals.forTool(l.removePrefix("[只读] ").substringBefore(" — "), goal.take(300), shown, "") } catch (e: Throwable) { "" }
            if (m.isNotBlank()) man.append(m.trim()).append('\n')
        }
        val sys = app.fds.core.runtime.V3Prompt.build(app.fds.core.runtime.V3Prompt.catalog(lines), man.toString())
        val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", java.util.Locale.CHINA).format(java.util.Date())
        val msgs = mutableListOf<JsonElement>(message("system", sys), message("user", "（现在是 $now）\n" + goal))
        val tools = JsonArray(listOf(app.fds.core.runtime.Envelopes.tool()))
        onEvent("新流程：问 AI 要一份完整方案（发送约 " + sys.length + " 字，目录 " + lines.size + " 个工具）")
        term("sys", "v3 提示词 " + sys.length + " 字 · 目录 " + lines.size + " 个工具")
        var lastOut = ""
        var repairs = 0
        var triedProgram = false
        fun stats(result: String) { v3Stats = "v3 " + result + " · 问 AI " + asked + " 次 · 修正 " + repairs + " 次 · 发送 " + sys.length + " 字 · " + ((System.currentTimeMillis() - t0) / 1000) + " 秒"; term("sys", v3Stats) }
        for (round in 0..4) {
            waitIfPaused()
            if (isCancelled()) return "已停止"
            // 1.9.196：完整方案只给一次修正机会。连着失败三次再一步步做，简单任务白白多花三轮；一步步做反而更快
            if (repairs > 1) break
            asked++
            onEvent("第 $asked 次问 AI（要完整方案）")
            // 1.9.133：服务商太忙（429/5xx）、网络抖动就等一会儿再问，不再一失败就退回老办法
            var reply: JsonObject? = null
            for (attempt in 0..4) {
                try { reply = notificationGuard.sending { backend.complete(JsonArray(msgs), tools) }; break } catch (e: Exception) {
                    if (isCancelled()) return "已停止"
                    if (isTransient(e) && attempt < 4) {
                        val wait = 5L shl attempt
                        onEvent("服务商太忙，" + wait + " 秒后再问（" + (attempt + 1) + "/4）")
                        val until = System.currentTimeMillis() + wait * 1000
                        while (System.currentTimeMillis() < until) { if (isCancelled()) return "已停止"; try { Thread.sleep(100) } catch (x: InterruptedException) { return "已停止" } }
                        continue
                    }
                    onEvent("问 AI 没成功：" + (e.message ?: "").take(60)); stats("失败（请求失败）")
                    return "这次没做成：连不上 AI 服务（" + (e.message ?: "").take(80) + "）。什么都没改，过一会儿再试一次。"
                }
            }
            if (reply == null) return "已停止"
            val got = app.fds.core.runtime.Envelopes.fromMessage(reply)
            if (got == null) {
                val text = (reply["content"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                if (app.fds.core.runtime.V3Prompt.STEPS in text) { stats("改成一步步做"); return null }
                if (round == 0 && (reply["tool_calls"] as? JsonArray).isNullOrEmpty() && text.isNotBlank() && !text.contains("<tool_call")) {
                    stats("直接回答"); return text
                }
                onEvent("AI 没按格式交方案，改用老办法"); stats("降级（格式）"); return null
            }
            val (env, callId) = got
            msgs.add(reply)
            fun feedback(t: String) {
                msgs.add(if (callId != null) buildJsonObject { put("role", "tool"); put("tool_call_id", callId); put("content", t) } else message("user", t))
            }
            val problems = app.fds.core.runtime.Envelopes.lint(env, known).toMutableList()
            // 1.9.133：改手机文件只有一条路（程序→预演→清单→批准），计划里不许直接调会改文件的工具
            if (env.kind == "plan" || env.kind == "script") {
                val writers = (if (env.kind == "plan") app.fds.core.runtime.Envelopes.stepTools(env.steps) else env.tools.toSet()).filter { id ->
                    (id.startsWith("fs.") || id.startsWith("file.") || id.startsWith("ws.")) && registry.descriptors().firstOrNull { it.id == id }?.readOnly != true
                }
                if (writers.isNotEmpty()) problems.add("不能用 " + writers.joinToString("、") + " 改手机文件：改、挪、删手机存储里的文件一律用 kind=program（from phone import files）")
            }
            if (env.kind == "program") {
                triedProgram = true
                if (restrictedApps()) problems.add("当前角色设置了应用拒绝项；旧程序预演尚未隔离应用来源，不能运行。")
            }
            showPlan(env, problems)
            if (problems.isNotEmpty()) { repairs++; feedback(app.fds.core.runtime.V3Prompt.repair(problems, "")); continue }
            if (env.kind == "answer" && app.fds.core.runtime.V3Prompt.STEPS in env.answer) { stats("改成一步步做"); return null }
            if (env.kind == "answer") { stats("直接回答"); return env.answer.trim() }
            if (env.kind == "program") {
                val host = programHost
                if (host == null) { repairs++; feedback(app.fds.core.runtime.V3Prompt.repair(listOf("这里不能运行 kind=program，改用 plan"), "")); continue }
                onEvent("预演程序：在虚拟副本上跑，不动真文件")
                term("call", "program 预演\n" + env.code.take(3000))
                val dr = try { host.dryRun(env.code, isCancelled) } catch (e: Exception) {
                    app.fds.core.kernel.fs.ProgramHost.DryRun(null, "", (e.message ?: e.javaClass.simpleName).take(300), emptyList())
                }
                if (isCancelled()) return "已停止"
                val m = dr.manifest
                if (m == null || dr.problems.isNotEmpty()) {
                    val probs = if (m == null) listOf("程序预演出错：" + dr.error.take(800)) else dr.problems
                    lastOut = dr.error + "\n" + dr.output
                    repairs++
                    onEvent("预演没通过，只把错误发给 AI 修正（第 $repairs 次）")
                    // D05：预演读的是真实文件，程序输出可能带着文件内容；修正时只发错误和问题，不发输出
                    feedback(app.fds.core.runtime.V3Prompt.repair(probs, ""))
                    continue
                }
                // 清单是空的：由 FDS 先说清「一个文件都没改」，免得 AI 的话让人以为做了什么
                if (m.ops.isEmpty()) {
                // 1.9.193：程序没改任何文件时，FDS 不替 AI 交差。把程序的输出交回 AI，由它决定回答、继续还是问用户。
                stats("程序没有改动，交回 AI")
                onEvent("预演程序没有改动文件，输出交回 AI 继续")
                throw IllegalStateException("你的程序跑完了，没有改动任何文件。输出：\n" + dr.output.trim().take(2000) +
                    "\n预演程序只看得到本次授权的文件夹；要找的东西不在里面就用 fs.search / fs.list（名字可能带空格）。")
            }
                val card = host.card(m)
                onEvent("【变更清单】\n" + card)
                term("plan", card)
                val approvedFp = m.fingerprint   // 批准绑定的就是用户看到的这一份
                val pin = host.pin()             // 1.9.142：展示审批前固定任务句柄和停止代数
                val yes = try { askApproval("phone.files", card) } catch (e: Exception) { false }
                if (!yes) { stats("没有批准"); return "你没有批准这份变更清单，什么都没改。\n\n" + card }
                if (stopped()) return stopWords()
                v3Committing = true   // D03：从这里起可能已有真实改动，出错也不能再退回老办法
                // 1.9.139：批准→统一授权库签发并消费一张只绑定这份清单的提交许可；拿不到就不执行
                if (m.fingerprint != approvedFp) return "清单在批准后变了，没有执行。"
                val permit = host.authorize(m, pin)
                if (permit == null) { stats("没拿到授权"); return "没能拿到执行授权（任务已结束、被停止或超时），什么都没改。" }
                val r = host.apply(m, permit, ::stopped)
                stats(if (r.ok) "成功" else "执行中停下")
                val head = if (r.ok) "已按你批准的清单做完 " + r.done + " 条变更（想恢复可以说「撤回刚才的整理」）。"
                    else "做了 " + r.done + " 条后停下：" + r.why + "（已做的可以撤回）。"
                return head + (if (dr.output.isNotBlank()) "\n\n" + dr.output.trim().take(1500) else "")
            }
            val c = app.fds.core.runtime.Contract.of(env, known, seconds = maxSeconds.coerceAtMost(900))
            term("plan", "契约 " + c.fingerprint + "：可用 " + c.allowed.joinToString(",") + " · 最多 " + c.maxCalls + " 次")
            contract = c
            val began = System.currentTimeMillis()
            // 1.9.192：终端透明——执行前把 AI 写的完整方案打出来（脚本全文 / 计划每一步），用户看得到它打算怎么做
            try {
                if (env.kind == "script") term("plan", "AI 写的脚本（全文）：\n" + env.code.take(6000))
                else term("plan", "AI 的计划：\n" + env.steps.toString().take(6000))
            } catch (e: Throwable) { }
            val out = try {
                if (env.kind == "script") execute("code.exec", apiName("code.exec"), buildJsonObject { put("code", env.code) }.toString())
                else runPlan(buildJsonObject { put("goal", goalText.take(200)); put("steps", env.steps); put("answer", env.answer) })
            } finally { contract = null }
            lastOut = out
            if (isCancelled()) return "已停止"
            val acc = app.fds.core.runtime.Acceptance.check(workspaceRoot(), env.outputs, began)
            val delivered = if (env.kind == "script") deliveryOf(out) else planAnswerOf(out)
            if (delivered != null && acc.ok) {
                // 1.9.192：做没做完由 AI 和用户决定，FDS 不替他们收工。计划跑完把结果交回 AI，由它决定交付还是继续。
                onEvent("方案跑完了" + (if (acc.items.isNotEmpty()) "，FDS 检查了 " + acc.items.size + " 个文件" else "") + "，结果交回 AI")
                stats("方案跑完，交回 AI")
                fallback.add(message("user", "【FDS】你的方案已经跑完，执行结果如下。answer 是你执行前写的，和 results 不一致时以 results 为准。用户要的事都做完了就直接给用户最终回答；还没做完就接着用工具做；需要用户拿主意就用 ask_user 问。\n" +
                    out.take(3000) + (if (acc.items.isNotEmpty()) "\n【FDS 检查】\n" + acc.summary() else "")))
                return null
            }
            // 被拦、被拒、结果不确定：不重做，停下来让人决定
            val pk = if (env.kind == "plan") planKind(out) else null
            // 权限申请没有通过：原因交给 AI，由它改正后再申请、逐步做，或如实告诉用户；事先写好的答复作废
            if (pk == "refused") {
                onEvent("权限申请没有通过，结果交回 AI")
                stats("申请没有通过，交回 AI")
                fallback.add(message("user", "【FDS】你的方案停在权限申请这一步，后面的步骤都没有执行，你事先写好的答复作废。结果：\n" + out.take(1500) +
                    "\n说明里写着「没有弹窗」的，是申请写得不对，可以改正后再申请一次；用户没有同意的，不要再申请，改为逐步操作或直接问用户。告诉用户时以这里的结果为准，不要说已经申请成功，也不要说还会弹窗。"))
                return null
            }
            val risky = env.kind == "script" && worldActing(env.tools).isNotEmpty()
            // 脚本语法错：一行都没跑，没有副作用，可以放心让 AI 修
            val nothingRan = Regex("SyntaxError|IndentationError|TabError").containsMatchIn(out)
            if (stoppedByGuard(out) || pk == "denied" || (!nothingRan && (pk == "unknown" || risky))) {
                stats("停下（被拦或结果不确定）")
                return "这份方案没有做完，FDS 已停下，没有自动重做（" +
                    (if (stoppedByGuard(out) || pk == "denied") "有动作被安全检查拦下或被你拒绝" else "有的动作做没做成不确定，重做可能做两遍") +
                    "）。\n" + stopReason(out) + (if (acc.items.isNotEmpty()) "\n\n【FDS 检查】\n" + acc.summary() else "") +
                    "\n要继续的话，告诉我怎么做。"
            }
            val probs = ArrayList<String>()
            if (delivered == null) probs.add(if (env.kind == "script") "脚本运行出错，或没有在全部检查通过后打印【交付】" else "计划没有做完")
            probs.addAll(acc.problems)
            run {
                repairs++
                onEvent("方案没成功，只把错误发给 AI 修正（第 $repairs 次）")
                feedback(app.fds.core.runtime.V3Prompt.repair(probs, out))
            }
        }
        if (triedProgram) {
            // 改文件的任务不退回老办法：老办法绕过了变更清单和批准
            stats("失败（程序修正后仍不通过）")
            return "这次没做成：AI 写的整理程序试了 3 次都没通过预演，什么文件都没改。\n最后一次的问题：" + lastOut.take(400)
        }
        stats("降级（修正后仍失败）")
        onEvent("完整方案试了 3 次没成，改用一步一步的老办法接着做")
        fallback.add(message("user", "【FDS】已经按完整方案试了 3 次没有成功，最后一次的结果：" + lastOut.take(1500) + "\n从现在的状态接着做，已经成功的步骤不要重做。"))
        return null
    }

    private fun runPlan(args: JsonObject, initVars: Map<String, String> = emptyMap()): String {
        val goal = (args["goal"] as? JsonPrimitive)?.contentOrNull ?: ""
        onEvent("AI 请求：plan.run " + goal.take(60))
        term("call", "plan.run\n" + args.toString().take(3000))
        val runner = app.fds.core.plan.PlanRunner(
            call = { id, a ->
                waitIfPaused()
                if (isCancelled()) failure("cancelled", "用户终止了任务") else execute(id, apiName(id), a.toString())
            },
            isCancelled = isCancelled,
            onStep = { onEvent(it) },
            initVars = initVars
        )
        val r = try { runner.run(args) } catch (e: Exception) {
            buildJsonObject { put("ok", false); put("why", "计划没能运行：" + (e.message ?: e.javaClass.simpleName).take(120)) }
        }
        val ok = (r["ok"] as? JsonPrimitive)?.contentOrNull == "true"
        val failed = (r["failed_step"] as? JsonPrimitive)?.contentOrNull
        val why = (r["why"] as? JsonPrimitive)?.contentOrNull ?: ""
        onEvent("plan.run → " + (if (ok) "成功：计划做完了" else "失败：第 " + (failed ?: "?") + " 步" + (if (why.isNotEmpty()) "（" + why.take(60) + "）" else "")))
        try { onStep("按计划操作手机（" + goal.take(40) + "） → " + (if (ok) "完成" else "没成")) } catch (e: Exception) { }
        if (actions.size < 40) actions.add("plan.run " + goal.take(40) + " → " + (if (ok) "成功" else "失败"))
        val out = buildJsonObject { put("ok", ok); put("data", r) }.toString()
        term(if (ok) "ok" else "err", "plan.run → " + r.toString().take(2000))
        // 1.9.122：计划做成了，模型顺带给的技能校验通过就收进技能库（下次同类的话不问 AI）
        // 1.9.123：模型没给 skill 就由 FDS 自己提炼（原话里的数字变成空位）
        if (!notificationSensitive && ok && initVars.isEmpty()) ((args["skill"] as? JsonObject) ?: try { app.fds.core.plan.Skills.autoSpec(goalText, args) } catch (e: Throwable) { null })?.let { spec ->
            try {
                val problem = app.fds.core.plan.Skills.check(spec, goalText)
                if (problem == null) {
                    val list = app.fds.core.plan.Skills.load(skillsLoad())
                    app.fds.core.plan.Skills.add(list, spec, goalText)
                    skillsSave(app.fds.core.plan.Skills.save(list))
                    onEvent("学会了一个技能：下次同类的事不用再问 AI")
                } else onEvent("这次的技能没收下：" + problem)
            } catch (e: Throwable) { }
        }
        return out
    }

    private fun scriptAllowed(args: JsonObject): Boolean {
        val ctx = app.fds.TaskOutputs.ctx ?: return false
        val pin = rolePin ?: return false
        val d = registry.get("code.phone")?.descriptor ?: return false
        val id = app.fds.Principals.localId(pin.roleId)
        if (!pin.live() || notificationSensitive) return false
        return app.fds.CageRuntime.decide(ctx, id, pin, d, args).verdict !=
            app.fds.core.cage.CageGate.Verdict.DENY
    }

    private fun runPhoneScript(args: JsonObject): String {
        // This legacy direct entry point does not go through RequestCoordinator.
        if (stopped() || restrictedApps() || !scriptAllowed(args))
            return failure("target_not_allowed", "当前角色不能运行旧手机脚本；请改用已授权的结构化工具。")
        val tool = registry.get("code.phone")
        val runner = tool as? ScriptCapable ?: return failure("unknown_tool", "这个版本没有手机脚本")
        val purpose = (args["purpose"] as? JsonPrimitive)?.contentOrNull ?: ""
        val code = runner.resolveCode(args)
        if (code.isBlank()) return failure("invalid_arguments", "没有脚本内容：给 code，或给工作区里已有脚本的 path")
        if (code.length > 6000) return failure("invalid_arguments", "脚本太长（最多 6000 字），拆成几段")
        val summary = tool?.describeAction(args) ?: "运行手机脚本"
        onEvent("AI 请求：code.phone " + purpose)
        term("call", "code.phone（" + purpose + "）\n" + code)
        onEvent("等待你批准：" + summary)
        term("wait", "等你批准：" + summary)
        if (!askFresh("code.phone", summary)) {
            onEvent("code.phone → 已拒绝")
            term("err", "code.phone → 你拒绝了")
            return buildJsonObject { put("ok", false); put("code", "denied_by_user") }.toString()
        }
        if (stopped() || restrictedApps() || !scriptAllowed(args))
            return failure("target_not_allowed", "角色权限已变化，未运行脚本。")
        var n = 0
        val r = try {
            runner.runScript(args, { id, a ->
                waitIfPaused()
                if (isCancelled()) {
                    failure("cancelled", "用户终止了任务")
                } else if (id == "__say") {
                    onEvent("脚本：" + ((a["text"] as? JsonPrimitive)?.contentOrNull ?: ""))
                    buildJsonObject { put("ok", true); put("data", buildJsonObject { }) }.toString()
                } else {
                    n++
                    onEvent("脚本第 " + n + " 步")
                    val output = if (id == "__fds") steps((a["command"] as? JsonPrimitive)?.contentOrNull.orEmpty(), "脚本命令：", HashSet(), StringBuilder(), exact = true) { _, _ -> null }
                        .let { (ok, t) -> if (ok) buildJsonObject { put("ok", true); put("data", buildJsonObject { put("text", t) }) }.toString() else failure("command_failed", t) }
                        else execute(id, "", a.toString())
                    if (notificationSensitive) failure("not_permitted", "敏感结果不能交给共用脚本") else output
                }
            }, isCancelled)
        } catch (e: Exception) {
            buildJsonObject { put("ok", false); put("error", "脚本没能运行：" + (e.message ?: e.javaClass.simpleName).take(120)) }
        }
        val ok = (r["ok"] as? JsonPrimitive)?.contentOrNull == "true"
        val where = (r["where"] as? JsonPrimitive)?.contentOrNull
        val err = (r["error"] as? JsonPrimitive)?.contentOrNull
        term(if (ok) "ok" else "err", "code.phone → " + r.toString())
        onEvent("code.phone → " + (if (ok) "成功：脚本做了 $n 步" else "失败（script_error）：" + (err ?: "未知") + (if (where != null) "，在 $where" else "")))
        try { onStep("运行手机脚本（" + purpose.take(40) + "） → " + (if (ok) "完成" else "没成功")) } catch (e: Exception) { }
        if (actions.size < 20) actions.add("code.phone " + purpose.take(40) + " → " + (if (ok) "成功" else "失败"))
        return buildJsonObject { put("ok", ok); put("data", r) }.toString()
    }

    /** 代码里写了 import fds：代码本身已经过了 Core，这里在 Core 外面运行，每一步再各自走 [execute]。 */
    private fun runFdsCode(requestId: String, job: app.fds.tools.device.FdsScript.Job): ToolResult {
        val tool = registry.get("code.exec") as? app.fds.tools.device.FdsScript.Runner ?: return ToolResult.Failure(requestId, "execution_failed", "这里不能运行带 import fds 的代码")
        var n = 0
        val t0 = System.currentTimeMillis(); val waited = waitedAll
        return try {
            ToolResult.Success(requestId, tool.runFds(job, CODE_TOTAL_MS, object : app.fds.tools.device.FdsScript.Host {
                private fun <T> each(block: () -> T): T { waitIfPaused(); n++; return block() }
                private fun safe(r: Pair<Boolean, String>) = if (notificationSensitive) false to "读到了通知或个人信息，不能交给代码处理。直接用 fds 命令看。" else r
                override fun command(text: String) = each { safe(steps(text, "代码里的命令：", HashSet(), StringBuilder(), exact = true) { _, _ -> null }) }
                override fun tool(id: String, args: JsonObject) = each { safe(if (registry.get(id) == null || id in hiddenNow()) false to "这项能力（$id）现在没有对你开放。" else pluginStep(id, args)) }
                override fun say(text: String) = onEvent("代码：$text")
                override fun stopped() = isCancelled() || this@AgentLoop.stopped()
            }))
        } catch (e: app.fds.core.tool.ToolException) { ToolResult.Failure(requestId, e.code, e.message.orEmpty()) }
        finally { onEvent("代码做了 $n 步手机操作，用了 ${(System.currentTimeMillis() - t0 - (waitedAll - waited)) / 1000} 秒") }
    }

    /** 界面上“正在等谁回复”的名字。 */
    private fun waitLabel(): String = when (backend) {
        is DeepSeekBackend, is AnthropicBackend -> "云端 AI"
        else -> "AI"
    }

    /** 只有“再试一次可能就好了”的错误才自动重试：超时、断网、限流、服务器繁忙。 */
    private fun isTransient(e: Exception): Boolean {
        if (e is java.net.SocketTimeoutException || e is java.net.UnknownHostException || e is java.net.ConnectException) return true
        val m = e.message ?: return false
        return m.contains("（429）") || m.contains("（529）") || Regex("（5\\d\\d）").containsMatchIn(m)
    }

    /** 把失败原因翻成人话；网络类的错误明确说是网络问题。 */
    private fun explainFailure(e: Exception?): String = when {
        e is java.net.UnknownHostException || e is java.net.ConnectException -> "手机现在连不上网，请检查网络或 Wi-Fi 后再试。"
        e is java.net.SocketTimeoutException -> "等 AI 回复等太久了，网络可能太慢，稍后再试。"
        else -> e?.message ?: "未知错误"
    }

    private fun humanOutcome(result: ToolResult): String = when (result) {
        is ToolResult.Success -> "完成"
        is ToolResult.Failure -> "没成功（" + result.message.take(40) + "）"
        is ToolResult.PendingApproval -> "等待你批准"
        is ToolResult.Denied -> "你拒绝了"
    }

    /** 1.9.115：一个工具包全部工具说明的字数（预选时算预算用）。 */
    private fun groupCost(gid: String): Int = offered().filter { it.id !in hiddenNow() && ToolGroups.groupOf(it.id)?.id == gid }
        .sumOf { 60 + shortDesc(it.description).length + compactSchema(it.inputSchema).toString().length }

    private fun buildTools(): JsonArray {
        val all = offered()
        val visible = all.filter { d ->
            d.id !in hiddenNow() && (ToolGroups.groupOf(d.id)?.id?.let { it in unlocked } ?: true)
        }.sortedBy { ToolGroups.order(it.id) }  // 1.9.115：核心在前、包按固定顺序在后，中途开包只加在末尾，前面的缓存不失效
        val list = visible.map { d ->
            buildJsonObject {
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", apiName(d.id))
                    put("description", if (d.id in FULL_DESC) d.description else shortDesc(d.description))
                    put("parameters", compactSchema(d.inputSchema))
                })
            }
        }.toMutableList()
        // 还有没打开、并且这次真的有可用工具的组，才放“打开更多工具”
        val locked = ToolGroups.ALL.filter { g ->
            g.id !in unlocked && all.any { it.id !in hiddenNow() && ToolGroups.groupOf(it.id)?.id == g.id }
        }
        if (locked.isNotEmpty()) list.add(buildMoreTool(locked))
        list.add(buildHelpTool())
        list.add(buildSearchTool())
        if (commandsOn()) list.add(0, buildCommandTool())
        return JsonArray(list)
    }

    private fun message(role: String, content: String): JsonObject = buildJsonObject {
        put("role", role)
        put("content", content)
    }

    private fun failure(code: String, message: String): String = buildJsonObject {
        put("ok", false)
        put("code", code)
        put("message", message)
    }.toString()

    companion object {
        /** “过程”里她说的话的前缀（对话页据此区分“说的话”和“做的事”）。 */
        const val THOUGHT = "💬 "
        const val MORE_ID = "tools.more"
        const val MORE_NAME = "tools_more"
        const val HELP_ID = "tools.help"
        const val COMMAND_ID = "fds"
        /** 手机里没有中转站的时间限制，但也不能一口气做太久不回来。 */
        private const val COMMAND_BUDGET_MS = 300_000L
        /** 带 import fds 的代码最多跑这么久，等用户点弹窗的时间也算在内。 */
        private const val CODE_TOTAL_MS = 600_000L
        /** 命令会用到的几类工具；全都没开放时不提供命令。 */
        private val COMMAND_STEPS = listOf("fs.list", "screen.read", "device.open_app")
        const val COMMAND_DESC = "在手机上执行 fds 命令，写法和命令行一样。手机存储里的文件、网页、撤回改动，优先用它，也能打开应用、看屏幕和点屏幕；几步可以用 && 连起来一次做完，前一步失败后面就不执行。文件写真实路径 /sdcard/…。" +
            "常用：fds file ls /sdcard/Download（内容重复的会标出来）；fds file mv /sdcard/Download/*.apk /sdcard/Download/安装包/；fds file cat <文件>；fds file write <文件> <内容>；" +
            "fds browser open github.com（内置浏览器，看网页、点、填都用它）；fds app open 设置 && fds screen read；fds screen tap 关于手机 && fds screen read；fds undo。全部写法：fds help。工作区里的文件（files/…、repos/…）仍用 file_* 工具。"
        private const val DENIED_TEXT = "用户没有同意这一步。停下来问用户想怎么做，不要换个写法再试。"
        const val SEARCH_ID = "tools.search"
        const val SEARCH_NAME = "tools_search"
        const val HELP_NAME = "tools_help"

        /** 这些最常用、细节最要紧的工具，每步都发完整说明；其他只发第一句（需要时 AI 用 tools_help 查）。 */
        val FULL_DESC = setOf("screen.read", "screen.tap", "screen.elements", "screen.tap_point", "screen.type_text", "task.steps", "user.ask", "user.help", "trust.request")
        /** 完整方案的工具目录里也要给全文：只看一句话写不对参数。 */
        val FULL_PLAN = setOf("trust.request")

        /** 1.9.1：发给 AI 的参数说明去掉只给程序看的限制（长度上限等），每步少发不少字；真正的校验还在手机上。 */
        private val DROP_KEYS = setOf("maxLength", "minLength", "additionalProperties", "maxItems", "minItems")

        fun compactSchema(e: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = when (e) {
            is JsonObject -> JsonObject(e.filterKeys { it !in DROP_KEYS }.mapValues { compactSchema(it.value) })
            is JsonArray -> JsonArray(e.map { compactSchema(it) })
            else -> e
        }

        /** 1.9.3：AI 拿手机文件工具去找工作区路径（files/…）时，告诉它走错门了。 */
        fun wsPathHint(toolId: String, path: String): String? =
            if ((toolId.startsWith("fs.") || toolId == "ws.import") && path.trim().trimStart('/').startsWith("files/"))
                "提示：files/… 是 FDS 工作区里的路径，不在手机存储里，手机文件工具找不到它。看工作区用 code.ls / code.read；存到手机用 ws.export（没看到就先 tools_more 打开 code 组）；它已经在工作区里，不用 ws.import。"
            else null

        /** 说明只留第一句（最多约 100 字）。 */
        fun shortDesc(d: String): String {
            val cut = d.indexOfFirst { it == '。' || it == '；' || it == '\n' }
            return when {
                cut in 2..110 -> d.substring(0, cut + 1)
                d.length <= 110 -> d
                else -> d.take(100) + "…"
            }
        }
        const val KEEP_FULL_RESULTS = 4
        const val COMPACT_OVER = 500
        const val KEEP_FULL_CALLS = 2
        const val ARG_COMPACT_OVER = 400

        /**
         * 把一次工具调用的参数（JSON 文本）里很长的字段缩短：保留开头，注明原来多少字。
         * 不是合法 JSON、或者没有长字段时原样返回。
         */
        fun shrinkArgs(args: String): String {
            if (args.length <= ARG_COMPACT_OVER) return args
            val el = try { Json.parseToJsonElement(args) } catch (e: Exception) { return args }
            var changed = false
            // 1.9.39：长字段不再替换成“开头…（省略）”——弱模型会照着这个样子把省略号抄进新代码。
            // 顶层的长字段整个拿掉，另记一个说明字段，没有可抄的半截代码。
            if (el is JsonObject) {
                val longKeys = el.filter { (_, v) -> v is JsonPrimitive && v.isString && v.content.length > ARG_COMPACT_OVER }.keys
                if (longKeys.isNotEmpty()) {
                    return buildJsonObject {
                        for ((k, v) in el) if (k !in longKeys) put(k, v)
                        put("_已省略", longKeys.joinToString("、") { k -> k + "（" + (el[k] as JsonPrimitive).content.length + " 字，这一步已做完；要用就重新 code.read 原文件，写新文件必须完整写出）" })
                    }.toString()
                }
            }
            fun walk(e: JsonElement): JsonElement = when (e) {
                is JsonObject -> JsonObject(e.mapValues { walk(it.value) })
                is JsonArray -> JsonArray(e.map { walk(it) })
                is JsonPrimitive -> {
                    val t = if (e.isString) e.content else null
                    if (t != null && t.length > ARG_COMPACT_OVER) {
                        changed = true
                        JsonPrimitive(t.take(120) + "…（这一步已经做完，原文 " + t.length + " 字这里省略；需要的话重新读取文件）")
                    } else e
                }
            }
            val out = walk(el)
            return if (changed) out.toString() else args
        }

        fun compactText(c: String): String =
            if (c.length <= COMPACT_OVER) c else c.take(300) + "…（较早的工具结果已省略，需要的话请重新调用工具）"

        /** AI APIs only allow letters, digits, _ and - in tool names. */
        fun apiName(toolId: String): String = toolId.replace('.', '_')

        /** 会改变屏幕的动作：做完看反馈。 */
        val ACTION_TOOLS = setOf("screen.tap", "screen.tap_point", "screen.tap_keys", "screen.long_press", "screen.swipe", "screen.scroll", "screen.back", "device.open_app")

        /** 看屏幕的工具：看过了就算核对过。 */
        val LOOK_TOOLS = setOf("screen.read", "screen.elements", "screen.read_image", "screen.capture", "screen.wait_for", "screen.wait", "screen.wait_text")

        const val SYSTEM_PROMPT =
            "你通过工具操作一部 Android 手机。只能使用提供的工具，不要编造工具。" +
                "工具结果里 verified 为 false 表示只是发出了请求，不能确认应用已经打开，" +
                "不要对用户说“已经打开”，只能说“已发出打开请求”。" +
                "工具被拒绝或失败时如实告诉用户原因，不要重试被用户拒绝的动作。" +
                "如果 screen.type_text 找不到输入框，先用 screen.tap 点输入框里的提示文字让它获得焦点，再重试 screen.type_text。" +
                "screen.read、screen.type_text、screen.tap 等返回 capability_unavailable，表示用户没有打开对应开关或服务断了，用 fds.status 看是哪一项、为什么、怎么恢复，再如实告诉用户，不要反复重试。" +
                "screen.type_text 会替换输入框里原有的内容；verified 为 false 时不要说已经输入成功。" +
                "点击屏幕：先用 screen.read 看屏幕。screen.read 的 elements 列出了所有可交互控件：n 是编号，label 是文字，type 是类型（switch 开关、button 按钮、input 输入框、image 图标等），checked 是开关状态。" +
                "点有文字的控件可以用 screen.tap 的 text（取自 tappable），同样文字有多个时用 index（从 0 开始）；开关、图标这类没有文字的控件，用 screen.tap 的 element 传 elements 里的编号 n。点击后屏幕会变，要再 screen.read 一次，编号会重新排。" +
                "每次点击都会弹窗让用户确认，用户拒绝就停止，不要换个说法再点。点击后结果 verified 为 false，需要再 screen.read 确认效果。" +
                "需要看更多内容时用 screen.scroll，返回上一页用 screen.back。" +
                "你能看到之前的对话记录，包括你当时执行过的动作；用户说“再来一次”“重复”时，照着上一次的动作做。" +
                "回答简短，用中文。"

        fun resultToJson(result: ToolResult): String = when (result) {
            is ToolResult.Success -> buildJsonObject {
                put("ok", true)
                put("data", result.data)
            }
            is ToolResult.Failure -> buildJsonObject {
                put("ok", false)
                put("code", result.code)
                put("message", result.message)
            }
            is ToolResult.PendingApproval -> buildJsonObject {
                put("ok", false)
                put("code", "pending_approval")
            }
            is ToolResult.Denied -> buildJsonObject {
                put("ok", false)
                put("code", "denied_by_user")
            }
        }.toString()

        fun outcomeText(result: ToolResult): String = when (result) {
            is ToolResult.Success -> when {
                result.data.containsKey("launch_requested") -> "启动请求已发出（未确认是否真的打开）"
                result.data.containsKey("met") -> {
                    val met = (result.data["met"] as? JsonPrimitive)?.contentOrNull == "true"
                    val sec = (result.data["waited_seconds"] as? JsonPrimitive)?.contentOrNull ?: "?"
                    if (met) "等到了（等了 $sec 秒）" else "没等到：等了 $sec 秒，目标还没出现（超时）"
                }
                result.data.containsKey("texts") ->
                    "成功：读到 " + (result.data["texts"] as? JsonArray)?.size + " 条文字，" +
                        (result.data["tappable"] as? JsonArray)?.size + " 条可点击，控件 " +
                        (result.data["elements"] as? JsonArray)?.size + " 个，输入框 " +
                        (result.data["editable"] ?: "?") + " 个"
                else -> "成功"
            }
            is ToolResult.Failure -> "失败（" + result.code + "）：" + result.message
            is ToolResult.PendingApproval -> "等待批准"
            is ToolResult.Denied -> "已拒绝"
        }
    }
}

/** 真手机上原地打转的检测：同一个动作连续没反应、或者一连好几个动作都没反应，就提醒 AI 换办法。纯逻辑，方便测试。 */
class StuckWatch {
    private var key = ""
    private var same = 0
    private var any = 0

    fun reset() {
        key = ""; same = 0; any = 0
    }

    /** 记一次动作；需要提醒时返回提醒的话。 */
    fun note(actionKey: String, noChange: Boolean): String? {
        if (!noChange) {
            reset()
            return null
        }
        any++
        if (actionKey == key) same++ else { key = actionKey; same = 1 }
        return when {
            same >= 2 -> "同一个操作已经连续 " + same + " 次没有任何反应，别再重复它：换一个元素或位置、先滚动找、用 screen.read_image 看看，或者返回上一层换条路。"
            any >= 3 -> "连续 " + any + " 个操作屏幕都没有变化：可能卡住了、还在加载，或者有弹窗挡着。先 screen.read 看清现在的屏幕再决定。"
            else -> null
        }
    }
}

/** 1.9.112：脚本优先的要求，接在任务后面。 */
/** 1.9.114：整段对话超过这么多字才压缩旧内容。 */
internal const val COMPACT_AT = 40_000

/** 1.9.119：操作屏幕的任务：第一步就用 plan.run 写出整份计划。 */
internal const val PLAN_FIRST = "\n\n【计划优先】这件事要操作手机屏幕。第一步就用一次 plan.run 把整件事写成计划（打开应用、点、输入、等、读出结果），FDS 在手机上一口气执行并核对，不用你一步步问。" +
    "例（用计算器算 12×13）：{\"goal\":\"计算器算 12×13\",\"steps\":[{\"do\":\"open\",\"app\":\"计算器\"},{\"do\":\"keys\",\"keys\":[\"AC\",\"1\",\"2\",\"×\",\"1\",\"3\",\"=\"]}," +
    "{\"do\":\"read\",\"pattern\":\"(?m)^([\\\\d,.]{2,})$\",\"into\":\"r\"}],\"answer\":\"计算器上显示 {r}\"}。" +
    "不确定的按钮名先用常见写法，弹窗用 if_seen 处理；read 读不到字时 FDS 会自动截图识字，不用你再单独截图；计划失败会告诉你卡在哪一步和现在的屏幕，只重写剩下的步骤。" +
    "【顺便教会 FDS】这类事以后可能换个参数再做时，在 plan.run 里加 skill：{\"match\":正则（用命名槽位 (?<a>\\d+) 抠出会变的部分，必须能匹配用户这句话）,\"slots\":{\"a\":\"int\"}（int/number/word/text）," +
    "\"pos\":[另外两种说法],\"neg\":[两句不该匹配的话],\"steps\":[同上，会变的地方写 {a}],\"answer\":\"…{r}…\"}。FDS 校验通过才收下，只允许看和点的步骤。"

/** 网页上的事：直接用内置浏览器，看一步做一步。 */
internal const val WEB_FIRST = "\n\n【用内置浏览器】这件事在网页上做。第一步就用 browser.open 打开那个网站（只要公开文字、不用登录时可以用 web.fetch），再看返回的内容，用 browser.click、browser.type、browser.go 接着做。" +
    "有专门工具的（读 B 站视频内容、GitHub 仓库）先用专门工具。不要打开手机上的应用，也不要问用户要不要打开。用户只是说「打开某网站」时，打开后说一两句看到了什么，页面留着不要关，告诉他点下面的「看网页」就能自己看、自己点。" +
    "要登录才能做的，也请他点「看网页」自己登录，登录完再说一声。内置浏览器进不去或做不到时，如实说原因，再问他要不要改用手机应用。"

/** plan.run 成功时要交给用户的话（计划里的 answer）。 */
/** C07：只有明确的「撤回刚才的整理」类祈使句才算；否定、提问都不算。 */
internal fun isUndoRequest(t: String): Boolean {
    val g = t.trim()
    if (g.length > 30) return false
    if (Regex("不|别|勿|吗|么|？|\\?|怎么|能不能|可不可以|是否|会不会|为什么").containsMatchIn(g)) return false
    return Regex("^(请|帮我|麻烦)?(把)?(撤回|撤销|还原|恢复)(一下)?(刚才|上次|最近)(的|那次)?(整理|文件整理|文件改动|改动)(吧|一下)?[。.!！]*$").matches(g)
}

internal fun planAnswerOf(result: String): String? {
    val top = try { Json.parseToJsonElement(result.substringBefore("\n【")) as? JsonObject } catch (e: Exception) { null } ?: return null
    val d = top["data"] as? JsonObject ?: return null
    if ((d["ok"] as? JsonPrimitive)?.contentOrNull != "true") return null
    val a = (d["answer"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    if (a.isEmpty() || Regex("\\{\\w+\\}").containsMatchIn(a)) return null
    return a.take(1500)
}

internal const val SCRIPT_FIRST = "\n\n【脚本优先】要动手的事，第一步就用一次 code.exec 写一个完整的 Python 脚本一口气做完：" +
    "需要看的目录、文件在脚本里自己读、自己判断，不要先单独用工具列目录、读文件探路；做完在脚本里自己检查（跑测试、读回文件、核对数量和大小）。" +
    "全部检查通过时，脚本最后 print('【交付】' + 给用户的一两句话，说清做了什么、文件在哪)，FDS 会直接把这句交给用户，不再问你。" +
    "任何一步不对就不要打印【交付】，把哪里不对打印清楚，FDS 会把输出给你，你再改脚本或者一步步接手。" +
    "只是回答问题、不用动手的，直接回答。"

/** 脚本成功并打印了【交付】时，取出要交给用户的话；否则 null。 */
internal fun deliveryOf(result: String): String? {
    if (!result.contains("【交付】") || result.contains("\"ok\":false")) return null
    val top = try { Json.parseToJsonElement(result.substringBefore("\n【")) as? JsonObject } catch (e: Exception) { null } ?: return null
    // 工具结果是 {ok, data:{ok, output, error…}}
    val o = (top["data"] as? JsonObject) ?: top
    val err = (o["error"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (err.isNotBlank()) return null
    val text = listOf("output", "stdout", "printed", "log").firstNotNullOfOrNull { (o[it] as? JsonPrimitive)?.contentOrNull } ?: return null
    val i = text.lastIndexOf("【交付】")
    if (i < 0) return null
    return text.substring(i + 4).trim().take(1500).ifEmpty { null }
}

/** 1.9.192：预演程序的输出是不是在说「没做成」。 */
object ProgramOutcome {
    private val FAIL = Regex("找不到|不存在|没有找到|未找到|无法读取|读不了|没有权限|出错|失败|Traceback|Error|not found|No such file|does not exist", RegexOption.IGNORE_CASE)
    fun looksFailed(output: String): Boolean = FAIL.containsMatchIn(output.take(2000))
}
