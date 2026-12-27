package app.fds.plugin

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ChatBackend
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 插件的一次运行。由 AgentRunner 当作一个任务来跑：同一时间只有一个任务，停止按钮、弹窗、终端、撤回都和智能体的任务一样。
 * 只有用户在本机点「运行」才会开始，智能体不能启动插件。
 */
internal class PluginRun(val plugin: Plugins.Plugin, private val code: String) : ChatBackend {
    @Volatile private var engine: PluginSandbox? = null
    @Volatile private var aborted = false
    @Volatile private var models: () -> Unit = {}

    /** 按了停止：隔离进程当场结束，写了死循环也停得下来。 */
    override fun abort() { aborted = true; val d = LiveDesk.now; Thread { d?.close() }.start(); engine?.close(); models() }
    /** 它不是 AI，只是借用任务的停止机制。 */
    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject = throw java.io.IOException("插件不能对话")

    /** 只能在后台线程调用。loop 带着这个插件的身份，每条命令都从它那里走。 */
    fun go(c: Context, loop: AgentLoop, pause: () -> Unit, stopped: () -> Boolean): PluginSession.Outcome {
        val over = { aborted || stopped() }
        val runner = lazy { ModelRunner(c.applicationContext) }; models = { if (runner.isInitialized()) runner.value.stop() }
        // 画面和手指在别的线程上取，问权限时仍然是这个插件的身份，一次一件
        val agent = app.fds.Workspaces.currentId(); val turn = Any(); var tell: (String) -> Unit = {}
        fun <T> mine(block: () -> T): T = synchronized(turn) { app.fds.Workspaces.withAgent(agent, block) }
        val desk = LiveDesk(plugin.subject, object : LiveDesk.Hands {
            override val context get() = c.applicationContext
            override fun hand(json: String) = tell(json)
            /** 先看写没写明要用模型，再看模块装没装。 */
            override fun models(): ModelRunner = refuse("model.open", JsonObject(emptyMap()))?.let { throw IllegalStateException(it) } ?: if (app.fds.OptionalPackage.MODEL.ready(c)) runner.value else throw IllegalStateException(ModelRunner.MISSING)
            override val stopped get() = over()
            private fun refuse(tool: String, args: JsonObject) = plugin.manifest.refuse(tool, args)
            override fun open(scale: Float): LiveScreen { refuse("screen.watch", JsonObject(emptyMap()))?.let { throw IllegalStateException(it) }
                loop.pluginVerdict("screen.watch").let { if (it.verdict == app.fds.core.cage.CageGate.Verdict.DENY) throw IllegalStateException(it.reason) }
                // 短边 540 左右：看得清，也算得快
                val direct = LiveShare.on(c, plugin.id); if (direct && !LiveShare.ready()) PluginConsole.line("（高级权限没有在运行，这次还是要你在系统窗口里点一下）")
                return LiveScreen.open(c, plugin.manifest.title, if (scale > 0) scale else LiveScreen.size(c).let { (w, h) -> maxOf(1, minOf(w, h) / 540).toFloat() }, direct && LiveShare.ready(), over) }
            override fun verdict(tool: String) = loop.pluginVerdict(tool)
            override fun step(tool: String, args: JsonObject): Pair<Boolean, String> { pause(); return refuse(tool, args)?.let { false to it } ?: mine { loop.pluginStep(tool, args) } }
            override fun give(name: String, data: ByteArray) { engine?.give(name, data) }
            override fun say(text: String) = PluginConsole.line(text)
            override fun mark(f: Frame, names: List<String>, start: List<Marks.Box>): List<Marks.Box>? { refuse("screen.watch", JsonObject(emptyMap()))?.let { throw IllegalStateException(it) }
                return PluginMark.ask(app.fds.tools.screen.FdsAccessibilityService.instance ?: throw IllegalStateException("无障碍服务没有打开，不能请你标框"), "插件「${plugin.manifest.title}」请你帮忙", f, names, start, over) }
            /** 用户亲手选的才给，所以不再弹窗；但要写明用文件，被停用的插件也不能弹选择器。 */
            override fun pick(mime: String, many: Boolean, into: java.io.File): List<java.io.File> { refuse("fs.keep", JsonObject(emptyMap()))?.let { throw IllegalStateException(it) }; pause()
                loop.pluginVerdict("user.ask").let { if (it.verdict == app.fds.core.cage.CageGate.Verdict.DENY) throw IllegalStateException(it.reason) }; return PluginPick.open(c, mime, many, into, over) }
            override fun <T> within(block: () -> T): T = loop.pluginScope(block)
        })
        LiveDesk.now = desk; val book = Plugins.store(c, plugin.id)
        val out = try {
            val e = PluginSandbox.open(c); engine = e
            if (over()) { e.close(); PluginSession.STOPPED } else PluginSession(e, PluginSandbox.boot(c), object : PluginSession.Host {
                override val stopped get() = over()
                override fun command(text: String): Pair<Boolean, String> { pause(); return mine { loop.pluginCommand(text, plugin.manifest::refuse) } }
                override fun ask(question: String, options: List<String>): Pair<Boolean, String> {
                    val (ok, t) = mine { loop.pluginStep("user.ask", buildJsonObject { put("question", question.ifBlank { "请输入" }); if (options.size > 1) put("options", options.joinToString("|") { it.replace('|', ' ') }) }) }
                    val o = if (ok) try { Json.parseToJsonElement(t) as? JsonObject } catch (_: Exception) { null } else null
                    return if ((o?.get("answered") as? JsonPrimitive)?.contentOrNull == "true") true to (o["answer"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        else false to (if (ok) "用户没有回答" else t)
                }
                override fun sleep(seconds: Double) { val end = System.currentTimeMillis() + (seconds * 1000).toLong(); while (!over() && System.currentTimeMillis() < end) Thread.sleep(minOf(200L, maxOf(1L, end - System.currentTimeMillis()))) }
                override fun print(text: String) = PluginConsole.line(text)
                override fun live(ask: JsonObject, queued: Long) = desk.run(ask, queued)
                override fun hands(tell0: (String) -> Unit) { tell = tell0 }
                override fun tool(ask: JsonArray, list: Boolean): Pair<Boolean, String> { pause(); val id = (ask.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
                    if (list) return true to JsonArray(loop.pluginTools().filter { d -> d.id !in PluginManifest.PAIRED && plugin.manifest.copy(permissions = PluginPermission.values().toSet()).refuse(d.id, JsonObject(emptyMap())) == null && (id.isEmpty() || listOf(d.id, d.name, d.description).any { it.contains(id, true) }) }
                        .map { d -> buildJsonObject { put("id", d.id); put("name", d.name); put("about", d.description.take(300)); put("args", d.inputSchema); put("open", plugin.manifest.refuse(d.id, JsonObject(emptyMap())) == null) } }).toString()
                    PluginManifest.PAIRED[id]?.let { return false to "请用 $it，它和画面、手指是一套的。" }
                    val args = ask.getOrNull(1) as? JsonObject ?: JsonObject(emptyMap())
                    return plugin.manifest.refuse(id, args)?.let { false to it } ?: mine { loop.pluginStep(id, args) } }
                override fun store(ask: JsonArray): Pair<Boolean, String> = try { val k = (ask.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    when ((ask[0] as? JsonPrimitive)?.contentOrNull) { "get" -> true to book.get(k).toString(); "set" -> { book.set(k, ask.getOrNull(2) ?: kotlinx.serialization.json.JsonNull); true to "null" }; else -> true to JsonArray(book.keys().map { JsonPrimitive(it) }).toString() }
                } catch (e: IllegalArgumentException) { false to e.message.orEmpty() } catch (e: IllegalStateException) { false to e.message.orEmpty() } catch (_: java.io.IOException) { false to "没有存下来，手机空间可能不够" }
                override fun panel(ask: JsonObject, tell: (String, JsonPrimitive) -> Unit): Pair<Boolean, String> = try { when ((ask["op"] as? JsonPrimitive)?.contentOrNull) {
                    "open" -> { if (!android.provider.Settings.canDrawOverlays(c)) false to "要先在插件页点一次「浮窗」，允许 FDS 显示在其他应用上层，才能显示界面。"
                        else { val v = PluginPanel.open(ask["items"] as? JsonArray ?: JsonArray(emptyList()), tell); PluginFloatService.raise(c, plugin.id); true to v.toString() } }
                    "set" -> { PluginPanel.set(ask); true to "" }
                    else -> { PluginPanel.close(); true to "" }
                } } catch (e: PluginPanel.Bad) { false to e.message.orEmpty() } catch (e: IllegalArgumentException) { false to e.message.orEmpty() }
            }).run(code)
        } catch (e: Exception) { if (over()) PluginSession.STOPPED else PluginSession.Outcome(false, e.message ?: "运行环境出错") } finally { try { book.flush() } catch (_: Exception) { }; engine?.close(); PluginPanel.close(); desk.close(); if (runner.isInitialized()) runner.value.close(); LiveDesk.now = null }
        PluginConsole.end(out)
        return out
    }
}

/** 插件页下面的输出。只留最近的，免得一直打印把手机拖慢。 */
internal object PluginConsole {
    private const val KEEP = 500
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    val lines = mutableStateListOf<String>()
    /** 这些输出是哪个插件的。 */
    var of by mutableStateOf<String?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var result by mutableStateOf<PluginSession.Outcome?>(null)
        private set
    /** 早先被去掉的行数。 */
    var dropped by mutableIntStateOf(0)
        private set

    fun begin(id: String) { of = id; running = true; result = null; dropped = 0; lines.clear() }
    /** 没能开始。 */
    fun refuse(why: String) { running = false; result = PluginSession.Outcome(false, why) }
    fun line(text: String) { ui.post { lines.add(text); while (lines.size > KEEP) { lines.removeAt(0); dropped++ } } }
    fun end(out: PluginSession.Outcome) { ui.post { running = false; result = out } }
}
