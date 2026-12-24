package app.fds

import app.fds.core.isolation.EmbeddedShellStartup.Failure
import app.fds.core.isolation.EmbeddedShellStartup.Phase
import app.fds.core.isolation.EmbeddedShellStartup.Snapshot

/**
 * 内置权限启动器的引导步骤（只做显示，不做判断）。
 * 状态只来自 EmbeddedShellStartup.snapshot()；系统的调试开关不探测，标为「请自行确认」。
 * wired = 底层传输是否已接通；没接通时后三步一律显示「尚未接通」，不出现配对码输入框。
 */
internal object BridgeGuide {
    enum class Mark(val label: String) { DONE("✓"), NOW("→"), TODO("○"), MANUAL("请自行确认"), UNAVAILABLE("尚未接通") }
    data class Step(val title: String, val detail: String, val mark: Mark)

    fun steps(s: Snapshot, wifi: Boolean, wired: Boolean): List<Step> {
        // 后三步中：前 done 步已完成，第 now 步正在进行（0 = 没有）
        val (done, now) = when (s.phase) {
            Phase.AWAITING_USER, Phase.PAIRING -> 0 to 1
            Phase.PAIRED, Phase.STARTING -> 1 to 2
            Phase.AUTHENTICATING -> 2 to 3
            Phase.PROBE_READY -> 3 to 0
            Phase.IDLE, Phase.STOPPING, Phase.STOPPED, Phase.FAILED, Phase.EXPIRED, Phase.REVOKED -> 0 to 0
        }
        fun mark(n: Int) = when {
            !wired -> Mark.UNAVAILABLE
            n <= done -> Mark.DONE
            n == now -> Mark.NOW
            else -> Mark.TODO
        }
        return listOf(
            Step("连接 Wi-Fi", if (wifi) "已连接。" else "系统的无线调试需要 Wi-Fi，当前未检测到。", if (wifi) Mark.DONE else Mark.NOW),
            Step("打开开发者选项", "在「关于手机」里连续点击版本号，直到系统提示已开启。", Mark.MANUAL),
            Step("打开无线调试", "在开发者选项中找到「无线调试」并打开，由系统弹窗确认。", Mark.MANUAL),
            Step("配对", "填写系统显示的配对码。配对码只在本机输入，不发送给 AI。", mark(1)),
            Step("启动服务", "由你点击启动，可随时停止。", mark(2)),
            Step("确认服务身份", "核对运行的确实是 FDS 自己的服务。", mark(3))
        )
    }

    /** 控制器目前只负责配对阶段；服务启动后的停止要另有退出证明，不能用「取消」代替。 */
    fun canCancel(s: Snapshot) = s.phase == Phase.AWAITING_USER || s.phase == Phase.PAIRING || s.phase == Phase.PAIRED
    fun canBegin(s: Snapshot, wired: Boolean) = wired && !s.awaitingExit &&
        s.phase in setOf(Phase.IDLE, Phase.STOPPED, Phase.FAILED, Phase.EXPIRED, Phase.REVOKED)

    fun status(s: Snapshot): String {
        val text = when (s.phase) {
            Phase.IDLE -> "未启动"
            Phase.AWAITING_USER -> "等待你在系统中确认"
            Phase.PAIRING -> "正在配对"
            Phase.PAIRED -> "已配对，服务尚未启动"
            Phase.STARTING -> "正在启动服务"
            Phase.AUTHENTICATING -> "正在核对服务身份"
            Phase.PROBE_READY -> "连接测试通过。这不代表 AI 已获得权限"
            Phase.STOPPING -> "正在停止"
            Phase.STOPPED -> "已停止"
            Phase.EXPIRED -> "已超时，请重新开始"
            Phase.REVOKED -> "已撤销"
            Phase.FAILED -> when (s.failure) {
                Failure.SYSTEM_DENIED -> "系统拒绝了请求"
                Failure.NETWORK_UNAVAILABLE -> "Wi-Fi 不可用"
                Failure.PAIRING_FAILED -> "配对失败，请重新获取配对码"
                Failure.SERVICE_FAILED -> "服务启动失败"
                Failure.AUTHENTICATION_FAILED -> "服务身份核对未通过，已停用"
                Failure.LOST_CONNECTION -> "连接已中断"
                Failure.STOP_UNCONFIRMED -> "无法确认服务已停止，建议重启手机"
                null -> "失败，原因未知"
            }
        }
        return if (s.awaitingExit) "$text；上一次的服务仍在退出，确认结束前不能重新开始" else text
    }
}
