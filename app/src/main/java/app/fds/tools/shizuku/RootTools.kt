package app.fds.tools.shizuku

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 高级权限（Root / Shizuku）的安全护栏。AI 可以自己判断要做什么，但下面这些线由代码强制，AI 绕不过去：
 * 核心系统文件和分区不可碰；关键系统应用不可卸载；关键设置项不可改；每次动手前都要用户批准；
 * 改动前自动记下旧值，可以一键还原。
 */
object RootGuard {
    private val PROTECTED_PATHS = listOf(
        "/system", "/vendor", "/product", "/odm", "/apex", "/boot", "/dev", "/proc", "/sys", "/persist", "/efs",
        "/metadata", "/mnt/vendor", "/data/system", "/data/misc", "/data/vendor", "/data/adb", "/data/app",
        "/data/data/app.fds", "/data/user", "/cache", "/oem", "/lost+found", "/config", "/acct", "/debug_ramdisk"
    )
    private val STORAGE_ROOTS = listOf("/sdcard", "/storage/emulated/0", "/storage/self/primary", "/data/media")
    private val ALWAYS_DENY = listOf(
        "reboot", "poweroff", "shutdown", "halt", "dd", "mkfs", "mke2fs", "mount", "umount", "losetup", "fastboot",
        "flash", "flash_image", "magisk", "resetprop", "setprop", "setenforce", "chcon", "su", "eval", "exec",
        "curl", "wget", "nc", "ncat", "telnet", "iptables", "ip6tables", "ifconfig", "kill", "killall", "pkill",
        "locksettings", "dpm", "bootctl", "blockdev", "insmod", "rmmod", "sysctl", "tune2fs", "fsck", "wipe", "format",
        "swapon", "swapoff", "chroot", "nsenter", "unshare", "pivot_root", "ldconfig", "adbd", "stop", "start"
    )
    private val PATH_WRITERS = setOf("rm", "rmdir", "mv", "cp", "chmod", "chown", "chgrp", "ln", "touch", "mkdir", "tee", "truncate", "unlink", "shred", "sed")
    private val CRITICAL_PKG_TOKENS = listOf(
        "systemui", "launcher", "framework", "telecom", "telephony", "settings", "permission", "packageinstaller",
        "setupwizard", "securitycenter", "safecenter", "keyguard", "inputmethod", "bluetooth", "nfc", "wifi",
        "networkstack", "vending", "gms", "gsf", "webview", "providers", "shell", "keychain", "certinstaller",
        "cellbroadcast", "emergency", "dialer", "mms", "contacts", "deskclock", "mediaprovider", "documentsui",
        "externalstorage", "storagemanager", "bootstrap", "vpndialogs", "location", "carrier", "cameraserver", "hnsystem"
    )
    private val BLOCKED_SETTING_KEYS = Regex(
        "^(accessibility.*|enabled_accessibility_services|default_input_method|enabled_input_methods|lock.*|" +
            "device_provisioned|user_setup_complete|adb_enabled|adb_wifi_enabled|development_settings_enabled|" +
            "install_non_market_apps|secure_frp_mode|boot.*|package_verifier.*|.*password.*|.*pin.*|sys\\..*|persist\\..*|" +
            "airplane_mode_radios|airplane_mode_on|device_policy.*|user_switcher.*|zen_mode|assisted_gps.*|" +
            "enabled_notification_listeners|enabled_notification_assistant|sms_default_application|dialer_default_application|" +
            "voice_interaction_service|assistant|selected_input_method_subtype|android_id|bluetooth_address|wifi_on|" +
            "mobile_data|data_roaming|preferred_network_mode.*|private_dns.*|global_http_proxy.*|http_proxy|" +
            "stay_on_while_plugged_in_hack|emergency.*|tty_mode|multi_sim.*|default_sim.*|adaptive_sleep_hack)$"
    )

    fun protectedPackages(context: Context): Set<String> {
        val set = HashSet<String>()
        set.add(context.packageName)
        try {
            val pm = context.packageManager
            pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName?.let { set.add(it) }
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')?.let { set.add(it) }
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')?.forEach { set.add(it.substringBefore('/')) }
        } catch (e: Exception) {
        }
        return set
    }

    fun packageProblem(context: Context, pkg: String): String? {
        val low = pkg.lowercase()
        if (pkg == "android" || low.startsWith("android.")) return "这是系统核心，不能动"
        if (pkg in protectedPackages(context)) return "这是当前的桌面、输入法、无障碍服务或 FDS 自己，动了手机会不好用"
        if (CRITICAL_PKG_TOKENS.any { low.contains(it) }) return "名字看起来是系统关键组件（${CRITICAL_PKG_TOKENS.first { low.contains(it) }}），不能动"
        return null
    }

    private fun protectedPath(p: String): Boolean {
        val path = p.trim().trim('"', '\'').replace(Regex("/+"), "/").trimEnd('/')
        if (path.isEmpty() || path == "/" || path == "/*") return true
        if (path.contains("..")) return true
        if (PROTECTED_PATHS.any { path == it || path.startsWith("$it/") || path == "$it*" }) return true
        if (STORAGE_ROOTS.any { path == it || path == "$it/*" }) return true
        if (path == "/data" || path.startsWith("/data/*") || path == "/storage" || path == "/mnt") return true
        return false
    }

    /** 返回 null 表示这条命令可以交给用户批准；否则是拒绝原因。 */
    fun checkShell(command: String): String? {
        val cmd = command.trim()
        if (cmd.isEmpty()) return "命令是空的"
        if (cmd.length > 400) return "命令太长（上限 400 字）"
        if (cmd.contains('`') || cmd.contains("$(") || cmd.contains("<<") || cmd.contains("\n")) return "不允许命令嵌套、多行或 here-doc"
        if (Regex("\\|\\s*(sh|bash|su|ash)\\b").containsMatchIn(cmd)) return "不允许把内容管道给 shell 执行"
        if (Regex("\\bwm\\s+(size|density)\\b").containsMatchIn(cmd)) return "改屏幕分辨率/密度可能让屏幕无法操作，不允许"
        if (Regex("\\b(pm|cmd package)\\s+(uninstall|disable|disable-user|hide|suspend|clear|trim-caches)\\b").containsMatchIn(cmd)) {
            return "卸载/停用/清数据请用专门的工具（root.debloat），它有保护和还原"
        }
        if (Regex("\\bsettings\\s+(put|delete)\\b").containsMatchIn(cmd)) return "改设置请用 root.settings_put，它会自动备份旧值"
        if (Regex("\\bcmd\\s+(device_policy|lock_settings|role|appops\\s+reset)").containsMatchIn(cmd)) return "这类管理命令不允许"
        val segments = cmd.split(Regex("&&|\\|\\||;|\\|"))
        for (seg in segments) {
            val tokens = seg.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) continue
            var i = 0
            while (i < tokens.size && (tokens[i] == "sudo" || tokens[i] == "nohup" || tokens[i] == "busybox" || tokens[i] == "toybox")) i++
            if (i >= tokens.size) continue
            val name = tokens[i].substringAfterLast('/')
            if (name in ALWAYS_DENY) return "命令「$name」不允许（可能让手机无法启动、断网或失控）"
            if (name == "am" && tokens.getOrNull(i + 1) == "start" && tokens.any { it.contains("factory", true) || it.contains("RESET", true) }) return "不允许触发恢复出厂"
            if (name in PATH_WRITERS) {
                val rest = tokens.drop(i + 1).filter { !it.startsWith("-") }
                if (name == "sed" && !tokens.any { it == "-i" }) continue
                for (t in rest) {
                    if (name == "chmod" && Regex("^[0-7]{3,4}$|^[ugoa+=rwxX,-]+$").matches(t)) continue
                    if (name == "chown" && !t.startsWith("/")) continue
                    if (name == "chgrp" && !t.startsWith("/")) continue
                    if (name == "truncate" && t.matches(Regex("^[0-9]+$"))) continue
                    if (name == "sed" && !t.startsWith("/")) continue
                    if (!t.startsWith("/")) return "请对「$name」使用绝对路径（以 / 开头），避免误伤"
                    if (protectedPath(t)) return "路径 $t 是核心文件或整个存储，不允许用「$name」动它"
                }
            }
        }
        // 重定向写入
        for (m in Regex(">>?\\s*([^\\s|&;]+)").findAll(cmd)) {
            val t = m.groupValues[1]
            if (t == "/dev/null") continue
            if (!t.startsWith("/") || protectedPath(t)) return "不允许重定向写入到 $t"
        }
        return null
    }

    fun settingProblem(ns: String, key: String, value: String): String? {
        if (ns !in listOf("system", "global", "secure")) return "namespace 只能是 system/global/secure"
        if (!Regex("^[a-z][a-z0-9_.]{0,80}$").matches(key)) return "设置名不合法"
        if (BLOCKED_SETTING_KEYS.matches(key)) return "这个设置项（$key）会影响锁屏、安全、网络或让 FDS 失效，不允许改"
        if (!Regex("^[A-Za-z0-9_.,:/=@+ -]{0,120}$").matches(value)) return "值里有不允许的字符"
        return null
    }
}

/** 记录 AI 做过的可还原修改，供「一键还原」使用。 */
object RootUndo {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    private fun load(context: Context): MutableList<JsonObject> = try {
        (Json.parseToJsonElement(prefs(context).getString("root_undo", "[]") ?: "[]") as JsonArray).map { it as JsonObject }.toMutableList()
    } catch (e: Exception) {
        mutableListOf()
    }

    private fun save(context: Context, list: List<JsonObject>) {
        prefs(context).edit().putString("root_undo", JsonArray(list.takeLast(200)).toString()).apply()
    }

    fun addSetting(context: Context, ns: String, key: String, old: String?) {
        val l = load(context)
        l.add(buildJsonObject { put("type", "setting"); put("ns", ns); put("key", key); put("old", old ?: "") ; put("had", old != null) })
        save(context, l)
    }

    fun addApp(context: Context, pkg: String) {
        val l = load(context)
        if (l.none { (it["type"] as? JsonPrimitive)?.contentOrNull == "app" && (it["pkg"] as? JsonPrimitive)?.contentOrNull == pkg }) {
            l.add(buildJsonObject { put("type", "app"); put("pkg", pkg) })
            save(context, l)
        }
    }

    fun removeApp(context: Context, pkg: String) {
        save(context, load(context).filterNot { (it["type"] as? JsonPrimitive)?.contentOrNull == "app" && (it["pkg"] as? JsonPrimitive)?.contentOrNull == pkg })
    }

    fun count(context: Context): Int = load(context).size

    fun summary(context: Context): String {
        val l = load(context)
        val s = l.count { (it["type"] as? JsonPrimitive)?.contentOrNull == "setting" }
        return "系统设置修改 $s 项，卸载的预装应用 ${l.size - s} 个"
    }

    /** 从后往前撤销全部记录。要在后台线程调用。返回结果说明。 */
    fun restoreAll(context: Context): String {
        val l = load(context)
        if (l.isEmpty()) return "没有需要还原的修改"
        var ok = 0
        var fail = 0
        val left = mutableListOf<JsonObject>()
        for (item in l.asReversed()) {
            val type = (item["type"] as? JsonPrimitive)?.contentOrNull
            try {
                val cmd = if (type == "setting") {
                    val ns = (item["ns"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val key = (item["key"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val had = (item["had"] as? JsonPrimitive)?.contentOrNull == "true"
                    val old = (item["old"] as? JsonPrimitive)?.contentOrNull ?: ""
                    if (had) "settings put $ns $key '$old'" else "settings delete $ns $key"
                } else {
                    val pkg = (item["pkg"] as? JsonPrimitive)?.contentOrNull ?: continue
                    "pm install-existing --user 0 $pkg"
                }
                val (code, _) = ShizukuShell.run(cmd)
                if (code == 0) ok++ else { fail++; left.add(item) }
            } catch (e: Throwable) {
                fail++
                left.add(item)
            }
        }
        save(context, left.asReversed())
        return "已还原 $ok 项" + if (fail > 0) "，$fail 项没成功（需要高级权限处于可用状态，稍后再试）" else ""
    }
}

private fun schema(props: JsonObject, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun str(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun arg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

private fun d(id: String, name: String, desc: String, schema: JsonObject, ask: Boolean, risk: RiskLevel, ro: Boolean) =
    ToolDescriptor(
        id = id, version = 1, name = name, description = desc, inputSchema = schema,
        risk = risk, requiredCapabilities = setOf(Capability.SHIZUKU),
        approval = if (ask) ApprovalMode.ALWAYS else ApprovalMode.NEVER,
        timeoutMs = 40_000, readOnly = ro
    )

private fun runCmd(command: String): String {
    try {
        val (code, text) = ShizukuShell.run(command)
        if (code != 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "命令失败：" + text.take(300))
        return text
    } catch (e: ToolException) {
        throw e
    } catch (e: Throwable) {
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "高级权限没能执行它")
    }
}

/** root.shell：在护栏内执行一条 shell 命令。每次都要用户批准。 */
class RootShellTool : Tool {
    override val descriptor = d(
        "root.shell", "执行系统命令",
        "用高级权限（Root/Shizuku）执行一条 shell 命令，用于查看或调整系统底层状态（如 getprop、dumpsys、ls、cat、cmd、am、pm list 等）。" +
            "护栏：核心系统文件/分区、关键系统应用、锁屏安全类设置不允许碰；卸载应用用 root.debloat，改设置用 root.settings_put。" +
            "reason 写清楚为什么做、有什么影响、能不能还原。每次都会先问用户。",
        schema(buildJsonObject { put("command", str(400)); put("reason", str(200)) }, listOf("command", "reason")),
        true, RiskLevel.HIGH, false
    )

    override fun describeAction(arguments: JsonObject) =
        "执行命令：" + (arg(arguments, "command") ?: "") + "\n原因：" + (arg(arguments, "reason") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val cmd = arg(arguments, "command") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 command")
        RootGuard.checkShell(cmd)?.let { throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "护栏拒绝：$it") }
        val out = runCmd(cmd)
        return buildJsonObject { put("output", out.take(3000)) }
    }
}

/** root.settings_put：改系统设置，自动备份旧值，可一键还原。 */
class RootSettingsPutTool(private val context: Context) : Tool {
    override val descriptor = d(
        "root.settings_put", "修改系统设置",
        "修改 Android 系统设置项（settings put）。namespace 是 system/global/secure；改前会自动记下旧值，用户可在“高级权限”页一键还原。" +
            "例如 system screen_off_timeout 60000、global window_animation_scale 0.5。锁屏、安全、网络类设置项不允许改。",
        schema(buildJsonObject { put("namespace", str(10)); put("key", str(80)); put("value", str(120)) }, listOf("namespace", "key", "value")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) =
        "改系统设置：" + arg(arguments, "namespace") + " " + arg(arguments, "key") + " = " + arg(arguments, "value")

    override fun execute(arguments: JsonObject): JsonObject {
        val ns = arg(arguments, "namespace") ?: ""
        val key = arg(arguments, "key") ?: ""
        val value = arg(arguments, "value") ?: ""
        RootGuard.settingProblem(ns, key, value)?.let { throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "护栏拒绝：$it") }
        val old = try { runCmd("settings get $ns $key").trim() } catch (e: ToolException) { "null" }
        val had = old.isNotEmpty() && old != "null"
        if (had && !Regex("^[A-Za-z0-9_.,:/=@+ -]{0,120}$").matches(old)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "护栏拒绝：旧值格式特殊，无法安全备份")
        }
        RootUndo.addSetting(context, ns, key, if (had) old else null)
        runCmd("settings put $ns $key '$value'")
        return buildJsonObject { put("changed", key); put("old", if (had) old else "（原来没有）"); put("undo", "高级权限页可一键还原") }
    }
}

/** root.settings_get：读取系统设置。 */
class RootSettingsGetTool : Tool {
    override val descriptor = d(
        "root.settings_get", "读取系统设置",
        "读取一个系统设置项的当前值。namespace 是 system/global/secure。",
        schema(buildJsonObject { put("namespace", str(10)); put("key", str(80)) }, listOf("namespace", "key")),
        false, RiskLevel.LOW, true
    )

    override fun describeAction(arguments: JsonObject) = "读取设置：" + arg(arguments, "namespace") + " " + arg(arguments, "key")

    override fun execute(arguments: JsonObject): JsonObject {
        val ns = arg(arguments, "namespace") ?: ""
        val key = arg(arguments, "key") ?: ""
        if (ns !in listOf("system", "global", "secure") || !Regex("^[a-z][a-z0-9_.]{0,80}$").matches(key)) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "namespace 或 key 不合法")
        }
        return buildJsonObject { put("value", runCmd("settings get $ns $key").trim()) }
    }
}

/** root.debloat：卸载预装应用（只对当前用户，可恢复）。 */
class RootDebloatTool(private val context: Context) : Tool {
    override val descriptor = d(
        "root.debloat", "卸载预装应用",
        "为当前用户卸载一个手机自带的预装应用（可恢复，不会破坏系统分区）。package 是包名，先用 device.list_apps 查准确包名。" +
            "系统关键组件、当前桌面、输入法、无障碍服务和 FDS 自己会被护栏拒绝。用户自己安装的应用请用屏幕工具卸载。",
        schema(buildJsonObject { put("package", str(120)) }, listOf("package")), true, RiskLevel.HIGH, false
    )

    override fun describeAction(arguments: JsonObject) = "卸载预装应用（可恢复）：" + (arg(arguments, "package") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = arg(arguments, "package")?.trim().orEmpty()
        if (!Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$").matches(pkg)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "包名不合法")
        RootGuard.packageProblem(context, pkg)?.let { throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "护栏拒绝：$it") }
        val info = try { context.packageManager.getApplicationInfo(pkg, 0) } catch (e: Exception) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有安装这个应用")
        }
        if (info.flags and ApplicationInfo.FLAG_SYSTEM == 0) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "这不是预装应用，请让用户用普通方式卸载")
        }
        runCmd("pm uninstall -k --user 0 $pkg")
        RootUndo.addApp(context, pkg)
        return buildJsonObject { put("removed", pkg); put("undo", "可用 root.restore_app 或高级权限页一键还原") }
    }
}

/** root.restore_app：恢复被卸载的预装应用。 */
class RootRestoreAppTool(private val context: Context) : Tool {
    override val descriptor = d(
        "root.restore_app", "恢复预装应用",
        "恢复之前被 root.debloat 卸载的预装应用。",
        schema(buildJsonObject { put("package", str(120)) }, listOf("package")), true, RiskLevel.LOW, false
    )

    override fun describeAction(arguments: JsonObject) = "恢复预装应用：" + (arg(arguments, "package") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = arg(arguments, "package")?.trim().orEmpty()
        if (!Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$").matches(pkg)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "包名不合法")
        runCmd("pm install-existing --user 0 $pkg")
        RootUndo.removeApp(context, pkg)
        return buildJsonObject { put("restored", pkg) }
    }
}
