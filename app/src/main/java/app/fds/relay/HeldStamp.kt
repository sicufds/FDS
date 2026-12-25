package app.fds.relay

import android.content.Context
import app.fds.tools.dev.GitHub
import app.fds.tools.files.FsGuard
import app.fds.tools.device.CodeWorkspace as CW
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 请求提出时对象是什么样。用户过了几分钟才同意，对象已经变了就不执行：他同意的是当时那一份。读不出来返回空，这样的请求不留。 */
internal object HeldStamp {
    fun of(c: Context, id: String, a: JsonObject): String? {
        fun s(k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (id == "gh.push" || id == "dev.ship") return GitHub.changesStamp(c, s("repo"))
        val seen = listOf("path", "from", "to").map(::s).filter { it.isNotEmpty() }.map { p ->
            val f = try { if (id.startsWith("fs.") || id.startsWith("ws.") || id == "web.download" || id == "browser.upload") FsGuard.resolve(c, p) else CW.resolve(c, p) } catch (_: Exception) { null }
            if (f == null) return null else file(f)
        }
        return seen.joinToString("|")
    }
    internal fun file(f: File) = if (!f.exists()) "-" else "${f.length()}:${f.lastModified()}"
}
