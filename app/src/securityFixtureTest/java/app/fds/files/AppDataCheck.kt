package app.fds.files

import android.content.Context
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.AppDataDeleteTool
import app.fds.tools.files.AppDataReadTool
import app.fds.tools.files.AppDataWriteTool
import app.fds.tools.files.FsGuard
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File

/** 高级权限开着时，真的在系统里读写另一个应用的文件夹。由 LauncherDeviceTest 在服务启动后调用。 */
internal object AppDataCheck {
    private const val PKG = "com.example.fakegame"
    fun run(c: Context, sh: (String) -> String, note: (String) -> Unit) {
        val prefs = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); val old = prefs.getString("files_mode", null); prefs.edit().putString("files_mode", "all").commit()
        sh("appops set --uid ${c.packageName} MANAGE_EXTERNAL_STORAGE allow"); val home = "${FsGuard.root().path}/Android/data/$PKG"; sh("mkdir -p $home/files/sub"); val made = listOf("files/appdata", "files/appdata_backup").map { CodeWorkspace.resolve(c, it) }
        val read = AppDataReadTool(c); val write = AppDataWriteTool(c); val delete = AppDataDeleteTool(c)
        fun a(vararg p: Pair<String, String>) = JsonObject((p.toList() + ("package" to PKG)).associate { it.first to JsonPrimitive(it.second) })
        fun why(f: () -> Unit) = (runCatching(f).exceptionOrNull() as? ToolException)?.message ?: "没有拦下"
        try {
            note("appdata: fds sees it by itself: ${File(home, "files").list()?.toList()}")
            write.execute(a("action" to "put", "path" to "files/it's 存档 \$HOME.txt", "content" to "第一版")).let { assertTrue("$it", "backup" !in it) }
            val l = read.execute(a("action" to "list", "path" to "files"))["items"].toString(); note("appdata: list $l"); assertTrue(l, "it's 存档 \$HOME.txt" in l && "\"sub\",\"dir\":true" in l && "\"bytes\":9" in l)
            assertTrue("存档" in read.execute(a("action" to "list", "query" to "存档"))["results"].toString()); assertTrue("第一版" in read.execute(a("action" to "read", "path" to "files/it's 存档 \$HOME.txt")).toString())
            // 大一点的二进制：取出来、换掉、再核对
            val b = ByteArray(5_000_000) { (it * 13 + it / 777).toByte() }; val f = CodeWorkspace.resolve(c, "files/appdata/in.bin"); f.parentFile!!.mkdirs(); f.writeBytes(b)
            write.execute(a("action" to "put", "path" to "files/deep/er/big.bin", "from" to "files/appdata/in.bin")); read.execute(a("action" to "get", "path" to "files/deep", "out" to "files/appdata/out")); assertArrayEquals(b, CodeWorkspace.resolve(c, "files/appdata/out/er/big.bin").readBytes())
            val was = write.execute(a("action" to "put", "path" to "files/deep/er/big.bin", "content" to "换了")); val kept = (was["backup"] as JsonPrimitive).content; assertArrayEquals(b, CodeWorkspace.resolve(c, kept).readBytes()); assertEquals("换了", sh("cat $home/files/deep/er/big.bin"))
            write.execute(a("action" to "move", "path" to "files/deep/er/big.bin", "to" to "files/sub/moved.bin")); assertEquals("换了", sh("cat $home/files/sub/moved.bin")); write.execute(a("action" to "mkdir", "path" to "files/new"))
            assertTrue("同名" in why { write.execute(a("action" to "mkdir", "path" to "files/new")) }); assertTrue("没有该文件" in why { read.execute(a("action" to "read", "path" to "files/none")) })
            delete.execute(a("path" to "files/sub")).let { assertEquals("换了", CodeWorkspace.resolve(c, (it["backup"] as JsonPrimitive).content + "/moved.bin").readText()) }; assertEquals("", sh("ls $home/files/sub"))
            assertTrue("整个" in why { delete.execute(a("path" to "")) }); assertTrue(why { read.execute(JsonObject(mapOf("action" to JsonPrimitive("list"), "package" to JsonPrimitive(c.packageName)))) }.contains("FDS 自身")); assertTrue("银行" in why { read.execute(JsonObject(mapOf("action" to JsonPrimitive("list"), "package" to JsonPrimitive("com.eg.android.AlipayGphone")))) })
            assertTrue("交接用的文件夹都删了", File(FsGuard.root(), "Download").list().orEmpty().none { it.startsWith(".fds-swap") }); note("appdata: ok")
        } finally { sh("rm -r $home"); made.forEach { it.deleteRecursively() }; prefs.edit().apply { if (old == null) remove("files_mode") else putString("files_mode", old) }.commit() }
    }
}
