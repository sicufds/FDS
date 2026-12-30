package app.fds.core.ai

import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 1.9.53「不破不立」：统一核心工具。
 * 以前读文件有 7 个工具（fs.read/files.read/code.read/doc.read/file.inspect/inbox.read/ws.zip），弱模型老选错。
 * 现在 AI 只看到一套：file.read / file.write / file.edit / file.list / file.op / memory，
 * 用路径前缀分位置：手机:/Download/a.txt（或以 / 开头）、收集箱:名字、我的文件:名字，其余都是工作区。
 * 这些统一工具只是门面：AgentLoop 调用前把它们改写成原来的工具（审批、审计、回放都照旧走原工具）。
 * 原来的工具放进隐藏的 legacy 组：AI 不再看到，但叫旧名字照样能用。
 */
object Unified {
    enum class Where { WS, PHONE, INBOX, MYFILES }

    data class Loc(val where: Where, val path: String)

    /** 不是文字的常见格式，直接按内容解析；没列出的读到二进制内容时也会转过去。 */
    private val ARCHIVE = setOf("zip", "apk", "jar", "rwmod", "aar", "gguf", "7z", "npk", "ktx", "ktx2", "dds", "tar", "tgz", "gz", "bz2", "xz", "rar", "zst", "fdsmod", "ipa", "xapk", "apks", "db", "sqlite", "mp3", "mp4", "m4a", "wav", "flac", "ogg", "mkv", "webm", "mov")
    /** ws.zip 能打开的。 */
    private val ZIPS = setOf("zip", "apk", "jar", "rwmod", "aar")
    private val DOCS = setOf("docx", "xlsx", "xls", "pptx", "pdf")

    fun locate(raw: String): Loc {
        val source = raw.trimStart()
        for (prefix in listOf("手机:", "手机：", "phone:")) if (source.startsWith(prefix)) {
            val name = source.removePrefix(prefix)
            return Loc(Where.PHONE, if (name.startsWith("/")) name else "/storage/emulated/0/" + name)
        }
        // 有的 AI 习惯在前面多写一条斜杠。真要手机里叫 repos 的文件夹，写 手机:/repos
        if (source.startsWith("/repos/") || source.trimEnd() == "/repos") return Loc(Where.WS, source.trim().trimStart('/'))
        if (source.startsWith("/")) return Loc(Where.PHONE, source)
        val p = raw.trim()
        fun after(prefixes: List<String>): String? = prefixes.firstOrNull { p.startsWith(it) }?.let { p.substring(it.length).trim() }
        after(listOf("收集箱:", "收集箱：", "inbox:"))?.let { return Loc(Where.INBOX, it) }
        after(listOf("我的文件:", "我的文件：", "myfiles:"))?.let { return Loc(Where.MYFILES, it) }
        after(listOf("工作区:", "工作区：", "ws:"))?.let { return Loc(Where.WS, it.trimStart('/')) }
        return Loc(Where.WS, p)
    }

    private fun ext(p: String) = p.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    private fun s(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

    private fun obj(vararg kv: Pair<String, Any?>): JsonObject = buildJsonObject {
        for ((k, v) in kv) when (v) {
            null -> {}
            is JsonArray -> put(k, v)
            is JsonObject -> put(k, v)
            is JsonPrimitive -> put(k, v)
            is Boolean -> put(k, v)
            is Int -> put(k, v)
            else -> put(k, v.toString())
        }
    }

    private fun bad(msg: String): Nothing = throw ToolException(ErrorCodes.INVALID_ARGUMENTS, msg)

    /** 统一工具 → 原工具。不是统一工具返回 null。参数不对抛 ToolException。 */
    fun route(id: String, a: JsonObject): Pair<String, JsonObject>? = when (id) {
        "file.read" -> read(a)
        "file.write" -> write(a)
        "file.edit" -> edit(a)
        "file.list" -> list(a)
        "file.op" -> op(a)
        "memory" -> memory(a)
        else -> null
    }

    private fun read(a: JsonObject): Pair<String, JsonObject> {
        val raw = s(a, "path").orEmpty()
        // 已安装应用的安装包：安装包:包名/assets/x.npk；只写包名就列出有什么
        app.fds.core.command.FdsCommand.installed(raw)?.let { (pkg, inside) ->
            return if (inside.isEmpty()) "device.apk_resources" to obj("package" to pkg, "query" to a["query"], "offset" to a["offset"]) else "device.apk_asset" to obj("package" to pkg, "path" to inside, "entry" to a["entry"], "query" to a["query"], "offset" to a["offset"], "limit" to a["limit"]) }
        val l = locate(raw)
        fun look() = "file.inspect" to obj("path" to l.path, "entry" to a["entry"], "query" to a["query"], "offset" to a["offset"], "limit" to a["limit"], "bytes" to a["bytes"])
        val picky = listOf("entry", "bytes").any { !s(a, it).isNullOrBlank() }
        return when (l.where) {
            Where.INBOX -> if (l.path.isBlank()) "inbox.list" to obj() else "inbox.read" to obj("name" to l.path)
            Where.MYFILES -> "files.read" to obj("name" to l.path.ifBlank { null }, "offset" to a["offset"])
            Where.PHONE -> when (ext(l.path)) {
                in ARCHIVE -> look()
                "" -> if (picky) look() else "fs.list" to obj("path" to l.path)
                else -> if (picky) look() else "doc.read" to obj("path" to l.path, "query" to a["query"], "offset" to a["offset"], "sheet" to a["sheet"])
            }
            Where.WS -> {
                if (l.path.isBlank()) bad("path 不能空：工作区文件写 files/a.csv，手机文件写 手机:/Download/a.txt，收集箱写 收集箱:名字")
                when (ext(l.path)) {
                    // 1.9.101：ws.zip 必须带 action，以前漏了导致「读压缩包」报缺参数
                    in ARCHIVE -> {
                        val entry = s(a, "entry").orEmpty()
                        when {
                            ext(l.path) !in ZIPS || !s(a, "bytes").isNullOrBlank() -> look()
                            entry.isBlank() -> "ws.zip" to obj("path" to l.path, "action" to "list")
                            (l.path.startsWith("files/") || l.path.startsWith("repos/")) &&
                                ("limit" in a || !app.fds.tools.files.ZipPeek.isText(entry)) -> look()
                            else -> "ws.zip" to obj("path" to l.path, "action" to "read", "entry" to entry, "offset" to a["offset"])
                        }
                    }
                    in DOCS -> look()
                    else -> if (picky) look() else "code.read" to obj("path" to l.path, "from_line" to a["from_line"], "to_line" to a["to_line"])
                }
            }
        }
    }

    private fun write(a: JsonObject): Pair<String, JsonObject> {
        val l = locate(s(a, "path").orEmpty())
        val content = a["content"] ?: bad("缺 content")
        val append = s(a, "append") == "true"
        return when (l.where) {
            Where.WS -> {
                if (append) bad("工作区文件不能追加：先 file.read 再用 file.edit 加内容，或整个重写")
                "code.write" to obj("path" to l.path, "content" to content)
            }
            Where.PHONE -> {
                if (append) bad("手机文件不能追加：先 file.read 再用 file.edit，或整个重写")
                "fs.write" to obj("path" to l.path, "content" to content)
            }
            Where.MYFILES -> "files.write" to obj("name" to l.path, "content" to content, "append" to if (append) true else null)
            Where.INBOX -> bad("收集箱是只读的：要改就先 file.op action=import 放进工作区再改")
        }
    }

    private fun edit(a: JsonObject): Pair<String, JsonObject> {
        val l = locate(s(a, "path").orEmpty())
        val edits = (a["edits"] as? JsonArray) ?: bad("缺 edits：[{\"old\":\"原文\",\"new\":\"新文\"}]")
        return when (l.where) {
            Where.WS -> "code.edit" to obj("path" to l.path, "edits" to edits)
            Where.PHONE -> {
                if (edits.size != 1) bad("手机里的文件一次只能改一处：edits 只放一项，多处就分几次")
                val e = edits[0] as? JsonObject ?: bad("edits 每一项是 {old,new}")
                "fs.edit" to obj("path" to l.path, "find" to e["old"], "replace" to e["new"])
            }
            else -> bad("只能改工作区或手机里的文件")
        }
    }

    private fun list(a: JsonObject): Pair<String, JsonObject> {
        val l = locate(s(a, "path").orEmpty())
        val q = s(a, "query")?.takeIf { it.isNotBlank() }
        val grep = s(a, "grep")?.takeIf { it.isNotBlank() }
        return when (l.where) {
            Where.WS -> when {
                grep != null -> "code.grep" to obj("pattern" to grep, "path" to l.path.ifBlank { null })
                // 1.9.103：query 和 path 以前被丢掉，工作区一律全列
                else -> "code.ls" to obj("path" to l.path.ifBlank { null }, "query" to q)
            }
            Where.PHONE -> if (q != null) "fs.search" to obj("query" to q, "path" to l.path) else "fs.list" to obj("path" to l.path)
            Where.INBOX -> "inbox.list" to obj()
            Where.MYFILES -> "files.read" to obj()
        }
    }

    private fun op(a: JsonObject): Pair<String, JsonObject> {
        val act = s(a, "action").orEmpty()
        val raw = s(a, "path").orEmpty()
        val l = locate(raw)
        val to = s(a, "to")
        fun phoneTo(): String = to?.let { locate(it) }?.takeIf { it.where == Where.PHONE }?.path ?: bad("to 要写手机路径，比如 手机:/Download/新名字.txt")
        return when (act) {
            "import" -> {
                if (l.where != Where.PHONE) bad("import 是把手机文件放进工作区：path 写 手机:/…")
                "ws.import" to obj("path" to l.path, "name" to to?.substringAfterLast('/'))
            }
            "export" -> {
                if (l.where != Where.WS) bad("export 是把工作区 files 里的文件存回手机：path 写 files/名字")
                "ws.export" to obj("name" to l.path.removePrefix("files/"), "to" to to?.let { locate(it).path })
            }
            "delete" -> when (l.where) {
                Where.WS -> "code.rm" to obj("paths" to buildJsonArray { add(JsonPrimitive(l.path)) })
                Where.PHONE -> "fs.delete" to obj("path" to l.path)
                Where.INBOX -> "inbox.clear" to obj("names" to buildJsonArray { add(JsonPrimitive(l.path)) })
                Where.MYFILES -> bad("我的文件不能在这里删")
            }
            "copy", "move" -> {
                if (l.where != Where.PHONE) bad("copy/move 只用于手机里的文件；工作区文件用 file.read + file.write")
                "fs.$act" to obj("from" to l.path, "to" to phoneTo())
            }
            "mkdir", "zip", "share", "open" -> {
                if (l.where != Where.PHONE) bad("$act 只用于手机里的文件（工作区的先 export）")
                "fs.$act" to obj("path" to l.path)
            }
            "restore" -> "fs.restore" to obj("name" to raw.ifBlank { null })
            else -> bad("action 只能是 import/export/delete/copy/move/mkdir/zip/share/open/restore")
        }
    }

    private fun memory(a: JsonObject): Pair<String, JsonObject> = when (s(a, "action")) {
        "save" -> "memory.save" to obj("text" to (a["text"] ?: bad("save 要写 text")))
        "forget" -> "memory.forget" to obj("id" to (a["id"] ?: bad("forget 要写 id")))
        "recall" -> "memory.recall" to obj("query" to a["query"], "tags" to a["tags"])
        else -> bad("action 只能是 save/recall/forget")
    }

    // ---- 门面工具（只给 AI 看说明，真正执行在原工具） ----

    private fun str(d: String) = buildJsonObject { put("type", "string"); put("description", d) }
    private fun int(d: String) = buildJsonObject { put("type", "integer"); put("description", d) }

    private const val PATHDOC = "路径：工作区写 files/a.csv 或 app/main.py；手机写 手机:/Download/a.txt（或直接 / 开头）；收集箱写 收集箱:名字；我的文件写 我的文件:名字"

    class Facade(override val descriptor: ToolDescriptor) : Tool {
        override fun describeAction(arguments: JsonObject): String = descriptor.name
        override fun execute(arguments: JsonObject): JsonObject =
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "统一工具要经过 AgentLoop 改写后执行")
    }

    private fun d(id: String, name: String, desc: String, props: JsonObject, req: List<String>, readOnly: Boolean) = Facade(ToolDescriptor(
        id = id, version = 1, name = name, description = desc,
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", props)
            put("required", buildJsonArray { req.forEach { add(JsonPrimitive(it)) } })
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER,
        timeoutMs = 60_000, readOnly = readOnly
    ))

    val IDS = setOf("file.read", "file.write", "file.edit", "file.list", "file.op", "memory")

    fun facades(): List<Tool> = listOf(
        d("file.read", "读文件", "读任何文件：代码/文字带行号；Word、Excel、PDF、PPT 读出文字；压缩包（zip、7z、tar、gz、xz）和 .npk 资源包列出里面的文件（query 按名字筛，entry 读其中一个）；数据库列出表（entry 读一张表）；音频视频、贴图给参数；文件夹列出内容。读已安装应用安装包里的资源写 安装包:包名/assets/…。$PATHDOC",
            buildJsonObject {
                put("path", str(PATHDOC)); put("from_line", int("只读一段：起始行")); put("to_line", int("只读一段：结束行"))
                put("offset", int("续读传 next_offset，单条目 hex 按字节计算")); put("limit", int("单条目 hex 每页字节数，默认 1024，最多 2048")); put("query", str("文档里只找含这个词的部分")); put("sheet", int("Excel 第几张表，1 是第一张")); put("entry", str("压缩包、资源包里的某个文件，或数据库里的一张表")); put("bytes", str("什么都认不出时按字节看：开始,长度，如 0,256"))
            }, listOf("path"), true),
        d("file.write", "写文件", "写一个文件（同名覆盖）。代码、数据、结果都先写在工作区（files/… 或 项目文件夹），做好了再用 file.op export 存回手机。不要省略任何内容。",
            buildJsonObject { put("path", str(PATHDOC)); put("content", str("完整内容")); put("append", buildJsonObject { put("type", "boolean"); put("description", "只有我的文件支持追加") }) },
            listOf("path", "content"), false),
        d("file.edit", "改文件", "精确替换：edits 每项 {old,new}，old 要和原文一字不差且只出现一次（不唯一就多带几行上下文）。改之前先 file.read 看原文。",
            buildJsonObject {
                put("path", str(PATHDOC))
                put("edits", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject { put("old", str("原文")); put("new", str("新文")) })
                        put("required", buildJsonArray { add(JsonPrimitive("old")); add(JsonPrimitive("new")) })
                    })
                })
            }, listOf("path", "edits"), false),
        d("file.list", "看/找文件", "不写 path：列出工作区全部文件（path=files/xx 只列那个文件夹，query 按名字筛）。path=手机:/Download 列手机文件夹，加 query 按名字搜手机文件；path=收集箱: 看收集箱；grep 在工作区文件内容里搜（支持正则）。",
            buildJsonObject { put("path", str(PATHDOC)); put("query", str("按文件名搜（手机）")); put("grep", str("按内容搜（工作区）")) },
            emptyList(), true),
        d("file.op", "文件操作", "action：import（手机文件放进工作区；工作区已有同名文件时会改名，之后一律用返回的 ws_path）、export（工作区 files 里的结果存回手机，to 可选）、delete（删除，手机的进回收站）、copy/move（手机，要 to）、mkdir/zip/share/open（手机）、restore（回收站恢复，path 写名字，不写就列出回收站）。",
            buildJsonObject { put("action", str("import/export/delete/copy/move/mkdir/zip/share/open/restore")); put("path", str(PATHDOC)); put("to", str("目标路径")) },
            listOf("action"), false),
        d("memory", "长期记忆", "action=save 记住关于用户的一句话（text，≤200 字）；recall 在以前的事里找（query）；forget 按编号忘掉（id）。",
            buildJsonObject { put("action", str("save/recall/forget")); put("text", str("要记住的话")); put("query", str("要找的事")); put("id", int("要忘掉的编号")) },
            listOf("action"), false)
    )
}
