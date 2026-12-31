package app.fds

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.AtomicFile
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.launcher.BuiltInShell
import app.fds.relay.LinkKeeper
import app.fds.relay.pair.PairingHost
import app.fds.tools.device.FdsNotificationListener
import app.fds.tools.screen.A11yHealth
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * FDS 自己的状态：每一项权限和服务现在怎样、上次怎样、什么时候变的、为什么。只记录和读取，不改任何东西。
 * 原因分两种：有证据的写「确定」，按前后情况猜的写「推测」；没有线索就写不明，不编。
 */
internal object StatusBook {
    /** broken：该有的有了，服务却不工作；没开不算坏。 */
    data class Item(val id: String, val name: String, val ok: Boolean, val state: String, val broken: Boolean = false, val fix: String = "")
    data class Was(val state: String, val ok: Boolean, val since: Long)
    /** after：上一次看到旧状态的时间；变化发生在 after 和 at 之间。 */
    data class Change(val at: Long, val after: Long, val id: String, val name: String, val from: String, val to: String, val wasOk: Boolean, val ok: Boolean, val why: String, val sure: Boolean)
    data class Book(val items: Map<String, Was> = emptyMap(), val changes: List<Change> = emptyList(), val seen: Long = 0, val boot: Int = -1, val version: String = "")
    /** 变化前后还发生了什么。exit：FDS 被结束的说明；shell：高级权限自己记下的断开说明。 */
    data class Clues(val rebooted: Boolean = false, val updated: String = "", val exit: String = "", val shell: String = "", val usb: Boolean = true)

    private const val KEEP = 80
    const val SWITCH = "sw_"

    // ---- 判断（纯逻辑，有测试） ----

    /** 服务会短暂断开又连回来，连着几次都一样才算变了。 */
    fun need(id: String) = when (id) { "advanced", "link" -> 4; "a11y", "notif" -> 2; else -> 1 }

    fun step(b: Book, now: Long, items: List<Item>, waiting: MutableMap<String, Pair<String, Int>>, clues: Clues): Book {
        val next = LinkedHashMap(b.items); val changes = ArrayList(b.changes)
        for (i in items) {
            val was = b.items[i.id]
            if (was == null) { next[i.id] = Was(i.state, i.ok, now); continue }
            if (was.state == i.state) { waiting.remove(i.id); continue }
            val n = waiting[i.id]?.takeIf { it.first == i.state }?.second ?: 0
            if (n + 1 < need(i.id)) { waiting[i.id] = i.state to n + 1; continue }
            waiting.remove(i.id); val (why, sure) = why(i, was, clues)
            changes.add(Change(now, b.seen, i.id, i.name, was.state, i.state, was.ok, i.ok, why, sure)); next[i.id] = Was(i.state, i.ok, now)
        }
        return b.copy(items = next, changes = changes.takeLast(KEEP), seen = now)
    }

    fun why(i: Item, was: Was, c: Clues): Pair<String, Boolean> {
        if (i.id.startsWith(SWITCH)) return "在 FDS 里改的（设置页或权限卡片）" to true
        val service = i.id in setOf("a11y", "notif", "advanced", "link")
        if (!service) return if (i.ok) "已在系统设置中允许" to true else "系统授权已收回：可能由用户收回，或因长期未使用由系统自动收回，FDS 无法区分" to false
        if (i.ok) return "已重新连接" to true
        if (i.id == "advanced") {
            if (c.rebooted) return "手机重启过。自带的高级权限服务每次重启后都要重新启动" to true
            if (c.shell.isNotEmpty()) return c.shell to true
            if (!c.usb) return "「USB 调试」未打开，服务会被系统结束" to false
        }
        if (i.id == "a11y" && !i.broken) return "系统设置中的无障碍开关已关闭：可能由用户关闭，或由手机系统清理时关闭，FDS 无法区分" to false
        if (i.id == "notif" && !i.broken) return "系统设置中的通知读取授权已关闭" to true
        val near = listOfNotNull(if (c.rebooted) "手机重启过" else null, c.exit.ifEmpty { null }, if (c.updated.isNotEmpty()) "FDS 刚更新到 ${c.updated}" else null)
        if (near.isNotEmpty()) return near.joinToString("；") + "，之后未恢复" to false
        return when (i.id) { "a11y" -> "开关还开着，系统停止了服务" to true; "link" -> "网络断开，或手机休眠后断网" to false; else -> "未找到线索" to false }
    }

    private fun time(t: Long) = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(t))
    private fun line(c: Change) = (if (c.after > 0 && c.at - c.after > 10 * 60_000) "${time(c.after)} 到 ${time(c.at)} 之间" else time(c.at)) + " ${c.name}：${c.from} → ${c.to}。${if (c.sure) "原因" else "推测"}：${c.why}"

    /** 给 AI 看的明细。先写不正常的，再写正常的、没开的，最后是变化记录。 */
    fun text(b: Book, now: List<Item>, head: String, history: Boolean): String {
        fun last(id: String) = b.changes.lastOrNull { it.id == id }
        val bad = now.filter { !it.ok && (it.broken || !it.id.startsWith(SWITCH) && last(it.id)?.wasOk == true) }; val off = now.filter { !it.ok && it !in bad }
        return buildString {
            append(head)
            append(if (bad.isEmpty()) "\n\n【不正常】没有" else "\n\n【不正常】${bad.size} 项")
            for (i in bad) { append("\n- ${i.name}：${i.state}。"); val c = last(i.id); val w = b.items[i.id]
                if (w != null && w.state != i.state) append("上次：${w.state}（记录时间 ${time(b.seen)}）。状态刚发生变化，原因正在核对，请在两分钟后查看。")
                else if (c != null) append("上次：${c.from}。变化时间：${time(c.at)}。${if (c.sure) "原因" else "推测"}：${c.why}。") else append("开始记录时就是这样。")
                if (i.fix.isNotEmpty()) append("恢复：${i.fix}。") }
            append("\n\n【正常】" + now.filter { it.ok }.joinToString("、") { it.name + if (it.state == "正常" || it.state == "已允许" || it.state == "开") "" else "（${it.state}）" }.ifEmpty { "没有" })
            append("\n\n【未开启】" + off.joinToString("、") { it.name }.ifEmpty { "没有" }); if (off.isNotEmpty()) append("\n未开启属于用户的选择，不视为故障。确有需要时请说明理由，由用户自行开启。")
            val n = if (history) KEEP else 10; val l = b.changes.takeLast(n).reversed()
            append("\n\n【变化记录】" + if (l.isEmpty()) "暂无" else l.joinToString("") { "\n- " + line(it) }); if (b.changes.size > n) append("\n更早的还有 ${b.changes.size - n} 条，写 history 看全部")
            append("\n\n此处仅供查看。所有开关只能由用户修改，不要自行点击。")
        }
    }

    // ---- 存取 ----

    fun write(b: Book): String = buildJsonObject {
        put("seen", b.seen); put("boot", b.boot); put("version", b.version)
        put("items", JsonObject(b.items.mapValues { (_, w) -> buildJsonObject { put("s", w.state); put("ok", w.ok); put("t", w.since) } }))
        put("changes", JsonArray(b.changes.map { c -> buildJsonArray { add(c.at); add(c.after); add(c.id); add(c.name); add(c.from); add(c.to); add(c.wasOk); add(c.ok); add(c.why); add(c.sure) } }))
    }.toString()
    fun read(s: String): Book = try {
        val o = Json.parseToJsonElement(s) as JsonObject; fun p(e: Any?) = e as JsonPrimitive
        Book((o["items"] as JsonObject).mapValues { (_, v) -> v as JsonObject; Was(p(v["s"]).content, p(v["ok"]).booleanOrNull == true, p(v["t"]).longOrNull ?: 0) },
            (o["changes"] as JsonArray).map { x -> x as JsonArray; Change(p(x[0]).longOrNull ?: 0, p(x[1]).longOrNull ?: 0, p(x[2]).content, p(x[3]).content, p(x[4]).content, p(x[5]).content, p(x[6]).booleanOrNull == true, p(x[7]).booleanOrNull == true, p(x[8]).content, p(x[9]).booleanOrNull == true) },
            p(o["seen"]).longOrNull ?: 0, p(o["boot"]).content.toIntOrNull() ?: -1, p(o["version"]).contentOrNull.orEmpty())
    } catch (_: Exception) { Book() }

    // ---- 手机上的 ----

    private const val HOME = "「我的」→ 右上角齿轮 → 工具与扩展"
    fun look(c: Context): List<Item> { val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); val l = ArrayList<Item>()
        fun may(id: String, name: String, ok: () -> Boolean) { val y = try { ok() } catch (_: Exception) { false }; l.add(Item(id, name, y, if (y) "已允许" else "没有允许", fix = "请用户到手机「设置 → 应用 → FDS」里允许")) }
        fun has(x: String) = c.checkSelfPermission(x) == PackageManager.PERMISSION_GRANTED
        l.add(when (A11yHealth.state(c)) { A11yHealth.OK -> Item("a11y", "无障碍服务", true, "正常"); A11yHealth.BROKEN -> Item("a11y", "无障碍服务", false, "开关已开启，服务已停止", true, "请用户到手机「设置 → 无障碍 → FDS」，关闭再打开"); else -> Item("a11y", "无障碍服务", false, "未开启", fix = "请用户到手机「设置 → 无障碍 → FDS」里打开") })
        val given = try { c.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(c, FdsNotificationListener::class.java)) } catch (_: Exception) { false }
        l.add(if (FdsNotificationListener.instance != null) Item("notif", "通知读取服务", true, "正常") else if (given) Item("notif", "通知读取服务", false, "已授权，服务未连接", true, "请用户在系统的通知使用权里把 FDS 关闭再打开") else Item("notif", "通知读取服务", false, "未授权", fix = "请用户在系统的通知使用权里允许 FDS"))
        val shell = BuiltInShell.state(); val how = "请用户到 $HOME → 高级权限，重新启动"
        l.add(if (shell == BuiltInShell.State.READY) Item("advanced", "高级权限", true, "正常") else if (app.fds.tools.shizuku.ShizukuShell.ready()) Item("advanced", "高级权限", true, "用 Shizuku 或 Root") else if (shell == BuiltInShell.State.OFF) Item("advanced", "高级权限", false, "服务未运行", !p.getBoolean("launcher_off", false), how) else Item("advanced", "高级权限", false, "未设置", fix = how))
        if (PairingHost.wanted(c)) l.add(if (PairingHost.shown == "已连接") Item("link", "外部连接", true, "正常") else Item("link", "外部连接", false, "未连接", true, "检查网络，打开 FDS 会立刻重连")) else l.add(Item("link", "外部连接", false, "未开启"))
        may("overlay", "悬浮窗") { Settings.canDrawOverlays(c) }; may("files", "所有文件访问") { app.fds.tools.files.FsGuard.hasAllFilesPermission() }; may("write", "修改系统设置") { Settings.System.canWrite(c) }
        may("battery", "后台不受省电限制") { LinkKeeper.unlimited(c) }; if (Build.VERSION.SDK_INT >= 33) may("post", "发送通知") { has(Manifest.permission.POST_NOTIFICATIONS) }
        may("contacts", "通讯录") { has(Manifest.permission.READ_CONTACTS) }; may("calendar", "日历") { has(Manifest.permission.READ_CALENDAR) }
        fun sw(k: String, name: String, on: Boolean) = l.add(Item(SWITCH + k, "开关·$name", on, if (on) "开" else "关"))
        for ((k, n) in listOf("allow_read" to "读取屏幕", "allow_touch" to "点击与滑动", "allow_type" to "输入文字", "allow_ocr" to "截图识字", "allow_settings" to "调整系统设置", "allow_clipboard" to "剪贴板", "allow_notif" to "读取通知", "allow_shizuku" to "使用高级权限")) sw(k, n, p.getBoolean(k, false))
        sw("allow_web", "联网", p.getBoolean("allow_web", true)); sw("files_mode", "文件管理", (p.getString("files_mode", "off") ?: "off") != "off")
        return l }

    @Volatile private var book = Book()
    private val began = System.currentTimeMillis()
    private val on = java.util.concurrent.atomic.AtomicBoolean()

    /** FDS 启动时调用一次。每半分钟看一眼，只在有变化或隔了 5 分钟时写文件。 */
    fun watch(c: Context) { if (!on.compareAndSet(false, true)) return
        Thread({
            val f = AtomicFile(File(c.filesDir, "status").apply { mkdirs() }.let { File(it, "book.json") })
            book = try { read(f.readFully().decodeToString()) } catch (_: Exception) { Book() }
            val boot = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1); val old = book; val waiting = HashMap<String, Pair<String, Int>>(); var wrote = 0L
            while (true) { try { Thread.sleep(30_000)
                val now = System.currentTimeMillis(); val fresh = now - began < 10 * 60_000 && old.seen > 0; val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
                val clues = Clues(fresh && old.boot >= 0 && boot != old.boot, if (fresh && old.version.isNotEmpty() && old.version != BuildConfig.VERSION_NAME) BuildConfig.VERSION_NAME else "",
                    if (fresh && p.getLong("last_exit_at", 0) > old.seen - 60_000) LinkKeeper.last(c) else "", BuiltInShell.lost(), BuiltInShell.usbDebugging(c))
                val b = step(book, now, look(c), waiting, clues).copy(boot = boot, version = BuildConfig.VERSION_NAME); val changed = b.changes != book.changes; book = b
                if (changed || now - wrote > 5 * 60_000) { val o = f.startWrite(); try { o.write(write(b).toByteArray()); f.finishWrite(o) } catch (e: Exception) { f.failWrite(o); throw e }; wrote = now }
            } catch (_: InterruptedException) { return@Thread } catch (_: Exception) { } }
        }, "fds-status").apply { isDaemon = true; start() } }

    /** 最近 7 天内 FDS 自己出错退出的原因。用户在页面上点过「确定」以后这里也还查得到。 */
    private fun crash(c: Context): String { val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); val at = p.getLong("last_crash_at", 0L); val why = p.getString("crash_brief", null)
        return if (why.isNullOrEmpty() || System.currentTimeMillis() - at > 7L * 86_400_000) "" else "\n上次出错退出的原因（${time(at)}）：$why" }

    fun report(c: Context, history: Boolean): String { val who = CageRuntime.caller()?.subject
        val head = "FDS ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} · 现在 ${time(System.currentTimeMillis())} · 这次从 ${time(began)} 开始运行" + LinkKeeper.exits(c).let { if (it.isEmpty()) "" else "\n最近几次中断：" + it.joinToString("") { x -> "\n- $x" } } + crash(c) +
            "\n" + MemoryLook.now(c) +
            (who?.let { try { "\n您的权限级别：" + CageAccess.summary(c, it) } catch (_: Exception) { "" } }.orEmpty())
        app.fds.net.Downloads.init(c)
        val got = app.fds.net.Downloads.items.takeLast(8).joinToString("") { i -> "\n- ${i.title}：" + when (i.phase) { app.fds.net.Downloads.Phase.RUN -> "正在下载"; app.fds.net.Downloads.Phase.PAUSED -> "用户已暂停"; app.fds.net.Downloads.Phase.FAILED -> "没有下完"; app.fds.net.Downloads.Phase.DONE -> "下载完成" + if (i.kind == app.fds.net.Downloads.Kind.PHONE) "，在「下载/FDS」，名字是 ${i.saved}" else "" } + (if (i.phase != app.fds.net.Downloads.Phase.DONE) " ${i.sized}" else "") + if (i.note.isEmpty()) "" else "（${i.note}）" }
        return text(book, look(c), head, history) + if (got.isEmpty()) "" else "\n\n【下载】$got" }
}

/** 只读：FDS 自己的状态明细。 */
class StatusTool(context: Context) : Tool {
    private val c = context.applicationContext
    override val descriptor = ToolDescriptor(id = "fds.status", version = 1, name = "查看 FDS 状态",
        description = "FDS 自己每一项权限和服务现在是否正常、上次是什么状态、什么时候变的、为什么变、怎么恢复。只读。工具报 capability_unavailable、突然点不了或无法读取屏幕、连接断过时，先看这个再告诉用户，不要猜。history=true 看全部变化记录。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { put("history", buildJsonObject { put("type", "boolean") }) }); put("required", buildJsonArray { }); put("additionalProperties", false) },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true)
    override fun describeAction(arguments: JsonObject) = "查看 FDS 状态"
    override fun execute(arguments: JsonObject) = buildJsonObject { put("text", StatusBook.report(c, (arguments["history"] as? JsonPrimitive)?.booleanOrNull == true)) }
}
