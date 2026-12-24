package app.fds

/** Lets the approval and question boxes tell the floating assistant "waiting for the user" (true) / "done waiting" (false). */
object AssistantSignals {
    @Volatile
    var waiting: ((Boolean) -> Unit)? = null

    /** 任务进度：一行状态文字；任务结束时传 null。悬浮球服务用它刷新通知栏。 */
    @Volatile
    var progress: ((String?) -> Unit)? = null
}
