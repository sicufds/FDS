package app.fds

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.tools.shizuku.ShizukuShell
import app.fds.update.SensitiveConfirm
import app.fds.update.SensitivePolicy

/** 安卓要求设备所有者有这个组件。它什么都不做，也不申请任何管理策略。 */
class OwnerReceiver : DeviceAdminReceiver()

/**
 * 专用设备（docs/FDS-CAGE.md 第 7 节）：由用户在本机设成、在本机退出，不注册成工具。
 * 这里只改变身份；谁能用 DPM 级仍由用户在权限管理里逐个选。
 */
internal object OwnerDevice {
    fun active(c: Context) = CageAccess.deviceOwner(c)
    fun ready() = ShizukuShell.ready()
    /** 刚点完确认时，自动操作还停着，等一下再试。 */
    private fun sh(command: String): String { repeat(30) { val (code, out) = ShizukuShell.run(command); if (code != -1) return out; Thread.sleep(100) }; throw java.io.IOException("高级权限当前不可用") }

    /** 设之前要先解决的事；空 = 可以设。要在后台线程调用。 */
    fun blockers(): List<String> = blockers(sh("dumpsys account"), sh("pm list users"))
    fun blockers(accounts: String, users: String): List<String> = buildList {
        val types = Regex("Account \\{name=.*, type=([A-Za-z0-9._-]+)\\}").findAll(accounts).map { it.groupValues[1] }.distinct().toList()
        val n = Regex("Accounts: (\\d+)").findAll(accounts).sumOf { it.groupValues[1].toInt() }
        if (n > 0) add("仍有 $n 个账号未退出" + (if (types.isEmpty()) "" else "（${types.take(6).joinToString("、")}）") + "。请在系统「设置 → 账号」中全部退出，无法删除的账号需卸载对应应用")
        val u = Regex("UserInfo\\{").findAll(users).count()
        if (u > 1) add("存在应用分身、第二空间或其他用户，请在系统设置中关闭")
    }

    fun enable(c: Context): String {
        if (active(c)) return "已是专用设备"
        val out = try { blockers().let { if (it.isNotEmpty()) return "无法设置：" + it.joinToString("；") }; sh("dpm set-device-owner ${c.packageName}/${OwnerReceiver::class.java.name}") } catch (e: Exception) { return "设置失败：" + (e.message ?: e.javaClass.simpleName).take(150) }
        return if (active(c)) "已设为专用设备，可在「权限管理」中为智能体选择 DPM 级" else "系统拒绝：" + out.lines().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(200)
    }

    /** 只有设备所有者自己能退出，不需要高级权限。 */
    @Suppress("DEPRECATION")
    fun exit(c: Context): String {
        try { c.getSystemService(DevicePolicyManager::class.java).clearDeviceOwnerApp(c.packageName) } catch (e: Exception) { return "退出失败：" + (e.message ?: e.javaClass.simpleName).take(150) }
        return if (active(c)) "退出失败，系统仍将 FDS 视为设备所有者" else "已退出，手机恢复为普通设备。DPM 级智能体已恢复原级别"
    }
}

/** 「高级权限」页最下面的一段。 */
@Composable
internal fun OwnerSection() {
    val c = LocalContext.current; var on by remember { mutableStateOf(OwnerDevice.active(c)) }
    var said by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var clear by remember { mutableStateOf(false) }
    val small = MaterialTheme.typography.bodySmall; val dim = MaterialTheme.colorScheme.onSurfaceVariant
    fun work(job: () -> String) { busy = true; said = "请稍候…"; Thread { val r = try { job() } catch (e: Exception) { "操作失败：" + (e.message ?: e.javaClass.simpleName).take(150) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { said = r; busy = false; on = OwnerDevice.active(c) } }.start() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("专用设备（仅适用于备用机）", style = MaterialTheme.typography.titleSmall)
        if (on) {
            Text("当前状态：✓ 本机为专用设备")
            Text("卸载 FDS 前需先在此处退出。", style = small, color = dim)
            TextButton(enabled = !busy, onClick = { SensitiveConfirm.request(c, "退出专用设备", "手机将恢复为普通设备，DPM 级智能体恢复原级别。再次设置需重新满足条件。", { OwnerDevice.exit(c) }, { said = it; on = OwnerDevice.active(c) }) }) { Text("退出专用设备") }
        } else {
            Text("适用于不存放个人数据、完全由 AI 使用的手机。设置后可在权限管理中选择 DPM 级。条件：上方的高级权限正在运行，手机未登录任何账号，且没有应用分身。", style = small, color = dim)
            TextButton(enabled = !busy, onClick = { clear = false; if (!OwnerDevice.ready()) said = "请先启动上方的高级权限，三种方式任选其一" else work { OwnerDevice.blockers().let { b -> clear = b.isEmpty(); if (b.isEmpty()) "本机符合条件" else "无法设置：\n" + b.joinToString("\n") { "· $it" } } } }) { Text("检查本机是否符合条件") }
            if (clear) TextButton(enabled = !busy, onClick = { SensitiveConfirm.request(SensitivePolicy.REQUIRED, c, "设为专用设备",
                "FDS 将成为本机的设备所有者。\n· 设置后无法直接卸载 FDS，需先在本页退出\n· 仍可登录账号，但不建议登录银行和支付账号\n· DPM 级仍由您在权限管理中授予；授予后，该智能体停用应用、修改系统设置、控制网络时不再请求确认\n\n可随时在本页退出，无需恢复出厂设置。", { "" }, { r -> if (r.isEmpty()) work { OwnerDevice.enable(c) } else said = r }) }) { Text("设为专用设备") }
        }
        if (said.isNotEmpty()) Text(said, style = small)
    }
}
