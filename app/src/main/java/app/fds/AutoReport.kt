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
            "look" to "正在查看现有内容" + s(a, "path").let { if (it.isEmpty()) "" else "：" + short(it) }
        toolId == "code.write" || toolId == "code.edit" -> "write:" + short(s(a, "path")) to "正在编写 " + short(s(a, "path")).ifEmpty { "代码" }
        toolId == "code.exec" || toolId == "code.run" -> "run" to "正在运行并检查结果" + s(a, "purpose").let { if (it.isEmpty()) "" else "（" + it.take(30) + "）" }
        toolId == "code.phone" -> "phone" to "正在通过脚本执行多步手机操作"
        toolId == "web.search" -> "web" to "正在联网查询：" + s(a, "query").take(30)
        toolId == "web.fetch" -> "web" to "正在读取网页资料"
        toolId == "gh.pull" -> "gh" to "正在拉取代码"
        toolId == "gh.push" || toolId == "dev.ship" -> "ship" to "正在提交代码并启动打包"
        toolId == "gh.runs" -> "wait" to "正在等待云端打包"
        toolId == "gh.run_log" -> "fix" to "打包失败，正在检查原因"
        toolId == "ws.import" -> "import" to "正在将文件导入工作区"
        toolId == "ws.export" -> "export" to "正在将结果保存到手机"
        toolId == "vision.look" -> "vision" to "正在使用看图模型检查效果"
        toolId == "image.gen" -> "gen" to "正在生成图片"
        toolId == "device.open_app" -> "app" to "正在打开应用"
        toolId == "webtool.create" -> "tool" to "正在制作工具"
        toolId == "fs.search" || toolId == "fs.list" -> "find" to "正在查找手机文件"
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
