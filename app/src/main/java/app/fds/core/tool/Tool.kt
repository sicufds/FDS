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

/** strict：没在 [ToolBook] 登记的不收，记进 [unlisted]。正式的 FDS 一律用 strict，测试可以放假工具。 */
class ToolRegistry(private val strict: Boolean = false) {
    private val tools = LinkedHashMap<String, Tool>()

    /** 重名的工具 id：保留先注册的，记下来，绝不能因为重名让整个应用启动就闪退。 */
    val duplicates = mutableListOf<String>()

    val unlisted = mutableListOf<String>()

    @Synchronized fun register(tool: Tool) {
        val id = tool.descriptor.id
        if (strict && ToolBook[id] == null && id !in app.fds.core.cage.ToolEffects.ROUTED) { unlisted.add(id); return }
        if (id in tools) {
            duplicates.add(id)
            return
        }
        tools[id] = tool
    }

    /** 只给插件用的：每一步照样经过权限核心，但不出现在任何智能体的工具清单里，外部 AI 也调不到。 */
    fun pluginOnly(id: String): Boolean = ToolBook[id]?.who == For.PLUGIN

    /** 实验开关关掉时立即摘掉；只用于用户在界面上切换的实验工具。 */
    @Synchronized fun unregister(id: String) { tools.remove(id) }

    @Synchronized fun get(id: String): Tool? = tools[id]

    @Synchronized fun descriptors(): List<ToolDescriptor> = tools.values.map { it.descriptor }.filterNot { pluginOnly(it.id) }
}
