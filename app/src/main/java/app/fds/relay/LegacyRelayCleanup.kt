package app.fds.relay

import android.content.Context
import app.fds.AgentGrants
import app.fds.Principals

/**
 * 1.9.271：旧地址连接已删除。把手机里留下的旧地址（它等于钥匙）、旧设备凭证、旧授权一并擦掉。
 * 只动旧连接自己的数据，配对记录和各智能体的权限不碰。
 */
internal object LegacyRelayCleanup {
    private val KEYS = listOf("relay_url", "relay_on", "relay_always")

    fun run(c: Context) {
        try {
            val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            if (KEYS.any { p.contains(it) }) p.edit().apply { KEYS.forEach { remove(it) } }.apply()
            val secure = c.getSharedPreferences("fds_secure", Context.MODE_PRIVATE)
            val old = secure.all.keys.filter { it.contains("_relay_device_") }
            if (old.isNotEmpty()) secure.edit().apply { old.forEach { remove(it) } }.apply()
            if (Principals.has(c, Principals.DEFAULT)) Principals.remove(c, Principals.DEFAULT)
            AgentGrants.all(c).filter { it.agent == AGENT_EXTERNAL }.forEach { AgentGrants.remove(c, it.agent, it.tool) }
        } catch (_: Exception) { }
    }
}
