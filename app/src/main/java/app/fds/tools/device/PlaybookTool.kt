package app.fds.tools.device

import android.content.Context
import app.fds.Playbook
import app.fds.Tip
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** playbook：经验本。去别的应用做事之前先 get，成功做完后 save 一条走通的路线。只动 FDS 自己的数据。 */
class PlaybookTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "playbook", version = 1, name = "经验本",
        description = "在别的应用里做事的经验本。get：查某个应用的经验（app=应用名或包名，可选 goal=想做的事），有就照着走，少读屏；" +
            "save：成功做完后存一条（app、goal=做了什么，≤20字，steps=走通的路线，一句话写清点哪里、输入什么位置、等多久、在哪保存，≤500字，可选 pkg=包名）；" +
            "delete：删掉走不通的旧经验（app，可选 goal）；list。steps 里只写路线，不要写用户的个人内容、账号、密码。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject { put("type", "string") })
                put("app", buildJsonObject { put("type", "string"); put("maxLength", 60) })
                put("pkg", buildJsonObject { put("type", "string"); put("maxLength", 100) })
                put("goal", buildJsonObject { put("type", "string"); put("maxLength", 40) })
                put("steps", buildJsonObject { put("type", "string"); put("maxLength", Playbook.MAX_STEPS) })
            })
            put("required", JsonArray(listOf(JsonPrimitive("action"))))
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER,
        timeoutMs = 5_000,
        readOnly = false
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    override fun describeAction(arguments: JsonObject) = "经验本：" + arguments.str("action") + " " + arguments.str("app")

    private fun show(t: Tip): String {
        if (t.updated == 0L) return "【${t.app}｜${t.goal}｜FDS 自带】${t.steps}"
        val days = (System.currentTimeMillis() - t.updated) / 86_400_000L
        return "【${t.app}｜${t.goal}｜${if (days <= 0) "今天" else "${days} 天前"}存的】${t.steps}"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val msg: String = when (arguments.str("action")) {
            "get" -> {
                val app = arguments.str("app")
                if (app.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "需要 app（应用名或包名）")
                val hits = Playbook.find(Playbook.load(context) + Playbook.BUILTIN, app, arguments.str("goal"))
                if (hits.isEmpty()) "没有这个应用的经验，按平常的办法做；做成功后用 save 存一条。"
                else hits.joinToString("\n") { show(it) } + "\n（照着走；走不通就按平常办法摸索，成功后 save 覆盖旧的。）"
            }
            "save" -> {
                val app = arguments.str("app"); val goal = arguments.str("goal"); val steps = arguments.str("steps")
                if (app.isEmpty() || goal.isEmpty() || steps.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "需要 app、goal、steps")
                Playbook.save(context, Tip(app, arguments.str("pkg"), goal.take(40), steps.take(Playbook.MAX_STEPS), System.currentTimeMillis()))
                "已记下，下次做同样的事会先查它。"
            }
            "delete" -> {
                val n = Playbook.delete(context, arguments.str("app"), arguments.str("goal"))
                if (n > 0) "已删除 $n 条。" else "没有找到要删的经验。"
            }
            "list" -> Playbook.load(context).let { l ->
                if (l.isEmpty()) "还没有经验。" else l.joinToString("\n") { "${it.app}｜${it.goal}" }
            }
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 只能是 get / save / delete / list")
        }
        return buildJsonObject { put("message", msg) }
    }
}
