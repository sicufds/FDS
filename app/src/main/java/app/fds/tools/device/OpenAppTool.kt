package app.fds.tools.device

import android.content.Context
import android.content.Intent
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * device.open_app: asks Android to launch an installed app by package name.
 *
 * Important: a successful result means "the launch request was sent", not "the app is
 * on screen". Android can silently block launches from the background.
 */
class OpenAppTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "device.open_app",
        version = 1,
        name = "打开应用",
        description = "按 device.list_apps 返回的 package 和 instance_id 启动指定实例，twin=true 表示分身。不猜用户空间，不回退到原版。launch_requested 只表示请求已发，instance_verified=false 表示还不能确认前台实例；不确定时不要继续操作。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("package", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 255)
                })
                put("twin", buildJsonObject { put("type", "boolean") })
                put("instance_id", buildJsonObject { put("type", "string"); put("maxLength", 300) })
            })
            put("required", buildJsonArray { add("package") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 9_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "打开应用：" + packageOf(arguments) + (if ((arguments["twin"] as? JsonPrimitive)?.contentOrNull == "true" || (arguments["instance_id"] as? JsonPrimitive)?.contentOrNull?.contains("#clone:") == true) "（分身）" else "（原版）")

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = packageOf(arguments)
        if (!isValidPackageName(pkg)) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "invalid package name")
        }
        if (app.fds.core.execution.ScopedResourceContext.active()) {
            // No chooser inspection, popup dismissal, profile switching or follow-up screen capture.
            fun allowed() = pkg != appContext.packageName &&
                !app.fds.tools.screen.ScreenPrivacy.isProtected(pkg) &&
                app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg)
            if (!allowed() || arguments.keys != setOf("package"))
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "应用未授权或无法验证指定实例")
            val intent = appContext.packageManager.getLaunchIntentForPackage(pkg)
            if (intent == null || intent.component?.packageName != pkg || !allowed())
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "应用未授权或没有可用启动入口")
            if (!app.fds.side.SideScreen.launch(appContext, intent)) appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return buildJsonObject { put("launch_requested", true); put("package", pkg); put("verified", false) }
        }
        val instanceId = (arguments["instance_id"] as? JsonPrimitive)?.contentOrNull
        val requestedTwin = (arguments["twin"] as? JsonPrimitive)?.contentOrNull
        val twin = requestedTwin?.let { it == "true" } ?: (instanceId?.startsWith("$pkg#clone:") == true)
        if (instanceId != null && (if (twin) !instanceId.startsWith("$pkg#clone:") else instanceId != app.fds.AppLaunch.mainId(pkg)))
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "instance_id 与 package 或 twin 不一致")
        if (pkg == appContext.packageName) {
            if (twin) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不支持 FDS 自身的分身启动")
            // 1.9.110：以前直接报错，AI 只好回桌面一屏屏找 FDS；现在直接切回 FDS，并告诉它用 fds.open 直达某一页
            app.fds.FdsNav.open(appContext, "act")
            return buildJsonObject {
                put("launch_requested", true)
                put("package", pkg)
                put("hint", "已切回 FDS。要到 FDS 的某一页（能力测试、钱包、自检…）用 fds.open 一步直达，不用点底栏。")
            }
        }
        if (!app.fds.tools.screen.ScreenPrivacy.requestIfNeeded(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "the user does not allow the AI to use this app (whitelist by default). Do not try to work around it; tell the user: 这个应用不在白名单里，要让 AI 用它，请在 FDS「我的 → 右上角齿轮「设置」→ 应用黑白名单」里把它加进白名单。")
        }
        if (app.fds.side.SideScreen.current() != null) {
            if (twin) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "分身应用不能在你自己的屏幕上打开")
            val intent = appContext.packageManager.getLaunchIntentForPackage(pkg)?.takeIf { it.component?.packageName == pkg }
                ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "这个应用没有可以打开的入口")
            app.fds.side.SideScreen.launch(appContext, intent)
            val service = app.fds.tools.screen.FdsAccessibilityService.instance
            return buildJsonObject { put("launch_requested", true); put("package", pkg); put("on", "own"); if (service != null) app.fds.tools.screen.ScreenChange.glance(service, pkg, this) }
        }
        // Resolve only the requested, already authorized package through the shared system inventory.
        val inventory = app.fds.AppLaunch.inventory(appContext, includeClones = true, pkg = pkg) { it == pkg }
        val clones = inventory.filter { it.twin }
        val cloneKey = if (twin) app.fds.AppLaunch.selectClone(clones.mapNotNull { it.cloneKey }, pkg, instanceId) else null
        if (twin && cloneKey == null)
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "未找到唯一且由系统确认类型的分身实例。旧系统角标不构成身份；请用 device.list_apps 查询，不能打开原版或其他用户空间代替。")
        val requested = if (twin) clones.firstOrNull { it.cloneKey == cloneKey } else inventory.firstOrNull { !it.twin }
        val requestedEvidence = requested?.evidence ?: "current_profile"
        val profileSerial = requested?.profileSerial ?: if (!twin) app.fds.AppLaunch.currentProfileSerial(appContext) else null
        if (!app.fds.AppLaunch.launchInstance(appContext, pkg, twin, cloneKey?.id ?: instanceId)) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "系统未接受指定实例的启动请求；没有回退到其他实例。")
        }
        // A successful launch request is NOT evidence about which account is visible.
        app.fds.SocialAccounts.noteLaunch(pkg, twin)
        val distinctInstance = twin || clones.isNotEmpty()
        val choice = if (distinctInstance) null else try { app.fds.AppLaunch.awaitApp(appContext, pkg) } catch (e: Exception) { null }
        val service = app.fds.tools.screen.FdsAccessibilityService.instance
        return buildJsonObject {
            put("launch_requested", true)
            put("package", pkg)
            put("requested_instance_id", cloneKey?.id ?: app.fds.AppLaunch.mainId(pkg))
            put("requested_instance", if (twin) "分身" else "原版")
            put("requested_instance_evidence", requestedEvidence)
            profileSerial?.let { put("requested_profile_serial", it) }
            put("instance_verified", false)
            put("instance_requires_verification", distinctInstance)
            if (choice != null) {
                put("needs_choice", true)
                put("window_texts", choice)
            }
            if (distinctInstance) {
                // Accessibility package names cannot prove which profile is foreground.
                // No automatic screen read or popup click under an unverified profile.
                put("verified", false)
                put("hint", "已请求系统启动指定实例，但前台实例尚未核验。不要把相同包名或启动成功当成实例确认，不确定时停止操作。")
                if (app.fds.SocialGuard.isSocial(pkg)) put("account", "前台账号未确认，按用户账号处理。")
            } else {
                if (app.fds.SocialGuard.isSocial(pkg)) {
                    val prefs = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
                    put("account", when (app.fds.SocialAccounts.effective(prefs, pkg)) {
                        app.fds.SocialAccounts.ME -> "这里登录的是用户的账号：发送类按钮由用户自己按"
                        else -> "前台账号未确认，按用户账号处理。"
                    })
                }
                // Existing package-level observation is not instance-level verification.
                if (service != null && choice == null) app.fds.tools.screen.ScreenChange.glance(service, pkg, this)
                else put("verified", false)
                if (service != null && choice == null) app.fds.tools.screen.PopupGuard.dismiss(service)?.let {
                    put("popup_closed", "先替你关掉了弹窗（点了「" + it + "」），屏幕可能变了，要点东西前先 screen.read")
                }
            }
        }
    }

    private fun packageOf(arguments: JsonObject): String =
        (arguments["package"] as? JsonPrimitive)?.contentOrNull ?: ""
}
