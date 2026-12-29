package app.fds.plugin

import android.content.Context
import app.fds.modules.ContentArchive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 插件给 AI 准备的工具。写在代码里：tool("名字", { about, args }, async a => 结果)。
 * 清单不另存一份说明，每次都从代码里读出来，所以安装包的签名同时管着它，代码和说明不会对不上。
 * 声明工具不带来任何权限：工具里的每一步仍按这个插件的信任级别判断。
 */
internal object PluginTools {
    /** schema：参数说明，给 AI 看的 JSON Schema。 */
    data class Spec(val name: String, val about: String, val schema: JsonObject)
    /** error：声明写错了，或代码本身有错。 */
    data class Menu(val tools: List<Spec>, val error: String = "")

    const val MAX = 20
    private const val MAX_ARGS = 12
    private val NAME = Regex("[a-z][a-z0-9_]{1,39}")
    private val ARG = Regex("[A-Za-z][A-Za-z0-9_]{0,39}")
    private val TYPES = setOf("string", "number", "integer", "boolean", "object", "array")
    /** 代码里没有 tool( 就不用开环境去问。 */
    fun mentions(code: String) = Regex("(?<![\\w.$])tool\\s*\\(").containsMatchIn(code)

    private class Bad(message: String) : Exception(message)

    fun parse(json: String, code: String): Menu {
        val o = try { Json.parseToJsonElement(json) as JsonObject } catch (_: Exception) { return Menu(emptyList(), "无法读取它声明了哪些工具") }
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val tools = try { (o["tools"] as? JsonArray).orEmpty().map { spec(it as JsonObject) } } catch (e: Bad) { return Menu(emptyList(), e.message.orEmpty()) }
        if (tools.size > MAX) return Menu(emptyList(), "一个插件最多 $MAX 个工具")
        // 声明之后才出的错不碍事：那时它要的东西都没给它，出错很正常
        if (tools.isEmpty() && s("error").isNotEmpty()) return PluginErrors.runtime(s("error"), s("stack"), code).let { Menu(emptyList(), (if (it.line > 0) "第 ${it.line} 行：" else "") + it.message) }
        if (tools.isEmpty()) return Menu(emptyList(), "没有读到工具。tool(…) 要写在代码最前面，在第一个 await 之前")
        return Menu(tools)
    }

    private fun spec(o: JsonObject): Spec {
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        val name = s("name"); if (!NAME.matches(name)) throw Bad("工具名「${name.take(40)}」不能用：只能是小写英文字母、数字和下划线，2 到 40 个字，比如 find_package")
        val about = s("about"); if (about.isEmpty()) throw Bad("工具 $name 没有写 about。用一句话说明它做什么、什么时候用，AI 才会用它")
        val args = o["args"] as? JsonObject ?: throw Bad("工具 $name 的 args 要写成 { 名字: \"说明\" }")
        if (args.size > MAX_ARGS) throw Bad("工具 $name 的参数过多，最多 $MAX_ARGS 个")
        val need = ArrayList<String>(); val props = LinkedHashMap<String, JsonElement>()
        for ((k, v) in args) {
            if (!ARG.matches(k)) throw Bad("工具 $name 的参数名「${k.take(40)}」不能用：只能是英文字母、数字和下划线")
            val d = v as? JsonObject; val type = (d?.get("type") as? JsonPrimitive)?.contentOrNull ?: "string"
            if (d == null && (v as? JsonPrimitive)?.isString != true) throw Bad("工具 $name 的参数 $k 要写成一句说明，或者 { about, type, optional, options }")
            if (type !in TYPES) throw Bad("工具 $name 的参数 $k：没有 ${type.take(20)} 这种类型。可以用 ${TYPES.joinToString("、")}")
            val tip = ((if (d == null) v else d["about"]) as? JsonPrimitive)?.contentOrNull.orEmpty().take(300)
            val options = (d?.get("options") as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString } ?: throw Bad("工具 $name 的参数 $k：options 里只能写文字") }
            if ((d?.get("optional") as? JsonPrimitive)?.booleanOrNull != true) need.add(k)
            props[k] = buildJsonObject { put("type", type); if (tip.isNotEmpty()) put("description", tip); if (options != null) put("enum", JsonArray(options)); if (type == "array") put("items", buildJsonObject { put("type", "string") }) }
        }
        return Spec(name, about.take(600), buildJsonObject { put("type", "object"); put("properties", JsonObject(props)); put("required", JsonArray(need.map(::JsonPrimitive))) })
    }

    /** 参数对不对。返回空表示可以用；否则是写给 AI 看的理由。 */
    fun problem(s: Spec, args: JsonObject): String? {
        val props = s.schema["properties"] as JsonObject; val need = (s.schema["required"] as JsonArray).map { (it as JsonPrimitive).content }
        need.firstOrNull { args[it] == null || args[it] is JsonNull }?.let { return "少了参数 $it。它要：${props.keys.joinToString("、")}" }
        for ((k, v) in args) {
            val p = props[k] as? JsonObject ?: return "没有 $k 这个参数。它只要：${props.keys.joinToString("、").ifEmpty { "什么都不用" }}"
            if (v is JsonNull) continue
            val t = (p["type"] as JsonPrimitive).content; val x = v as? JsonPrimitive
            val ok = when (t) { "string" -> x?.isString == true; "number" -> x != null && !x.isString && x.doubleOrNull != null; "integer" -> x != null && !x.isString && x.longOrNull != null
                "boolean" -> x != null && !x.isString && x.booleanOrNull != null; "object" -> v is JsonObject; else -> v is JsonArray }
            if (!ok) return "参数 $k 要是 $t"
            val some = p["enum"] as? JsonArray; if (some != null && v !in some) return "参数 $k 只能是：${some.joinToString("、") { (it as JsonPrimitive).content }}"
        }
        return null
    }

    // ---- 从代码里读，读过的记着 ----

    private val seen = ConcurrentHashMap<String, Pair<String, Menu>>()
    private val clock by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fds-plugin-menu").apply { isDaemon = true } } }

    /** 已经读过的清单，不开环境，界面上可以直接用。 */
    fun known(c: Context, p: Plugins.Plugin): List<Spec> = seen[p.id]?.takeIf { it.first == mark(c, p) }?.second?.tools.orEmpty()
    private fun mark(c: Context, p: Plugins.Plugin) = try { ContentArchive.digest(Plugins.code(c, p.id).toByteArray()) } catch (_: Exception) { "" }

    /** 只能在后台线程调用。 */
    fun of(c: Context, p: Plugins.Plugin): Menu {
        val code = try { Plugins.code(c, p.id) } catch (_: Exception) { return Menu(emptyList(), "插件已不在了") }
        val m = ContentArchive.digest(code.toByteArray()); seen[p.id]?.takeIf { it.first == m }?.let { return it.second }
        val got = read(c, code)
        // 手机一时开不了环境不算数，下次再读
        if (got.error != BUSY) seen[p.id] = m to got
        return got
    }

    /** 走一遍代码，读出清单。停不下来的 8 秒后关掉。 */
    fun read(c: Context, code: String): Menu {
        if (!mentions(code)) return Menu(emptyList())
        val e = try { PluginSandbox.open(c) } catch (x: Exception) { return Menu(emptyList(), if (x.message == PluginSandbox.TOO_OLD) PluginSandbox.TOO_OLD else BUSY) }
        val stop = clock.schedule({ try { e.close() } catch (_: Exception) { } }, 8, TimeUnit.SECONDS)
        return try { PluginSession.menu(e, PluginSandbox.boot(c), code) } finally { stop.cancel(false) }
    }
    fun forget(id: String) { seen.remove(id) }
    const val BUSY = "现在开不了运行环境，过一会儿再试"
}
