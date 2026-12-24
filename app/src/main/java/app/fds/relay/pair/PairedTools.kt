package app.fds.relay.pair

import kotlinx.serialization.json.JsonObject

/**
 * 已配对连接的工具入口。RelayService 启动时挂上自己的审批路径，停止时摘掉；
 * 没挂上时 VerifiedTools 退回只允许计算器的测试路径。
 */
internal object PairedTools {
    @Volatile var host: ((PairingCore.Lease, String, JsonObject, (app.fds.relay.RelayReply) -> Unit) -> Unit)? = null

    /** 弹窗和「以后都允许」用的名字：对方自称的名字 + 连接编号，同名也分得开。 */
    fun agentName(lease: PairingCore.Lease): String =
        lease.name.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(24).ifBlank { "已配对 AI" } +
            " #" + lease.connectionId.take(4)
}
