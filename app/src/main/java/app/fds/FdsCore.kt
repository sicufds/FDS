package app.fds

import android.content.Context
import java.io.File
import app.fds.core.ai.KeyVault
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.tool.ToolRegistry
import app.fds.tools.debug.EchoTool
import app.fds.tools.device.ClipboardReadTool
import app.fds.tools.device.ClipboardWriteTool
import app.fds.tools.device.AddCalendarEventTool
import app.fds.tools.device.ComposeSmsTool
import app.fds.tools.device.DialTool
import app.fds.tools.device.GetInfoTool
import app.fds.tools.device.ListAppsTool
import app.fds.tools.device.NavTool
import app.fds.tools.device.OpenAppInfoTool
import app.fds.tools.device.NotesReadTool
import app.fds.tools.device.NotesWriteTool
import app.fds.tools.device.CreateWebToolTool
import app.fds.tools.device.OpenSettingsTool
import app.fds.tools.device.OpenUrlTool
import app.fds.tools.device.SetAlarmTool
import app.fds.tools.device.SetTimerTool
import app.fds.tools.device.WaitTool
import app.fds.tools.user.AskUserTool
import app.fds.tools.device.ReadNotificationsTool
import app.fds.tools.device.SetBrightnessTool
import app.fds.tools.device.SetDndTool
import app.fds.tools.device.SetVolumeTool
import app.fds.tools.device.OpenAppTool
import app.fds.tools.memory.MemoryForgetTool
import app.fds.tools.memory.MemorySaveTool
import app.fds.tools.screen.BackTool
import app.fds.tools.screen.ReadScreenTool
import app.fds.tools.screen.ScrollTool
import app.fds.tools.screen.ReadScreenImageTool
import app.fds.tools.screen.TapPointTool
import app.fds.tools.screen.TapTool
import app.fds.tools.screen.TypeTextTool

/** 一个开关对谁算开着。纯逻辑，有测试。 */
internal object Switches {
    /** 外部 AI 的读屏、点击、打字不看这几个开关：它的每一步由信任级别和弹窗管。 */
    private val REMOTE = setOf("allow_read", "allow_touch", "allow_type")
    fun on(key: String, remote: Boolean, plugin: Boolean, background: Boolean, saved: (String) -> Boolean): Boolean = when {
        remote -> key in REMOTE || saved(key)
        plugin -> saved(key)
        background -> false
        else -> saved(key)
    }
}

/** Wires the core pieces together. Later steps will add more tools and connectors here. */
class FdsCore(context: Context) {
    val appContext: Context = context.applicationContext.also { TaskOutputs.ctx = it }
    private val modelsDir = File(context.filesDir, "models")
    fun localModelsDir(): File? = modelsDir.takeIf { it.isDirectory }

    val keyVault = KeyVault(context)
    val localLlm = app.fds.local.LocalLlm(context)
    val memory = MemoryStore(
        Characters.factsFile(context.filesDir, Characters.activeId(context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE))),
        rulesFile = Characters.rulesFile(context.filesDir)
    )
    /** 长期记忆的“往事”层：全部存在本机。 */
    val episodes = EpisodeStore(
        EpisodeStore.file(context.filesDir, Characters.activeId(context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)))
    )
    val persona = PersonaStore(
        Characters.personaPrefs(context, Characters.activeId(context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)))
    )
    val asker = OverlayAsker(context) { persona.name }

    /** 后台定时任务正在做：没人看着，智能体的屏幕、剪贴板这些一律关着。 */
    @Volatile
    var background = false

    /**
     * 用户的开关，每次用的时候按「谁在用」现读。以前几方共用一份：定时任务一开始，正在跑的插件就跟着没了权限；
     * 外部 AI 一连上，手机里智能体关着的读屏和点击又被打开。
     */
    private fun switch(key: String): Boolean = Switches.on(key, RemoteCaller.active, app.fds.plugin.Plugins.caller != null, background) {
        appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(it, false) }

    val audit = InMemoryAuditSink()
    val spawn = app.fds.tools.device.SpawnTool()

    init {
        // 1.9.66：AI 动文件前先备份，给「撤回改动」用
        val appCtx = context.applicationContext
        // 1.9.125：备份改成执行前的强制条件（见下面 coordinator 的 guard），备份失败就不执行
        app.fds.core.execution.RequestCoordinator.beforeRun = null
    }
    val registry = ToolRegistry(strict = true).apply {
        app.fds.core.ai.Unified.facades().forEach { register(it) }
        register(app.fds.tools.device.CodeSymbolTool(context))
        register(app.fds.core.ai.MethodsTool(context))
        register(app.fds.UndoTool(context))
        register(app.fds.tools.ext.WebCallTool(context))
        register(EchoTool())
        register(ListAppsTool(context))
        register(app.fds.tools.device.ApkResourcesTool(context))
        register(app.fds.tools.device.ApkAssetTool(context))
        register(app.fds.tools.files.AppDataReadTool(context))
        register(app.fds.tools.files.AppDataWriteTool(context))
        register(app.fds.tools.files.AppDataDeleteTool(context))
        register(AskUserTool { question, options -> asker.ask(question, options) })
        register(app.fds.tools.user.HelpTool())
        register(app.fds.tools.user.PermRequestTool(context) { question, options -> asker.ask(question, options) })
        register(app.fds.tools.user.WorkspaceRequestTool(context) { question, options -> asker.ask(question, options) })
        register(app.fds.tools.user.TrustRequestTool(context))
        register(app.fds.tools.ext.VisionLookTool(context, keyVault))
        register(app.fds.tools.ext.WebAskTool(context))
        register(app.fds.tools.ext.WebAskResultTool())
        register(OpenAppTool(context))
        register(GetInfoTool(context))
        register(StatusTool(context))
        register(OpenUrlTool(context))
        register(app.fds.tools.device.OpenLinkTool(context))
        register(app.fds.tools.device.TaskStepsTool(context))
        register(OpenSettingsTool(context))
        register(app.fds.FdsOpenTool(context))
        register(app.fds.FdsTaskTool(context))
        register(app.fds.FdsTaskResultTool())
        register(app.fds.core.kernel.fs.FsUndoTool(context))
        register(app.fds.core.plan.PlanTool())
        register(SetAlarmTool(context))
        register(SetTimerTool(context))
        register(LaterTool(context))
        register(DialTool(context))
        register(ComposeSmsTool(context))
        register(AddCalendarEventTool(context))
        register(WaitTool())
        register(app.fds.tools.shizuku.ForceStopTool())
        register(app.fds.tools.shizuku.SetRadioTool())
        register(app.fds.tools.shizuku.ListAllPackagesTool())
        register(OpenAppInfoTool(context))
        register(NotesWriteTool())
        register(NotesReadTool())
        register(CreateWebToolTool(context))
        register(NavTool())
        register(app.fds.tools.device.CalcTool(appContext))
        register(app.fds.tools.code.JsTool(appContext))
        register(app.fds.tools.code.LuaTool(appContext))
        register(app.fds.tools.code.PreviewTool(appContext))
        register(app.fds.tools.device.FlashlightTool(context))
        register(app.fds.tools.device.MediaControlTool(context))
        register(app.fds.tools.device.ShareTextTool(context))
        register(app.fds.tools.device.MapsSearchTool(context))
        register(app.fds.tools.device.FilesWriteTool(context))
        register(app.fds.tools.device.FilesReadTool(context))
        register(app.fds.tools.device.WaitTextTool())
        register(app.fds.tools.device.WebFetchTool(context))
        register(app.fds.tools.files.FsListTool(context))
        register(app.fds.tools.files.FsHashTool(context))
        register(app.fds.tools.files.FsSearchTool(context))
        register(app.fds.tools.files.FsOpenTool(context))
        register(app.fds.tools.screen.LongPressTool())
        register(app.fds.tools.screen.TapKeysTool())
        register(app.fds.tools.screen.SwipeTool())
        register(app.fds.tools.device.ContactsFindTool(context))
        register(app.fds.tools.device.CalendarQueryTool(context))
        register(app.fds.tools.device.WebSearchTool(context))
        register(app.fds.tools.device.ProjectTool(context))
        register(app.fds.tools.device.WorkflowTool(context))
        register(app.fds.tools.files.DocReadTool(context))
        register(app.fds.tools.device.PlaybookTool(context))
        register(app.fds.tools.files.ImageEditTool(context))
        register(app.fds.tools.device.AiAppAskTool(context))
        register(app.fds.tools.files.MediaTool(context))
        register(app.fds.tools.screen.ScreenWaitTool())
        register(app.fds.tools.device.DiagramDrawTool(context))
        register(app.fds.tools.device.CodeRunTool(context))
        register(app.fds.tools.device.CodeWriteTool(context))
        register(app.fds.tools.device.CodeListTool(context))
        register(app.fds.tools.device.CodeGrepTool(context))
        register(app.fds.tools.files.ZipPeekTool(context))
        register(app.fds.tools.game.ArchiveInspectTool(context))
        register(app.fds.tools.game.ArchiveExtractTool(context))
        register(app.fds.tools.game.ArchiveRebuildTool(context))
        register(app.fds.tools.game.ArchiveSearchTool(context))
        register(app.fds.tools.game.ArchiveSnapshotTool(context))
        register(app.fds.tools.game.ArchiveDiffTool(context))
        register(app.fds.tools.game.TextureInfoTool(context))
        register(app.fds.tools.game.TextureConvertTool(context))
        register(app.fds.tools.device.CodeRemoveTool(context))
        register(app.fds.tools.device.CodeReadTool(context))
        register(app.fds.tools.device.CodeEditTool(context))
        register(app.fds.tools.dev.GhWhoamiTool(context))
        register(app.fds.tools.dev.GhCreateRepoTool(context))
        register(app.fds.tools.dev.GhPullTool(context))
        register(app.fds.tools.dev.GhDiffTool(context))
        register(app.fds.tools.dev.GhPushTool(context))
        register(app.fds.tools.dev.GhRunsTool(context))
        register(app.fds.tools.dev.GhDispatchTool(context))
        register(app.fds.tools.dev.GhRunLogTool(context))
        register(app.fds.tools.dev.GhArtifactTool(context))
        register(app.fds.tools.dev.DevShipTool(context))
        register(app.fds.tools.device.CodeExecTool(context))
        app.fds.core.pytask.PyTaskTools.all(context).forEach { register(it) }
        // D2.0: never publish experimental compute on the standalone or signed production profile.
        if (app.fds.core.isolation.ComputePythonTool.enabled(context))
            register(app.fds.core.isolation.ComputePythonTool(context))
        register(app.fds.tools.device.PhoneScriptTool(context))
        register(app.fds.tools.files.WsImportTool(context))
        register(app.fds.tools.files.CodeCheckTool(context))
        register(app.fds.tools.files.SpecListTool(context))
        register(app.fds.tools.files.SpecReadTool(context))
        register(app.fds.tools.files.SpecSaveTool(context))
        register(app.fds.tools.files.SpecDeleteTool(context))
        try { app.fds.tools.files.SpecCards.refresh(context) } catch (e: Exception) { }
        register(app.fds.tools.files.FileInspectTool(context))
        register(app.fds.tools.files.InboxListTool(context))
        register(app.fds.tools.files.InboxReadTool(context))
        register(app.fds.tools.files.InboxClearTool(context))
        register(app.fds.tools.files.WsExportTool(context))
        register(app.fds.tools.device.AppFindTool(context))
        register(app.fds.tools.device.StoreSearchTool(context))
        register(app.fds.tools.device.WebDownloadTool(context))
        register(app.fds.tools.files.FsReadTool(context))
        register(app.fds.tools.files.FsWriteTool(context))
        register(app.fds.tools.files.FsCopyTool(context))
        register(app.fds.tools.files.FsMoveTool(context))
        register(app.fds.tools.files.FsDeleteTool(context))
        register(app.fds.tools.files.FsRestoreTool(context))
        register(app.fds.tools.files.FsShareTool(context))
        register(app.fds.tools.files.FsMkdirTool(context))
        register(app.fds.tools.files.FsZipTool(context))
        register(app.fds.tools.files.FsEditTool(context))
        register(app.fds.tools.device.RemoteListTool(context))
        register(app.fds.tools.device.RemoteRunTool(context))
        register(app.fds.tools.shizuku.SystemRunTool(context, false))
        register(app.fds.side.SideTool(context))
        app.fds.browse.BrowserTool.all(context).forEach(::register)
        register(app.fds.tools.shizuku.SystemRunTool(context, true))
        register(app.fds.tools.shizuku.RootSettingsPutTool(context))
        register(app.fds.tools.shizuku.RootSettingsGetTool())
        register(app.fds.tools.shizuku.RootDebloatTool(context))
        register(app.fds.tools.shizuku.RootRestoreAppTool(context))
        register(spawn)
        register(app.fds.tools.device.SchedAddTool(context))
        register(app.fds.tools.device.SchedListTool(context))
        register(app.fds.tools.device.SchedRemoveTool(context))
        register(SetVolumeTool(context))
        register(SetBrightnessTool(context))
        register(SetDndTool(context))
        register(app.fds.tools.device.DisplayRotateTool(context))
        register(app.fds.tools.device.DisplayFontScaleTool(context))
        register(app.fds.tools.device.DisplayTimeoutTool(context))
        register(app.fds.tools.device.DisplayColorModeTool(context))
        register(ClipboardWriteTool(context))
        register(ClipboardReadTool(context))
        register(ReadNotificationsTool(context))
        register(ReadScreenTool())
        register(TypeTextTool())
        register(TapTool())
        register(ReadScreenImageTool())
        register(app.fds.tools.screen.ScreenCaptureTool(context))
        register(app.fds.tools.screen.ImageViewTool(context))
        register(app.fds.tools.screen.ScreenElementsTool())
        register(app.fds.tools.screen.LabelIconTool())
        register(TapPointTool())
        register(ScrollTool())
        register(BackTool())
        register(app.fds.plugin.WatchTool(context))
        register(app.fds.plugin.HoldTool())
        register(app.fds.plugin.TouchTool(context))
        register(app.fds.plugin.PictureReadTool(context))
        register(app.fds.plugin.PictureWriteTool(context))
        register(app.fds.plugin.DatasetOpenTool(context))
        register(app.fds.plugin.ModelOpenTool(context))
        app.fds.plugin.FilesTool.all(context).forEach(::register)
        app.fds.plugin.PluginTool.all(context).forEach(::register)
        app.fds.plugin.PluginMaker.all(context).forEach(::register)
        register(app.fds.mcp.McpTool(context))
        register(MemorySaveTool(memory))
        register(MemoryForgetTool(memory))
        register(app.fds.tools.memory.MemoryRecallTool(episodes))
    }
    // Launching apps needs no special permission. Screen reading needs the accessibility service
    // AND the user's switch ([switch]).
    val policy = PolicyEngine(DeviceCapabilityChecker(
            { switch("allow_read") },
            { switch("allow_type") },
            { switch("allow_touch") },
            { cap ->
                when (cap) {
                    app.fds.core.tool.Capability.SYSTEM_SETTINGS -> switch("allow_settings")
                    app.fds.core.tool.Capability.CLIPBOARD -> switch("allow_clipboard")
                    app.fds.core.tool.Capability.NOTIFICATIONS -> switch("allow_notif")
                    app.fds.core.tool.Capability.SCREEN_IMAGE -> switch("allow_ocr")
                    app.fds.core.tool.Capability.SHIZUKU -> switch("allow_shizuku")
                    else -> false
                }
            },
            { app.fds.tools.screen.A11yHealth.state(appContext) == app.fds.tools.screen.A11yHealth.BROKEN }
        ))
    /** 1.9.125：操作记录落盘（不记参数和内容）。 */
    val fileAudit = app.fds.core.kernel.FileAuditSink { File(context.applicationContext.filesDir, "audit") }

    /** 唯一的执行器。帮手、规划等另开的循环也必须从 [newCoordinator] 取，否则会绕过硬禁令和权限判断。 */
    val coordinator = newCoordinator(app.fds.core.kernel.TeeAuditSink(audit, fileAudit), main = true)

    /** main：手机里正在做的主任务；帮手和规划的步骤不写进它的断点。 */
    fun newCoordinator(sink: app.fds.core.execution.AuditSink = app.fds.core.kernel.TeeAuditSink(audit, fileAudit), main: Boolean = false): RequestCoordinator = RequestCoordinator(
        registry, policy, sink,
        // 1.9.125：硬禁令下沉到协调器，内置 AI、外部 AI、计划、技能、定时任务一律生效
        hard = { id, a, tool ->
            val front = if (id.startsWith("screen.")) try { app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString() } catch (e: Throwable) { null } else null
            app.fds.core.kernel.HardPolicy.check(id, a, try { tool.describeAction(a) } catch (e: Throwable) { "" }, tool.descriptor.readOnly,
                front, { pkg -> try { app.fds.tools.screen.ScreenPrivacy.isProtected(pkg) } catch (e: Throwable) { false } }, fileAudit.healthy,
                app.fds.core.kernel.SelfGuard.active())
        },
        // 1.9.125：执行前强制备份（给「撤回」用），备份失败就拒绝执行
        guard = { id, a ->
            // 1.9.192：外部 AI 的调用不记进手机里 AI 的任务断点
            if (main && !RemoteCaller.active) try { app.fds.Checkpoint.onStart?.invoke(app.fds.Checkpoint.label(id, a)) } catch (e: Throwable) { }
            // 1.9.133：AI 看屏幕时一定让人看得见（否则像被偷看）
            // 它在自己的屏幕上看，没有看用户的
            try { if (app.fds.side.SideScreen.current() == null) app.fds.ScreenNotice.onTool(appContext, id) } catch (e: Throwable) { }
            // These tools capture the actual resolved destination under the undo lock at write time.
            if (id in PhoneOverwrite.tools) null else UndoLog.captureStrict(appContext, id, a)
        }
    ).also { it.cage = cageHook }

    private val cageHook: RequestCoordinator.Cage get() = object : RequestCoordinator.Cage {
        override fun decide(subject: RequestCoordinator.Subject, call: app.fds.core.tool.ToolCall, tool: app.fds.core.tool.Tool): app.fds.core.cage.CageGate.Decision {
            (app.fds.side.SideScreen.lost(appContext, subject.id, tool.descriptor.id) ?: app.fds.side.SideScreen.unfit(tool.descriptor.id))?.let { return app.fds.core.cage.CageGate.Decision(app.fds.core.cage.CageGate.Verdict.DENY, it) }
            val d = CageRuntime.decide(appContext, subject.id, subject.holder, tool.descriptor, call.arguments)
            if (d.verdict == app.fds.core.cage.CageGate.Verdict.DENY) return d
            DutyFence.blocked(appContext, subject.id, call.toolId, call.arguments)?.let {
                return app.fds.core.cage.CageGate.Decision(app.fds.core.cage.CageGate.Verdict.DENY, it)
            }
            // 用户本人的社交账号里点发送、发布：任何级别都不代点，不能因为「直接」就跳过
            val what = try { tool.describeAction(call.arguments) } catch (e: Throwable) { "" }
            return if (SocialGuard.blockedHere(appContext, call.toolId, what)) app.fds.core.cage.CageGate.Decision(app.fds.core.cage.CageGate.Verdict.DENY, SocialGuard.WHY) else d
        }
        override fun allowTask(subject: RequestCoordinator.Subject, decision: app.fds.core.cage.CageGate.Decision) {
            CageRuntime.allowTask(appContext, subject.id, subject.holder, decision)
        }
        override fun <T> run(subject: RequestCoordinator.Subject, tool: app.fds.core.tool.Tool, apps: Set<String>, block: () -> T): T {
            if (!tool.descriptor.readOnly && app.fds.core.cage.ToolEffects.of(tool.descriptor.id) { "" }?.classes?.contains(app.fds.core.cage.Cls.B) == true) OnBehalf.touching(appContext, subject.id, apps)
            return within(subject) { CageRuntime.within(CageRuntime.scopeFor(appContext, subject.id, tool.descriptor, apps)) {
                CageRuntime.withSources(appContext, subject.id) { CageRuntime.calledBy(subject.id, subject.holder) {
                    DutyFence.run(appContext, subject.id, tool.descriptor.id, block)
                } }
            } }
        }
        override fun <T> within(subject: RequestCoordinator.Subject, block: () -> T): T =
            app.fds.tools.screen.ScreenPrivacy.underCage(CageAccess.enforcementRecord(appContext, subject.id)?.level != null, block)
    }

    /** 终端里写明是哪个外部 AI。 */
    private fun remoteWho() = RemoteCaller.who?.takeIf { it.isNotBlank() } ?: "外部 AI"

    /** 「读取屏幕（screen.read）」这样的中文名，找不到就只用 id。 */
    fun toolLabel(id: String): String {
        val n = try { registry.get(id)?.descriptor?.name } catch (e: Throwable) { null }
        return if (n.isNullOrBlank() || n == id) id else "$n（$id）"
    }

    init {
        ScreenNotice.label = { toolLabel(it) }
        ScreenNotice.who = { RemoteCaller.label() }
        RequestCoordinator.onRun = { id ->
            if (app.fds.side.SideScreen.current() == null) WorkingGlow.touch(id)
            // 1.9.141：没有在手机里跑任务时的工具调用（远程伙伴 Claude/GPT）也记进终端；只记工具名，不记参数
            // 1.9.147：写中文工具名，结果和耗时在 afterRun 里补
            try {
                if (RemoteCaller.active) {
                    AiTerminal.remoteBegin(id, remoteWho())
                    AiTerminal.add("call", toolLabel(id), who = remoteWho())
                }
            } catch (e: Throwable) { }
        }
        // 1.9.190：终端透明化——不只写用了什么工具，也写怎么用的、为什么没成功
        RequestCoordinator.onDetail = { id, how ->
            try { if (RemoteCaller.active && AiTerminal.remoteOpen(id, remoteWho())) AiTerminal.add("call", TerminalText.DETAIL + TerminalText.how(how), who = remoteWho()) } catch (e: Throwable) { }
        }
        RequestCoordinator.afterRun = { id, ok -> if (app.fds.side.SideScreen.current() == null) WorkingGlow.after(id, ok) }
        RequestCoordinator.onOutcome = { id, r ->
            try {
                val ms = if (RemoteCaller.active) AiTerminal.remoteEnd(id, remoteWho()) else null
                if (ms != null) {
                    val ok = r is app.fds.core.tool.ToolResult.Success
                    AiTerminal.add(if (ok) "ok" else "err", toolLabel(id) + TerminalText.RESULT + TerminalText.outcome(r) + "（" + ms + " 毫秒）", who = remoteWho())
                }
            } catch (e: Throwable) { }
        }
        // 1.9.135：按任务申请应用——AI 要用不在白名单里的应用时，FDS 替它问用户，用户不用事先猜要开哪些
        val appCtx2 = context.applicationContext
        app.fds.tools.screen.ScreenPrivacy.requester = { pkg ->
            val pm = appCtx2.packageManager
            val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
            when (asker.ask("AI 做这件事需要用「$label」（打开、看和点它的页面）。允许吗？", listOf("仅这次任务", "不允许"))) {
                "仅这次任务" -> app.fds.tools.screen.ScreenPrivacy.GRANT_TASK
                else -> null
            }
        }
        app.fds.tools.screen.ScreenPrivacy.persistWhite = { pkg ->
            val prefs = appCtx2.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            val set = HashSet(prefs.getStringSet("app_white", emptySet()) ?: emptySet())
            set.add(pkg)
            prefs.edit().putStringSet("app_white", set).apply()
        }
    }
}
