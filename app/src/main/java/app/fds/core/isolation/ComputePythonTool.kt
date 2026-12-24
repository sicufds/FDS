package app.fds.core.isolation

import android.content.Context
import app.fds.BuildConfig
import app.fds.core.execution.RequestCoordinator
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.workerprotocol.WorkerIdentity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * D2.0: emulator-only admission path for brokerless computation.
 * Neither a production runtime nor an interface for user files or device commands.
 * The Worker receives inline source, never a workspace path or capability.
 */
internal class ComputePythonTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "compute.python", version = 1, name = "独立计算（实验）",
        description = if (BuildConfig.FDS_EMBEDDED_PYTHON)
            "在独立 UID 的内嵌 MicroPython 中做纯计算，只支持有限 Python 子集；没有文件、网络、设备或 fds 接口，不支持 CPython 第三方库。使用 print 返回结果；失败不换运行时。仅安全测试版本。"
        else "在独立测试 Worker 中运行一段纯 Python 计算，只返回文字输出。每次新建临时目录；没有手机、文件工作区、网络或 fds 操作接口。不能保存结果文件，使用 print 返回结果；失败不降级到旧脚本。仅安全测试版本。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("code", buildJsonObject {
                    put("type", "string")
                    put("minLength", 1)
                    put("maxLength", if (BuildConfig.FDS_EMBEDDED_PYTHON) 8192 else MAX_SOURCE)
                })
            })
            put("required", buildJsonArray { add("code") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 30_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "独立计算实验：无手机或文件回调"

    override fun execute(arguments: JsonObject): JsonObject {
        if (!enabled(context)) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "独立计算实验未启用")
        val live = RequestCoordinator.computeCallLease()
            ?: throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "缺少本地角色计算入场许可")
        val source = sourceOf(arguments)
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "只接受长度不超过 $MAX_SOURCE 的非空 code 字符串")
        if (!live()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "计算已撤销")
        // The build profile selects exactly one backend. Failure or revocation is terminal.
        if (BuildConfig.FDS_EMBEDDED_PYTHON) {
            if (source.length > 8192 || source.toByteArray(Charsets.UTF_8).size > 16384)
                throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "内嵌 Python 源码超出限制")
            val embedded = IsolatedComputeClient.runPython(context.applicationContext, source, { !live() })
            if (!live()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "计算已撤销；不交付结果")
            if (embedded == null || !embedded.ok)
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "内嵌 Python 计算未完成")
            return buildJsonObject {
                put("output", embedded.output)
                put("truncated", embedded.truncated)
                put("environment", "embedded_isolated_uid_compute_test")
            }
        }
        val result = SeparatePythonFilePreview.runComputeTest(context.applicationContext, source) { !live() }
        if (!live()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "计算已撤销；不交付结果")
        if (result.opt("ok") != true)
            throw ToolException(ErrorCodes.EXECUTION_FAILED, result.optString("error", "独立计算未完成").take(500))
        val output = result.optString("output", "")
        return buildJsonObject {
            put("output", output.take(MAX_OUTPUT))
            put("truncated", result.optBoolean("truncated", false) || output.length > MAX_OUTPUT)
            put("environment", "separate_uid_compute_test")
        }
    }

    companion object {
        const val MAX_SOURCE = 16_384
        const val MAX_OUTPUT = 12_000
        internal fun enabled(context: Context): Boolean =
            !BuildConfig.FDS_WORKER_PRODUCTION && (context.packageName == WorkerIdentity.HOST_TEST ||
                (BuildConfig.FDS_EMBEDDED_PYTHON && context.packageName == "app.fds.android" && ComputeHosts.userEnabled(context)))

        internal fun sourceOf(arguments: JsonObject): String? =
            if (arguments.keys != setOf("code")) null else (arguments["code"] as? JsonPrimitive)
                ?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= MAX_SOURCE }?.content
    }
}
