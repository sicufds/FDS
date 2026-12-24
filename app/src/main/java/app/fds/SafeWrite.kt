package app.fds

import java.io.File

/**
 * 安全写文件：用系统的 AtomicFile。新内容先写好并落盘，再一步替换；写到一半 App 被杀，旧文件还是完整的。
 * 1.9.28：不再有「改名失败就退回普通写法」那条不安全的路；改名失败就报错，旧文件不动。
 * （单元测试里没有真的 Android，只好用临时文件 + 改名。）
 */
object SafeWrite {
    fun text(target: File, content: String) {
        target.parentFile?.mkdirs()
        val bytes = content.toByteArray(Charsets.UTF_8)
        val af = try { android.util.AtomicFile(target) } catch (e: Throwable) { null }
        if (af != null) {
            val out = try { af.startWrite() } catch (e: RuntimeException) { null }
            if (out != null) {
                try { out.write(bytes); af.finishWrite(out) } catch (e: Throwable) { af.failWrite(out); throw e }
                return
            }
        }
        val tmp = File(target.path + ".tmp")
        java.io.FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(target)) { tmp.delete(); throw java.io.IOException("换不掉旧文件：" + target.name) }
    }
}
