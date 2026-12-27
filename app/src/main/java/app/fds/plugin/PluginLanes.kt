package app.fds.plugin

import app.fds.ActivityLog
import app.fds.AiTerminal
import app.fds.Approver
import app.fds.FdsCore
import app.fds.Principals
import app.fds.UndoLog
import app.fds.UpgradeHint
import app.fds.Workspaces
import app.fds.WorkingGlow
import app.fds.core.ai.AgentLoop
import app.fds.core.execution.RequestCoordinator
import app.fds.tools.screen.HandTurn
import app.fds.tools.screen.ScreenPrivacy
import app.fds.update.UpgradeGate
import java.util.concurrent.ConcurrentHashMap

/**
 * 正在跑的插件。每个有自己的身份、确认弹窗、输出和停止，互不影响，也不占智能体任务的位置。
 * 每一步仍然从 [AgentLoop] 走同一个权限核心；手指同一时间只给一个，见 [HandTurn]。
 */
internal class PluginLanes(private val core: FdsCore, private val approver: Approver, private val log: ActivityLog,
                           private val scope: (String, Set<app.fds.core.cage.Grant>) -> String, private val prepare: () -> Unit, private val agentBusy: () -> Boolean) {
    private class Lane(val run: PluginRun, val done: (String) -> Unit) { @Volatile var stopped = false; private val said = java.util.concurrent.atomic.AtomicBoolean()
        fun finish(text: String) { if (said.compareAndSet(false, true)) done(text) } }
    private val lanes = ConcurrentHashMap<String, Lane>()

    fun has(id: String) = lanes.containsKey(id)
    /** 包括已经按了停止、还在收尾的。 */
    val busy: Boolean get() = lanes.isNotEmpty()

    /** 现在能不能开始它；能就返回空。 */
    fun why(id: String): String? = if (has(id)) "这个插件还没有停下来，稍等一下再运行。" else if (lanes.size >= MAX) FULL else null

    /** 没能开始时用 onDone 说明原因，返回 false。 */
    fun start(run: PluginRun, onDone: (String) -> Unit): Boolean {
        val id = run.plugin.id; val role = run.plugin.role; val lane = Lane(run, onDone)
        val why = synchronized(this) { why(id) ?: if (!UpgradeGate.tryEnter()) "正在安装更新，装完或取消后再试" else { lanes[id] = lane; null } }
        if (why != null) { onDone(why); return false }
        fun leave() { lanes.remove(id, lane); UpgradeGate.exit() }
        val base = try { Principals.pinPlugin(core.appContext, role) } catch (_: Exception) { null }
        if (base == null || !base.live()) { leave(); onDone("任务授权不可用或已变化，请重新开始"); return false }
        // 这一次运行的身份：插件被删、权限被改、按了停止，三样有一样就作废
        val pin = Principals.LocalPin(base.roleId, base.policy) { !lane.stopped && base.live() }
        val title = "「${run.plugin.manifest.title}」"; val subject = Principals.localId(role)
        val say: (String) -> Unit = { line -> log.add(title + line); try { AiTerminal.event(title + line) } catch (_: Exception) { } }
        val loop = AgentLoop(registry = core.registry, coordinator = core.coordinator, backend = run,
            askApproval = { t, s -> approver.ask(t, s) }, askFresh = { t, s -> approver.askFresh(t, s) }, askCarry = { t, s -> approver.askCarry(t, s) },
            askTask = { t, s, g -> approver.askTask(t, s, scope(t, g)) },
            onEvent = say, isCancelled = { lane.stopped }, waitIfPaused = { }, isPaused = { false }, rolePin = pin)
        Thread({
            try {
                prepare(); UpgradeHint.begin(subject); log.add("—— 运行插件$title"); try { UndoLog.markTask(core.appContext, subject) } catch (_: Throwable) { }
                // 身份、弹窗上的名字和执行线程都绑在这个插件上，跑完就解开
                val out = Workspaces.withAgent(role) { run.go(core.appContext, loop, { approver.askFresh("screen.watch", it) }) { lane.stopped } }
                lane.finish(if (out.ok) "插件运行完成" else if (out == PluginSession.STOPPED) "已停止" else "插件出错" + (if (out.line > 0) "（第 ${out.line} 行）" else "") + "：" + out.message)
            } catch (e: Throwable) { val why = "插件中途结束：" + (e.message ?: e.javaClass.simpleName); PluginConsole.of(id).end(PluginSession.Outcome(false, why)); lane.finish(why) } finally {
                HandTurn.leave(subject); leave()
                try { UpgradeHint.taskEnded(core.appContext, subject) } catch (_: Throwable) { }
                // 「仅这次任务」的应用授权是大家共用的，都做完了才收回
                if (!busy && !agentBusy()) { ScreenPrivacy.endTask(); try { WorkingGlow.done(!lane.stopped) } catch (_: Throwable) { } }
            }
        }, "fds-plugin").start()
        return true
    }

    /** 只停这一个：正在做的那一步、等着的弹窗、脚本本身，当场结束。 */
    fun stop(id: String) { val l = lanes[id] ?: return; l.stopped = true; val role = l.run.plugin.role
        try { l.run.abort() } catch (_: Exception) { }; RequestCoordinator.cancelRole(role); approver.abort(role); l.finish("已停止") }
    fun stopAll() { for (id in lanes.keys.toList()) stop(id) }

    companion object { const val MAX = 4; const val FULL = "最多同时运行 $MAX 个插件，先停掉一个。" }
}
