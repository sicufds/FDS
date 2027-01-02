package app.fds

/**
 * 各页面共用的界面状态，必须在画任何页面、开任何后台线程之前先建好。
 * 首页正在画的时候，后台线程第一次用到其中一个，页面就会读到比自己还新的值而崩溃（1.9.352 打开 FDS 时出过一次）。
 * 新增一处共用状态就要加进来，SharedStateTest 会逐个核对。
 */
internal object SharedState {
    fun load(): List<Any?> = listOf(
        AgentAvatars.version, FdsNav.pending, Avatar.version, KbImport.version, PetStudio.running, terminalOpen,
        Themes.accent, Look.mode, Backdrop.motion, UpgradeHint.current, WorkflowRuns.pendingOpen,
        app.fds.core.pytask.PyTasks.tick, app.fds.net.Downloads.items, app.fds.plugin.PluginConsole.live, app.fds.linux.LinuxBox.phase
    )
}
