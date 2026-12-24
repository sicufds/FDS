package app.fds.tools.device

import android.content.Context
import android.content.ComponentName
import app.fds.core.execution.ScopedResourceContext
import android.content.Intent
import android.net.Uri
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolException
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 1.9.260 device.open_link：直达应用里的某个页面（地图导航、应用商店详情、邮件草稿、应用自己的链接等），
 * 比打开应用再一步步点快得多。只是“打开页面”，不带任何附加数据。
 * 和点屏幕同一套边界：接管链接的应用是钱相关、在黑名单或不在白名单里，就不打开。
 */
class OpenLinkTool(context: Context) : Tool {
    private val appContext = context.applicationContext
    private val banned = setOf("file", "content", "intent", "javascript", "data", "android-app", "about", "blob")
    private val moneyWords = listOf("pay", "bank", "wallet", "alipay", "unionpay", "wxpay", "transfer")

    override val descriptor = quickDescriptor(
        "device.open_link", "直达应用页面",
        "用链接直接打开应用里的某个页面，比打开应用再一步步点快得多。例如：geo:0,0?q=米兰大教堂（地图搜索）、" +
            "google.navigation:q=米兰中央车站（导航）、market://details?id=包名（商店详情）、mailto:地址?subject=…（只是草稿，不发送）、" +
            "应用自己的链接（如 https://应用网址/… 会由应用接管）。不确定链接格式就别猜，改用 device.open_app + 屏幕工具。" +
            "支付、银行类链接和不允许的应用会被拒绝。package 可选：指定由哪个应用打开。",
        schemaOf(buildJsonObject { put("url", strProp(800)); put("package", strProp(120)) }, listOf("url"))
    )

    override fun describeAction(arguments: JsonObject): String = "直达：" + (strOf(arguments, "url") ?: "").take(120)

    override fun execute(arguments: JsonObject): JsonObject {
        val raw = strOf(arguments, "url")?.trim().orEmpty()
        val uri = Uri.parse(raw)
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme.isEmpty() || scheme in banned) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "this kind of link is not allowed")
        if (moneyWords.any { scheme.contains(it) }) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "payment and banking links are never opened")
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        val pkg = strOf(arguments, "package")?.trim().orEmpty()
        if (pkg.isNotEmpty()) intent.setPackage(pkg)
        val pm = appContext.packageManager
        if (ScopedResourceContext.active()) {
            // No implicit resolver, chooser or fallback. Check the requested package
            // before querying its activities, then pin a unique exported component.
            fun allowed() = pkg.isNotBlank() && pkg != appContext.packageName &&
                !ScreenPrivacy.isProtected(pkg) && ScopedResourceContext.allowsScreen(pkg)
            if (!allowed()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED,
                "受限角色的链接必须指定明确允许的 package。")
            val candidates = try {
                pm.queryIntentActivities(intent, 0).mapNotNull { r ->
                    r.activityInfo?.takeIf { it.packageName == pkg && it.exported && it.enabled }
                        ?.let { ComponentName(it.packageName, it.name) }
                }.distinct()
            } catch (_: Exception) { emptyList() }
            val component = candidates.singleOrNull() ?: throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED,
                "链接没有唯一可核验的目标组件；不改用其他应用。")
            if (!allowed()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "目标权限已变化")
            intent.component = component
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!app.fds.side.SideScreen.launch(appContext, intent)) try { appContext.startActivity(intent) } catch (_: Exception) {
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "系统未确认启动；不自动重试。")
            }
            return buildJsonObject {
                put("launch_requested", true)
                put("verified", false)
                put("handled_by", pkg)
            }
        }
        val targets = try { pm.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }.distinct() } catch (e: Exception) { emptyList() }
        if (targets.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no app on this phone can open this link")
        val blocked = targets.filter { ScreenPrivacy.isProtected(it) }
        if (blocked.isNotEmpty() && (targets.size == blocked.size || pkg.isNotEmpty()))
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "the app for this link is not allowed: " + blocked.joinToString(", "))
        // 有多个应用能开、其中有不允许的：只交给允许的第一个，不弹选择框
        if (blocked.isNotEmpty() && pkg.isEmpty()) intent.setPackage(targets.first { it !in blocked })
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!app.fds.side.SideScreen.launch(appContext, intent)) try { appContext.startActivity(intent) } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused to open the link")
        }
        return buildJsonObject {
            put("launch_requested", true); put("verified", false)
            put("handled_by", intent.`package` ?: targets.joinToString(","))
            put("next", "用 screen.read 确认打开的是不是想要的页面")
        }
    }
}
