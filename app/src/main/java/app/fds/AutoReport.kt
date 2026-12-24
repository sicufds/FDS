package app.fds

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 1.9.13：自动汇报。不靠模型自己想起来说，FDS 看她正在做哪一类事，用一句大白话告诉用户。
 * 同一类事连着做只说一次（连写三个文件不会刷屏）。纯逻辑，方便测试。
 */
object AutoReport {
    private fun s(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    private fun short(p: String) = p.substringAfterLast('/').take(40)

    /** 这一步属于哪一类（用来去重）和要说的话；不值得说的返回 null。 */
    fun line(toolId: String, a: JsonObject): Pair<String, String>? = when {
            toolId == "code.ls" || toolId == "code.grep" || toolId == "code.read" || toolId == "ws.zip" || toolId == "file.inspect" ->
            "look" to "先看看现有的东西" + s(a, "path").let { if (it.isEmpty()) "" else "：" + short(it) }
        toolId == "code.write" || toolId == "code.edit" -> "write:" + short(s(a, "path")) to "正在写 " + short(s(a, "path")).ifEmpty { "代码" }
        toolId == "code.exec" || toolId == "code.run" -> "run" to "运行一下，看看结果" + s(a, "purpose").let { if (it.isEmpty()) "" else "（" + it.take(30) + "）" }
        toolId == "code.phone" -> "phone" to "用脚本一次做好几步手机操作"
        toolId == "web.search" -> "web" to "上网查一下：" + s(a, "query").take(30)
        toolId == "web.fetch" -> "web" to "读一下网页资料"
        toolId == "gh.pull" -> "gh" to "把代码拉下来"
        toolId == "gh.push" || toolId == "dev.ship" -> "ship" to "提交代码，开始打包"
        toolId == "gh.runs" -> "wait" to "等云端打包完成"
        toolId == "gh.run_log" -> "fix" to "打包报错了，看看哪里出了问题"
        toolId == "ws.import" -> "import" to "把文件拿进工作区"
        toolId == "ws.export" -> "export" to "把做好的东西存到手机上"
        toolId == "vision.look" -> "vision" to "让看图模型帮我看看效果"
        toolId == "image.gen" -> "gen" to "画一张图"
        toolId == "device.open_app" -> "app" to "打开应用"
        toolId == "webtool.create" -> "tool" to "做成一个小工具"
        toolId == "fs.search" || toolId == "fs.list" -> "find" to "在手机里找文件"
        else -> null
    }

    private var lastKind = ""

    /** 在做每一步之前调用；和上一步是同一类就不说。 */
    fun onStep(toolId: String, a: JsonObject) {
        val (kind, text) = line(toolId, a) ?: return
        val say = synchronized(this) { if (kind == lastKind) false else { lastKind = kind; true } }
        if (say) try { TaskConsole.addThought(text) } catch (e: Throwable) { }
    }

    @Synchronized
    fun reset() { lastKind = "" }
}
