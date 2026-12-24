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
    private fun sh(command: String): String { repeat(30) { val (code, out) = ShizukuShell.run(command); if (code != -1) return out; Thread.sleep(100) }; throw java.io.IOException("高级权限现在用不了") }

    /** 设之前要先解决的事；空 = 可以设。要在后台线程调用。 */
    fun blockers(): List<String> = blockers(sh("dumpsys account"), sh("pm list users"))
    fun blockers(accounts: String, users: String): List<String> = buildList {
        val types = Regex("Account \\{name=.*, type=([A-Za-z0-9._-]+)\\}").findAll(accounts).map { it.groupValues[1] }.distinct().toList()
        val n = Regex("Accounts: (\\d+)").findAll(accounts).sumOf { it.groupValues[1].toInt() }
        if (n > 0) add("还登录着 $n 个账号" + (if (types.isEmpty()) "" else "（${types.take(6).joinToString("、")}）") + "。到系统「设置 → 账号」里全部退出，删不掉的要卸载对应的应用")
        val u = Regex("UserInfo\\{").findAll(users).count()
        if (u > 1) add("还有应用分身、第二空间或其他用户。到系统设置里关掉")
    }

    fun enable(c: Context): String {
        if (active(c)) return "已经是专用设备"
        val out = try { blockers().let { if (it.isNotEmpty()) return "还不能设：" + it.joinToString("；") }; sh("dpm set-device-owner ${c.packageName}/${OwnerReceiver::class.java.name}") } catch (e: Exception) { return "没有设成：" + (e.message ?: e.javaClass.simpleName).take(150) }
        return if (active(c)) "已设为专用设备。现在可以在「权限管理」里给智能体选 DPM 级" else "系统没有同意：" + out.lines().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(200)
    }

    /** 只有设备所有者自己能退出，不需要高级权限。 */
    @Suppress("DEPRECATION")
    fun exit(c: Context): String {
        try { c.getSystemService(DevicePolicyManager::class.java).clearDeviceOwnerApp(c.packageName) } catch (e: Exception) { return "没有退出：" + (e.message ?: e.javaClass.simpleName).take(150) }
        return if (active(c)) "没有退出，系统仍把 FDS 当作设备所有者" else "已退出，手机恢复成普通设备。DPM 级的智能体已降回原来的级别"
    }
}

/** 「高级权限」页最下面的一段。 */
@Composable
internal fun OwnerSection() {
    val c = LocalContext.current; var on by remember { mutableStateOf(OwnerDevice.active(c)) }
    var said by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var clear by remember { mutableStateOf(false) }
    val small = MaterialTheme.typography.bodySmall; val dim = MaterialTheme.colorScheme.onSurfaceVariant
    fun work(job: () -> String) { busy = true; said = "请稍候…"; Thread { val r = try { job() } catch (e: Exception) { "没有完成：" + (e.message ?: e.javaClass.simpleName).take(150) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { said = r; busy = false; on = OwnerDevice.active(c) } }.start() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("专用设备（只适合备用机）", style = MaterialTheme.typography.titleSmall)
        if (on) {
            Text("当前状态：✓ 这台手机是专用设备")
            Text("想卸载 FDS，要先在这里退出。", style = small, color = dim)
            TextButton(enabled = !busy, onClick = { SensitiveConfirm.request(c, "退出专用设备", "手机恢复成普通设备，DPM 级的智能体降回原来的级别。以后想再设，要重新满足条件。", { OwnerDevice.exit(c) }, { said = it; on = OwnerDevice.active(c) }) }) { Text("退出专用设备") }
        } else {
            Text("把一台不放个人东西的手机整个交给 AI。设好以后，权限管理里才能选 DPM 级。条件：上面的高级权限正在运行，手机没有登录任何账号，没有应用分身。", style = small, color = dim)
            TextButton(enabled = !busy, onClick = { clear = false; if (!OwnerDevice.ready()) said = "先在上面启动高级权限，三种任选一种" else work { OwnerDevice.blockers().let { b -> clear = b.isEmpty(); if (b.isEmpty()) "这台手机可以设" else "还不能设：\n" + b.joinToString("\n") { "· $it" } } } }) { Text("检查这台手机能不能设") }
            if (clear) TextButton(enabled = !busy, onClick = { SensitiveConfirm.request(SensitivePolicy.REQUIRED, c, "设为专用设备",
                "FDS 会成为这台手机的设备所有者。\n· 之后不能直接卸载 FDS，要先在这个页面退出\n· 以后登录账号仍然可以，但不建议登录银行和支付\n· 哪个智能体能用 DPM 级，仍由你在权限管理里选；选了以后，它停用应用、改系统设置、开关网络都不再问你\n\n随时可以在这个页面退出，不用恢复出厂。", { "" }, { r -> if (r.isEmpty()) work { OwnerDevice.enable(c) } else said = r }) }) { Text("设为专用设备") }
        }
        if (said.isNotEmpty()) Text(said, style = small)
    }
}
