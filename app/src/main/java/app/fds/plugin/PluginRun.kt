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
 * 插件的一次运行。由 [PluginLanes] 单独开一条线来跑，几个插件可以同时跑，各有各的画面、手指、模型、输出和停止。
 * 用户在本机点「运行」、打开用户选好的应用，或手机里的智能体按用户的话启动（见 [PluginAi]，要用户先在插件页打开「允许 AI 运行」）才会开始。
 */
internal class PluginRun(val plugin: Plugins.Plugin, private val code: String, private val call: PluginSession.Call? = null) : ChatBackend {
    @Volatile private var engine: PluginSandbox? = null
    @Volatile private var aborted = false
    @Volatile private var models: () -> Unit = {}
    @Volatile private var desk: LiveDesk? = null
    private val console = PluginConsole.of(plugin.id)

    /** 按了停止：隔离进程当场结束，写了死循环也停得下来。 */
    override fun abort() { aborted = true; val d = desk; Thread { d?.close() }.start(); engine?.close(); models() }
    /** 它不是 AI，只是借用任务的停止机制。 */
    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject = throw java.io.IOException("插件不能对话")

    /** 只能在后台线程调用。loop 带着这个插件的身份，每条命令都从它那里走。 */
    fun go(c: Context, loop: AgentLoop, ask: (String) -> Boolean, stopped: () -> Boolean): PluginSession.Outcome {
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
                val direct = LiveShare.on(c, plugin.id); if (direct && !LiveShare.ready()) console.line("（高级权限没有在运行，这次还是要你在系统窗口里点一下）")
                // 手机上只有一路画面，别的插件已经在看就一起用。没开过「直接看屏幕」的，仍然要用户点头
                val shared = LiveScreen.busy
                if (shared && !direct && !ask("插件「${plugin.manifest.title}」也要看屏幕，和正在看的插件用同一路画面。它仍然只看得到你允许的应用。")) throw IllegalStateException("你没有同意共享屏幕。")
                if (shared && LiveScreen.partial) console.line("（和另一个插件共用画面。那次要是只共享了一个应用，这里也只看得到那一个）")
                return LiveScreen.open(c, plugin.id, plugin.manifest.title, if (scale > 0) scale else LiveScreen.size(c).let { (w, h) -> maxOf(1, minOf(w, h) / 540).toFloat() }, direct && LiveShare.ready(), over) }
            override fun verdict(tool: String) = loop.pluginVerdict(tool)
            override fun step(tool: String, args: JsonObject): Pair<Boolean, String> { return refuse(tool, args)?.let { false to it } ?: mine { loop.pluginStep(tool, args) } }
            override fun give(name: String, data: ByteArray) { engine?.give(name, data) }
            override fun say(text: String) = console.line(text)
            override fun mark(f: Frame, names: List<String>, start: List<Marks.Box>): List<Marks.Box>? { refuse("screen.watch", JsonObject(emptyMap()))?.let { throw IllegalStateException(it) }
                return PluginMark.ask(app.fds.tools.screen.FdsAccessibilityService.instance ?: throw IllegalStateException("无障碍服务没有打开，不能请你标框"), "插件「${plugin.manifest.title}」请你帮忙", f, names, start, over) }
            /** 用户亲手选的才给，所以不再弹窗；但要写明用文件，被停用的插件也不能弹选择器。 */
            override fun pick(mime: String, many: Boolean, into: java.io.File): List<java.io.File> { refuse("fs.keep", JsonObject(emptyMap()))?.let { throw IllegalStateException(it) }
                loop.pluginVerdict("user.ask").let { if (it.verdict == app.fds.core.cage.CageGate.Verdict.DENY) throw IllegalStateException(it.reason) }; return PluginPick.open(c, mime, many, into, over) }
            override fun <T> within(block: () -> T): T = loop.pluginScope(block)
        })
        this.desk = desk; LiveDesk.put(desk); val book = Plugins.store(c, plugin.id)
        val out = try {
            val e = PluginSandbox.open(c); engine = e
            if (over()) { e.close(); PluginSession.STOPPED } else PluginSession(e, PluginSandbox.boot(c), object : PluginSession.Host {
                override val stopped get() = over()
                override fun command(text: String): Pair<Boolean, String> { return mine { loop.pluginCommand(text, plugin.manifest::refuse) } }
                override fun ask(question: String, options: List<String>): Pair<Boolean, String> {
                    val (ok, t) = mine { loop.pluginStep("user.ask", buildJsonObject { put("question", question.ifBlank { "请输入" }); if (options.size > 1) put("options", options.joinToString("|") { it.replace('|', ' ') }) }) }
                    val o = if (ok) try { Json.parseToJsonElement(t) as? JsonObject } catch (_: Exception) { null } else null
                    return if ((o?.get("answered") as? JsonPrimitive)?.contentOrNull == "true") true to (o["answer"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        else false to (if (ok) "用户没有回答" else t)
                }
                override fun sleep(seconds: Double) { val end = System.currentTimeMillis() + (seconds * 1000).toLong(); while (!over() && System.currentTimeMillis() < end) Thread.sleep(minOf(200L, maxOf(1L, end - System.currentTimeMillis()))) }
                override fun print(text: String) = console.line(text)
                override fun live(ask: JsonObject, queued: Long) = desk.run(ask, queued)
                override fun hands(tell0: (String) -> Unit) { tell = tell0 }
                override fun tool(ask: JsonArray, list: Boolean): Pair<Boolean, String> { val id = (ask.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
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
                        else { val v = console.panel.open(ask["items"] as? JsonArray ?: JsonArray(emptyList()), tell); PluginFloatService.raise(c, plugin.id); true to v.toString() } }
                    "set" -> { console.panel.set(ask); true to "" }
                    else -> { console.panel.close(); true to "" }
                } } catch (e: PluginPanel.Bad) { false to e.message.orEmpty() } catch (e: IllegalArgumentException) { false to e.message.orEmpty() }
            }).run(code, call)
        } catch (e: Exception) { if (over()) PluginSession.STOPPED else PluginSession.Outcome(false, e.message ?: "运行环境出错") } finally { try { book.flush() } catch (_: Exception) { }; engine?.close(); console.panel.close(); desk.close(); if (runner.isInitialized()) runner.value.close(); LiveDesk.remove(desk) }
        if (call == null && out.ok) PluginTools.known(c, plugin).takeIf { it.isNotEmpty() }?.let { l -> console.line("它给 AI 准备了 ${l.size} 个工具：${l.joinToString("、") { it.name }}。打开「允许 AI 运行」后，在对话里直接说要做的事。") }
        console.end(out)
        return out
    }
}

/** 一个插件最近一次运行的输出、结果和界面。只留最近的，免得一直打印把手机拖慢。 */
internal class PluginConsole private constructor(val id: String) {
    val lines = mutableStateListOf<String>()
    var running by mutableStateOf(false)
        private set
    var result by mutableStateOf<PluginSession.Outcome?>(null)
        private set
    /** 早先被去掉的行数。 */
    var dropped by mutableIntStateOf(0)
        private set
    /** 插件放在浮窗里的界面。 */
    val panel = PluginPanel()

    /** 只在界面线程调用。 */
    fun begin() { running = true; result = null; dropped = 0; lines.clear(); if (id !in live) live.add(id) }
    /** 没能开始。 */
    fun refuse(why: String) { running = false; result = PluginSession.Outcome(false, why); live.remove(id) }
    fun line(text: String) { ui.post { lines.add(text); while (lines.size > KEEP) { lines.removeAt(0); dropped++ } } }
    fun end(out: PluginSession.Outcome) { ui.post { running = false; result = out; live.remove(id) } }

    fun outcome(): String { val r = result
        return if (r == null || r == PluginSession.STOPPED) "已停止" else if (r.ok) lines.lastOrNull()?.take(200) ?: "运行完成" else (if (r.line > 0) "第 ${r.line} 行：" else "") + r.message }
    fun tail(): List<String> = lines.takeLast(8).map { it.take(300) } + if (!running && result != null) listOf(outcome().let { if (result!!.ok) "运行完成" else it }) else emptyList()

    companion object {
        private const val KEEP = 500
        private val ui = android.os.Handler(android.os.Looper.getMainLooper())
        private val all = java.util.concurrent.ConcurrentHashMap<String, PluginConsole>()
        fun of(id: String): PluginConsole = all.getOrPut(id) { PluginConsole(id) }
        fun forget(id: String) { all.remove(id) }
        /** 正在跑的，按开始的先后。界面线程上读写。 */
        val live = mutableStateListOf<String>()
    }
}
