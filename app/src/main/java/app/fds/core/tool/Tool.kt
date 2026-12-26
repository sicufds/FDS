package app.fds.core.tool

import kotlinx.serialization.json.JsonObject

/** A device capability exposed to external Agents. Never exposed to them directly. */
interface Tool {
    val descriptor: ToolDescriptor

    /** Human-readable sentence shown to the user in the approval sheet. */
    fun describeAction(arguments: JsonObject): String

    /** 参数格式对，但写的内容一看就做不了：返回原因，不问用户、也不执行。没问题返回空。 */
    fun problem(arguments: JsonObject): String? = null

    /** Arguments have already been validated against the schema when this is called. */
    fun execute(arguments: JsonObject): JsonObject
}

/**
 * A tool throws this to report a failure with a stable error code.
 * The message must be written by the tool author and must not contain argument values.
 */
class ToolException(val code: String, override val message: String) : Exception(message)

class ToolRegistry {
    private val tools = LinkedHashMap<String, Tool>()

    /** 重名的工具 id：保留先注册的，记下来，绝不能因为重名让整个应用启动就闪退。 */
    val duplicates = mutableListOf<String>()

    @Synchronized fun register(tool: Tool) {
        val id = tool.descriptor.id
        if (id in tools) {
            duplicates.add(id)
            return
        }
        tools[id] = tool
    }

    /** 只给插件用的：每一步照样经过权限核心，但不出现在任何智能体的工具清单里，外部 AI 也调不到。 */
    @Synchronized fun registerForPlugins(tool: Tool) { register(tool); pluginOnly.add(tool.descriptor.id) }
    @Synchronized fun pluginOnly(id: String): Boolean = id in pluginOnly
    private val pluginOnly = HashSet<String>()

    /** 实验开关关掉时立即摘掉；只用于用户在界面上切换的实验工具。 */
    @Synchronized fun unregister(id: String) { tools.remove(id) }

    @Synchronized fun get(id: String): Tool? = tools[id]

    @Synchronized fun descriptors(): List<ToolDescriptor> = tools.values.map { it.descriptor }.filter { it.id !in pluginOnly }
}
