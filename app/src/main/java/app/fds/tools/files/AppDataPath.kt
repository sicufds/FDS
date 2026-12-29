package app.fds.tools.files

import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 手机存储里别的应用自己的文件夹：Android/data、obb、media 下面以包名命名的那些。area 是哪一个，inside 是里面的位置（空 = 整个文件夹）。 */
internal class AppDataPath(val area: String, val pkg: String, val inside: String) {
    val folder get() = "Android/$area/$pkg"
    val full get() = folder + if (inside.isEmpty()) "" else "/$inside"

    companion object {
        val AREAS = setOf("data", "obb", "media")
        val IDS = setOf("appdata.read", "appdata.write", "appdata.delete")
        private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
        private val ROOTS = listOf("/storage/emulated/0/", "/sdcard/", "/storage/self/primary/")

        /** 不在这几个文件夹里返回空；在，但写法不对时抛出。 */
        fun of(raw: String): AppDataPath? {
            var s = raw.trim().replace('\\', '/'); ROOTS.firstOrNull { s.startsWith(it) }?.let { s = s.removePrefix(it) }
            val p = s.split('/').filter { it.isNotEmpty() && it != "." }; if (p.isEmpty() || !p[0].equals("Android", true)) return null
            val area = p.getOrNull(1)?.lowercase() ?: bad("Android 文件夹里要写到具体应用，如 Android/data/com.example.game")
            if (area !in AREAS) bad("Android 文件夹里只有 data、obb、media 能看")
            return make(area, p.getOrNull(2) ?: bad("要写明是哪个应用，如 Android/$area/com.example.game。包名用 device.list_apps 查"), p.drop(3).joinToString("/"))
        }
        fun make(area: String, pkg: String, inside: String): AppDataPath {
            if (area !in AREAS) bad("area 只能写 data、obb、media"); if (pkg.length > 255 || !PKG.matches(pkg)) bad("包名不对：${pkg.take(60)}。用 device.list_apps 查")
            val p = inside.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
            if (p.any { it == ".." || it.any(Char::isISOControl) }) bad("路径里不能有 .. 或特殊字符"); if (inside.length > 900) bad("路径过长")
            return AppDataPath(area, pkg, p.joinToString("/"))
        }
        private fun bad(m: String): Nothing = throw ToolException(ErrorCodes.INVALID_ARGUMENTS, m)

        /** 资源包工具的 path 写成 安装包:包名/assets/… 时，换成读安装包的工具：和 file.read 用同一套授权，不另开一条路。 */
        private fun installed(tool: String, a: JsonObject, path: String): Pair<String, JsonObject>? {
            if (tool !in setOf("archive.inspect", "archive.extract", "archive.search", "archive.snapshot", "archive.rebuild", "texture.info", "texture.convert", "file.inspect")) return null
            val (pkg, inside) = app.fds.core.command.FdsCommand.installed(path) ?: return null
            if (tool == "archive.rebuild" || tool.startsWith("texture.")) bad("$tool 不能直接使用安装包中的文件。请先用 archive.extract 取到工作区")
            if (inside.isEmpty()) bad("请写明安装包中的位置，如 安装包:$pkg/assets/a.npk。可用 device.apk_resources 查询")
            if ((a["inner"] as? JsonPrimitive)?.contentOrNull.orEmpty().isNotEmpty()) bad("安装包中的文件不支持 inner")
            return "device.apk_asset" to buildJsonObject {
                put("package", pkg); put("path", inside)
                for ((k, v) in a) if (k !in setOf("path", "inner", "bytes")) put(k, v)
                if (tool == "archive.extract") put("save", true)
                if (tool == "archive.search" || tool == "archive.snapshot") put("action", tool.substringAfter('.'))
            }
        }

        /** 平常的文件工具碰到这些文件夹时，换成专门的工具：那边会按应用问用户，并经高级权限去读写。返回空 = 不用换。 */
        fun reroute(tool: String, a: JsonObject): Pair<String, JsonObject>? {
            fun s(k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            installed(tool, a, s("path"))?.let { return it }
            val key = if (tool == "fs.copy" || tool == "fs.move") "from" else if (tool == "ws.export") "to" else "path"
            val to = if (key == "from") of(s("to")) else null; val p = (if (s(key).isBlank()) null else of(s(key))) ?: return if (to != null) bad("要放进应用文件夹：先用 file.op import 放进工作区，再 export 到 ${to.full}") else null
            fun go(id: String, action: String, vararg more: Pair<String, Any?>) = id to buildJsonObject { if (action.isNotEmpty()) put("action", action); put("package", p.pkg); put("area", p.area); put("path", p.inside)
                for ((k, v) in more) when (v) { null -> {}; is JsonPrimitive -> if (v.contentOrNull != null) put(k, v); else -> put(k, v.toString()) } }
            return when (tool) {
                "fs.list" -> go("appdata.read", "list", "offset" to a["offset"]); "fs.search" -> go("appdata.read", "list", "query" to a["query"])
                "fs.read", "doc.read", "file.inspect", "image.view", "vision.look", "fs.text_read" -> go("appdata.read", "read", "query" to a["query"], "entry" to a["entry"], "offset" to a["offset"], "bytes" to a["bytes"])
                "ws.import" -> go("appdata.read", "get", "out" to s("name").ifEmpty { null }?.let { "files/$it" })
                "ws.export" -> go("appdata.write", "put", "from" to ("files/" + s("name").removePrefix("files/")).also { if (s("name").isEmpty()) bad("一次放一个文件进应用文件夹") })
                "fs.write" -> go("appdata.write", "put", "content" to a["content"]); "fs.mkdir" -> go("appdata.write", "mkdir")
                "fs.move" -> { val t = to ?: bad("要拿到别处：先用 file.op import 放进工作区"); if (t.folder != p.folder) bad("不能在两个应用的文件夹之间直接移动"); go("appdata.write", "move", "to" to t.inside) }
                "fs.delete" -> go("appdata.delete", "")
                else -> bad("应用自己的文件夹不能用 $tool。读、列、取用 appdata.read，写用 appdata.write：先取到工作区改好，再放回去")
            }
        }
    }
}
