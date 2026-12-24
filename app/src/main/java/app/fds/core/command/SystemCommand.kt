package app.fds.core.command

/**
 * 系统命令执行器（docs/FDS-CAGE.md 第 6 节）认得的命令。AI 按熟悉的写法写，这里要一字不差地对上其中一条，
 * 然后用核对过的部分重新拼成要执行的命令；对不上就拒绝，不去猜，也不把原文交给 shell。
 * 纯逻辑：准不准由 Core 决定，对象能不能动由工具再查。
 */
object SystemCommand {
    /** text：真正执行的命令。app：它动的或看的应用。before：执行前先跑这条，用 [undo] 从结果里算出还原命令。 */
    class Op internal constructor(val text: String, val what: String, val app: String?, val reads: Boolean, internal val form: Form, private val got: Map<String, String>) {
        val canUndo get() = form.undo != null
        val before: String? get() = form.before?.let(::fill)
        /** 还原用的命令；没有办法还原时为空。 */
        fun undo(was: String): String? = form.undo?.invoke(got, was)?.takeIf { runCatching { parse(it) }.isSuccess }
        private fun fill(s: String) = got.entries.fold(s) { a, (k, v) -> a.replace("<$k>", v) }
    }
    internal class Form(val write: String, val what: String, val reads: Boolean = false, val before: String? = null, val undo: ((Map<String, String>, String) -> String?)? = null) {
        val parts = write.split(' ')
    }
    class No(message: String) : Exception(message)

    private val SLOTS = mapOf(
        "app" to Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"),
        // 不含序列号、网络和安全相关的
        "prop" to Regex("ro\\.(product|build|board|hardware|soc|arch|zygote)(\\.[a-z0-9_.]+)?|persist\\.sys\\.(locale|timezone)|sys\\.boot_completed"),
        "ns" to Regex("system|global|secure"),
        "key" to Regex("[a-z][a-z0-9_.]{0,80}"),
        "value" to Regex("[A-Za-z0-9_.,:/=@+-]{1,120}"),
        "kind" to Regex("-3|-s|-d|-e"),
        "bucket" to Regex("active|working_set|frequent|rare|restricted"),
        "night" to Regex("yes|no|auto"),
        "radio" to Regex("wifi|bluetooth|data"),
        "on" to Regex("enable|disable")
    )
    private val BUCKETS = mapOf("5" to "active", "10" to "active", "20" to "working_set", "30" to "frequent", "40" to "rare", "45" to "restricted")
    private val FORMS = listOf(
        Form("getprop <prop>", "查看手机型号、系统版本等信息", true),
        Form("dumpsys battery", "查看电池", true),
        Form("dumpsys thermalservice", "查看温度", true),
        Form("dumpsys cpuinfo", "查看处理器占用", true),
        Form("dumpsys meminfo", "查看内存占用", true),
        Form("dumpsys meminfo <app>", "查看这个应用占多少内存", true),
        Form("dumpsys gfxinfo <app>", "查看这个应用的画面流畅度", true),
        Form("dumpsys package <app>", "查看这个应用的版本和权限", true),
        Form("dumpsys diskstats", "查看存储占用", true),
        Form("df -h", "查看剩余空间", true),
        Form("uptime", "查看开机多久", true),
        Form("top -b -n 1", "查看正在运行的程序", true),
        Form("wm size", "查看屏幕分辨率", true),
        Form("wm density", "查看屏幕密度", true),
        Form("pm list packages", "列出全部应用包名", true),
        Form("pm list packages <kind>", "列出应用包名（-3 自己装的，-s 系统的，-d 已停用的，-e 在用的）", true),
        Form("pm path <app>", "查看这个应用装在哪里", true),
        Form("am get-standby-bucket <app>", "查看系统给这个应用的后台等级", true),
        Form("settings get <ns> <key>", "查看一个系统设置", true),
        Form("am force-stop <app>", "强制停止这个应用"),
        Form("am kill <app>", "结束这个应用的后台"),
        Form("pm disable-user --user 0 <app>", "停用这个应用，图标会消失，数据保留", undo = { g, _ -> "pm enable --user 0 ${g["app"]}" }),
        Form("pm enable --user 0 <app>", "重新启用这个应用"),
        Form("am set-standby-bucket <app> <bucket>", "改这个应用的后台等级，restricted 限制最严", before = "am get-standby-bucket <app>", undo = { g, was -> BUCKETS[was.trim()]?.let { "am set-standby-bucket ${g["app"]} $it" } }),
        Form("cmd uimode night <night>", "切换深色模式", before = "cmd uimode night", undo = { _, was -> Regex("(yes|no|auto)\\s*$").find(was.trim())?.let { "cmd uimode night ${it.groupValues[1]}" } }),
        Form("svc <radio> <on>", "开关 WLAN、蓝牙或移动数据"),
        Form("settings put <ns> <key> <value>", "修改系统设置", before = "settings get <ns> <key>", undo = { g, was -> was.trim().let { w -> if (w == "null" || w.isEmpty()) "settings delete ${g["ns"]} ${g["key"]}" else "settings put ${g["ns"]} ${g["key"]} $w" } })
    )
    /** 只用来还原，不列给 AI。 */
    private val BACK = listOf(Form("settings delete <ns> <key>", "把系统设置恢复成没有设过"))

    /** 少写 --user 0 是最常见的写法，补上；其余一律要写全。 */
    private fun tidy(w: List<String>): List<String> = if (w.size == 3 && w[0] == "pm" && w[1] in setOf("disable-user", "enable")) listOf("pm", w[1], "--user", "0", w[2]) else w

    fun parse(raw: String): Op {
        val s = raw.trim(); if (s.isEmpty()) throw No("缺少命令。" + list())
        if (s.length > 300 || !Regex("[A-Za-z0-9_.,:/=@+\\- ]+").matches(s)) throw No("系统命令一次一条，不能有引号、管道、重定向这些符号。" + list())
        val w = tidy(s.split(' ').filter { it.isNotEmpty() }.let { if (it.first() in setOf("adb") && it.getOrNull(1) == "shell") it.drop(2) else it })
        for (f in FORMS + BACK) {
            if (f.parts.size != w.size) continue
            val got = LinkedHashMap<String, String>()
            if (f.parts.withIndex().all { (i, p) -> if (p.startsWith("<")) { val k = p.trim('<', '>'); got[k] = w[i]; SLOTS.getValue(k).matches(w[i]) } else p == w[i] })
                return Op(w.joinToString(" "), f.what, got["app"], f.reads, f, got)
        }
        val near = FORMS.filter { it.parts[0] == w.firstOrNull() }
        throw No("没有执行：不认识「$s」。" + if (near.isEmpty()) list() else "这样写才行：\n" + near.joinToString("\n") { it.write + "  — " + it.what })
    }

    fun list(): String = "\n可以用的系统命令（<app> 写包名）：\n" + FORMS.joinToString("\n") { it.write + "  — " + it.what }
    /** 测试用：每一条查看的命令各一个例子。 */
    internal fun samples(app: String) = FORMS.filter { it.reads }.map { it.write.replace("<app>", app).replace("<prop>", "ro.product.model").replace("<kind>", "-3").replace("<ns>", "global").replace("<key>", "device_name") }
    /** 给工具说明用的短清单。 */
    fun brief(reads: Boolean) = FORMS.filter { it.reads == reads }.joinToString("；") { it.write }
}
