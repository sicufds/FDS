package app.fds.plugin

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.ToolDescriptor
import app.fds.mcp.McpBook
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 用户自己添加的工具，来自插件和外部 MCP 服务。智能体看到的是一个个单独的工具（own.名字），
 * 真正执行时一律改写成 plugin.call 或 mcp.call，由权限核心按已经归好类的那两个工具判断：加多少工具都不会多出没归类的能力。
 */
object OwnTools {
    const val PREFIX = "own."
    const val PREFIX_NAME = "own_"
    const val GROUP = "own"
    /** 不多时直接放进清单；再多就按需打开或搜出来，免得每一步都白发。 */
    const val ALWAYS = 12

    /** from：谁提供的，写进说明里。to + key：真正要用的工具和它的对象。 */
    class Entry(val id: String, val from: String, val about: String, val schema: JsonObject, val to: String, val key: String, val tool: String) {
        val descriptor = ToolDescriptor(id = id, version = 1, name = from, description = about, inputSchema = schema, risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.ALWAYS, timeoutMs = 120_000, readOnly = false)
        fun route(args: JsonObject): Pair<String, JsonObject> = to to buildJsonObject { put(if (to == "mcp.call") "server" else "plugin", key); put("tool", tool); put("args", args) }
    }

    /** 名字只留模型接口都认的字，最长 48。 */
    private fun clean(s: String) = s.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(48).ifEmpty { "tool" }

    /** 重名的都带上来源的编号：加减别的工具时，名字不会换到另一个工具头上。 */
    internal fun name(raw: List<Entry>): List<Entry> { val twice = raw.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys
        val once = HashSet<String>()
        return raw.mapNotNull { e -> val id = if (e.id in twice) e.id + "_" + clean(e.key).takeLast(4) else e.id; if (!once.add(id)) null else if (id == e.id) e else Entry(id, e.from, e.about, e.schema, e.to, e.key, e.tool) } }

    fun entry(from: String, about: String, schema: JsonObject, to: String, key: String, tool: String) = Entry(PREFIX + clean(tool), from, about, schema, to, key, tool)

    /** 外面来的参数说明不一定完整：模型接口要求最外层是 object。 */
    fun schema(s: JsonObject): JsonObject = JsonObject(s.filterKeys { it != "\$schema" } + ("type" to JsonPrimitive("object")) + ("properties" to (s["properties"] as? JsonObject ?: JsonObject(emptyMap()))) + ("required" to (s["required"] as? JsonArray ?: JsonArray(emptyList()))))

    @Volatile private var last: Pair<Pair<Int, Int>, List<Entry>>? = null

    /** 现在有哪些。只能在后台线程调用：第一次要读插件的代码。 */
    @Synchronized fun now(c: Context): List<Entry> {
        val at = Plugins.changes.value to McpBook.changes.value; last?.takeIf { it.first == at }?.let { return it.second }
        var busy = false
        val mine = Plugins.all(c).filter { PluginAllow.on(c, it.id) }.flatMap { p -> PluginTools.of(c, p).also { if (it.error == PluginTools.BUSY) busy = true }.tools.map { t -> entry("插件「${p.manifest.title}」的工具", t.about, t.schema, "plugin.call", p.id, t.name) } }
        val far = McpBook.list(c).filter { it.on }.flatMap { s -> s.tools.map { t -> entry("外部服务「${s.title}」的工具", "（外部服务 ${s.title} 提供）" + t.about.ifEmpty { t.name }, schema(t.schema), "mcp.call", s.id, t.name) } }
        return name(mine + far).also { if (!busy) last = at to it }
    }
}
