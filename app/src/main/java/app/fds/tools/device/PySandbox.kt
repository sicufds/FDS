package app.fds.tools.device

import app.fds.Workspaces as WorkspacesRef
import app.fds.core.isolation.PyBox

import android.content.Context
import org.json.JSONObject

/**
 * 运行 Python 的统一入口。只在系统 WebView 的隔离进程里运行（[PyBox]）：没有 FDS 的身份、文件和网络。
 * 系统 WebView 太旧时直接说明，不改用和 FDS 同一身份的进程。
 */
internal object PySandbox {
    /** 1.9.9：用户按了停止：正在跑的 Python 立刻结束。新任务开始时清掉。 */
    @Volatile private var stopAt = 0L
    /** 1.9.109：只结束「按停止那一刻正在跑」的代码。以前这个标记一直留着，之后外部（中继）再跑代码全被当成已终止。 */
    var stopAll: Boolean
        get() = stopAt > 0L
        set(v) { stopAt = if (v) System.currentTimeMillis() else 0L }

    /** 运行工作区里的 .py 文件，返回 {ok, output, error, where, source_line}。超时就结束 Python 进程。 */
    fun run(
        context: Context, workspace: String, main: String, timeoutMs: Long,
        /** 手机脚本模式：脚本里的 fds.* 调用交给它执行（工具名, 参数 JSON）→ 结果 JSON。没有就是普通 Python。 */
        callTool: ((String, String) -> String)? = null,
        isCancelled: (() -> Boolean)? = null,
        inlineSource: String? = null
    ): JSONObject {
        // 创始人决定（2026-12-13）：桥接版/正式版不再在和 FDS 同一身份里跑 Python。
        // 所有尚未迁移到独立组件的脚本入口（代码工作区、手机脚本、TeX、体检……）在这一个关口统一禁用，不降级。
        if (app.fds.BuildConfig.FDS_WORKER_PRODUCTION) return JSONObject()
            .put("ok", false).put("output", "")
            .put("error", "安全执行组件未就绪：这个功能尚未迁移到独立安全组件，暂时不可用")
            .put("where", "").put("source_line", "")
        val app = context.applicationContext
        // FsProgram 的预演目录不属于 code_ws，手机提交和撤回仍由 FsTx 独占。
        var why = ""
        val undo = try {
            val root = java.io.File(app.filesDir, "code_ws")
            if (java.io.File(workspace).canonicalFile == root.canonicalFile) {
                val session = PythonUndo.bind(app)
                if (inlineSource != null) {
                    check(session.beforeWrite(main)) { session.lastReason.also { why = it } }
                    val script = java.io.File(root, main)
                    script.parentFile?.mkdirs()
                    script.writeText(inlineSource)
                }
                session
            } else if (WorkspacesRef.isExternal(app, java.io.File(workspace)) &&
                java.io.File(workspace).canonicalFile == WorkspacesRef.root(app).canonicalFile) {
                // 1.9.193：智能体自己的工作区是它的草稿纸，不逐个备份（原件在工作区外，没动）
                if (inlineSource != null) {
                    val script = java.io.File(workspace, main)
                    script.parentFile?.mkdirs()
                    script.writeText(inlineSource)
                }
                null
            } else {
                check(inlineSource == null) { "工作区路径不一致：" + workspace + " ≠ " + root.canonicalPath }
                null
            }
        } catch (e: Exception) {
            // 1.9.168：带上具体原因，以前只有一句「失败」，用户和 AI 都不知道怎么办
            return JSONObject().put("ok", false).put("error", "工作区备份或脚本写入失败，已停止：" + why.ifEmpty { (e.message ?: e.javaClass.simpleName).take(160) })
        }
        try {
            val from = System.currentTimeMillis()
            val stopped = { stopAt >= from || runCatching { isCancelled?.invoke() == true }.getOrDefault(true) }
            val before = { path: String -> if (undo == null || undo.beforeWrite(path)) null else undo.lastReason }
            val out = if (callTool == null) PyBox.run(app, java.io.File(workspace), main, timeoutMs, stopped, before)
                else PyBox.runLive(app, java.io.File(workspace), main, timeoutMs, stopped, callTool, before)
            try { undo?.complete() } catch (_: Exception) { return JSONObject().put("ok", false).put("error", "代码已运行，但撤回校验未完成，请核实文件") }
            return out
        } catch (_: PyBox.Unsupported) {
            try { undo?.complete() } catch (_: Exception) { }
            return JSONObject().put("ok", false).put("output", "").put("error", if (callTool == null) TOO_OLD else TOO_OLD_LIVE).put("where", "").put("source_line", "")
        }
    }

    const val TOO_OLD = "未运行：本机系统组件「Android System WebView」版本过低，无法在隔离环境中运行 Python。请在应用商店更新该组件后重试"
    const val TOO_OLD_LIVE = "未运行：本机系统组件「Android System WebView」版本过低（需要 137 或更高版本），无法在隔离环境中运行调用手机功能的 Python 代码。请在应用商店更新该组件后重试；也可以直接使用 fds 命令，一次可写多条"
}
