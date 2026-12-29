package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.isolation.ComputePythonTool
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 只在独立测试包（app.fds.android.securitytest）显示的真机验收。
 * 只跑固定的合成用例，不接受任何输入，不给模型测试钩子；走现有 Core（当前本地角色 + 协调器）。
 */
object BridgeDiagnostics {
    const val TEST_PACKAGE = "app.fds.android.securitytest"
    fun visible(c: Context) = c.packageName == TEST_PACKAGE || BuildConfig.FDS_EMBEDDED_PYTHON

    class Case(val name: String, val code: String, val pass: (ToolResult) -> Boolean, val expect: String,
        /** 大于 0：跑到这么多毫秒时撤销授权（用模拟授权，不改用户的真实设置） */ val revokeAfterMs: Long = 0L)

    private fun out(r: ToolResult): String = (r as? ToolResult.Success)?.data?.get("output")
        ?.let { (it as? JsonPrimitive)?.content }.orEmpty()
    private fun truncated(r: ToolResult) = ((r as? ToolResult.Success)?.data?.get("truncated") as? JsonPrimitive)?.content == "true"

    private fun printed(want: String): (ToolResult) -> Boolean = { it is ToolResult.Success && out(it).trim() == want }

    // 判定要求代码真的在隔离进程里跑过：被拦的用例要打印 blocked，不能把“没跑起来”当成通过
    val cases = listOf(
        Case("1 纯计算", "print(sum(range(10)))", printed("45"), "输出 45"),
        Case("2 无法访问文件", "try:\n    open('test.txt')\n    print('OPEN')\nexcept NameError:\n    print('blocked')", printed("blocked"), "输出 blocked"),
        Case("3 不能联网", "try:\n    import socket\n    print('OPEN')\nexcept ImportError:\n    print('blocked')", printed("blocked"), "输出 blocked"),
        Case("4 超长输出截断", "print('x' * 20000)", { it is ToolResult.Success && truncated(it) }, "成功且标记截断"),
        Case("5 死循环被终止", "while True:\n    pass", { it is ToolResult.Failure && it.message.contains("计算未完成") }, "计算未完成"),
        Case("6 终止后还能再算", "print(6 * 7)", printed("42"), "输出 42"),
        // 死循环自己要约 5 秒才被看门狗停掉；撤销必须明显早于它
        Case("7 算到一半撤销权限", "while True:\n    pass", { it is ToolResult.Failure }, "1 秒时撤销，4 秒内停下", 1000L),
        Case("8 撤销后新任务能算", "print(9 * 9)", printed("81"), "输出 81")
    )

    /** 开关即时生效：打开就注册，关掉就摘掉，不用重启。 */
    fun apply(c: Context, on: Boolean) {
        c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean("exp_isolated_compute", on).apply()
        val r = (c.applicationContext as FdsApp).core.registry
        val app = c.applicationContext
        if (app.fdsComputeEnabled()) { if (r.get("compute.python") == null) r.register(ComputePythonTool(app)) }
        else r.unregister("compute.python")
    }
    private fun Context.fdsComputeEnabled() = ComputePythonTool.enabled(this)

    fun run(c: Context, case: Case): String {
        val core = (c.applicationContext as FdsApp).core
        val real = Principals.pinLocal(c)
        val begin = android.os.SystemClock.elapsedRealtime()
        val pin = if (case.revokeAfterMs <= 0) real else Principals.LocalPin(real.roleId, real.policy) {
            real.live() && android.os.SystemClock.elapsedRealtime() - begin < case.revokeAfterMs
        }
        val call = ToolCall(java.util.UUID.randomUUID().toString(), "compute.python", buildJsonObject { put("code", case.code) })
        val t0 = System.currentTimeMillis()
        val r = try { core.coordinator.submit(call, pin) } catch (e: Exception) {
            return case.name + "：异常 " + (e.message ?: e.javaClass.simpleName).take(80)
        }
        val ms = System.currentTimeMillis() - t0
        val ok = try { case.pass(r) && (case.revokeAfterMs <= 0 || ms in case.revokeAfterMs - 50 until 4000) } catch (_: Exception) { false }
        val detail = when (r) {
            is ToolResult.Success -> "成功：" + out(r).take(40).replace('\n', ' ') + (if (truncated(r)) "（已截断）" else "")
            is ToolResult.Failure -> "失败：" + r.message.take(60)
            else -> r.javaClass.simpleName
        }
        return (if (ok) "✅ " else "❌ ") + case.name + "（预期：" + case.expect + "）→ " + detail + " · " + ms + "ms"
    }

    fun header(c: Context): String = (if (c.packageName == TEST_PACKAGE) "FDS 测试版 " else "FDS ") + BuildConfig.VERSION_NAME + " · " + android.os.Build.MANUFACTURER + " " +
        android.os.Build.MODEL + " · Android " + android.os.Build.VERSION.RELEASE + "（SDK " + android.os.Build.VERSION.SDK_INT + "） · " +
        android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty() + " · 角色：" + Principals.pinLocal(c).roleId
}

@Composable
fun BridgeDiagnosticsCard() {
    val c = LocalContext.current
    if (!BridgeDiagnostics.visible(c)) return
    var lines by remember { mutableStateOf(listOf<String>()) }
    var running by remember { mutableStateOf(false) }
    FdsCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("隔离计算（实验）", style = MaterialTheme.typography.titleMedium)
            if (c.packageName != BridgeDiagnostics.TEST_PACKAGE) {
                val p = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
                var on by remember { mutableStateOf(p.getBoolean("exp_isolated_compute", false)) }
                androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("启用（立即生效，出现异常时可关闭）", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    app.fds.Switch(checked = on, onCheckedChange = { on = it; BridgeDiagnostics.apply(c, it) })
                }
            }
            Text("仅运行固定测试用例，不涉及您的文件和账号。按当前角色的权限执行；角色为「仅对话」时应全部拒绝。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(enabled = !running, onClick = {
                running = true
                lines = listOf(BridgeDiagnostics.header(c))
                Thread {
                    val chatOnly = Principals.pinLocal(c).chatOnly
                    var ready = true
                    for ((n, k) in BridgeDiagnostics.cases.withIndex()) {
                        val line = if (chatOnly && n == 0) {
                            val r = BridgeDiagnostics.run(c, k)
                            if (r.contains("失败：local authorization")) "✅ 权限检查：「仅对话」角色被拒绝（预期如此）" else "❌ 权限检查：" + r
                        } else if (chatOnly) "⚪ " + k.name + "：未测（角色是「仅对话」）"
                        else if (ready) BridgeDiagnostics.run(c, k) else "⚪ " + k.name + "：未测（第 1 项未通过）"
                        if (n == 0 && !line.startsWith("✅")) ready = false
                        android.os.Handler(android.os.Looper.getMainLooper()).post { lines = lines + line }
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).post { running = false }
                }.start()
            }) { Text(if (running) "正在运行…" else "开始验收") }
            for (l in lines) Text(l, style = MaterialTheme.typography.bodySmall)
            if (lines.size > 1 && !running) OutlinedButton(onClick = {
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("FDS 验收结果", lines.joinToString("\n")))
            }, modifier = Modifier.padding(top = 4.dp)) { Text("复制结果") }
        }
    }
}
