package app.fds.relay

import kotlinx.serialization.json.JsonObject

/** Migration only. Never convert a legacy ticket or preference into a trust grant. */
internal object DevTask {
    const val ENABLE = "allow_dev_task_v1"
    fun retired(tool: String, args: JsonObject): String? = when {
        tool == "task.begin" || tool == "task.end" ->
            "开发任务授权已并入「AI 权限」的信任时长。旧接口已停用，本次没有更改授权。"
        "_task" in args -> "旧任务编号已失效，未执行。请停止使用 _task。"
        else -> null
    }
}
