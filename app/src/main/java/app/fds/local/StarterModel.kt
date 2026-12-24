package app.fds.local

import android.content.Context
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal object StarterModel {
    enum class Choice(val file: String, val label: String, val cap: Long, val sha: String) {
        SMALL("qwen2.5-0.5b-instruct-q4_k_m.gguf", "0.5B · 轻量 · 491 MB", 520_000_000L,
            "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"),
        LARGE("qwen2.5-1.5b-instruct-q4_k_m.gguf", "1.5B · 更占内存 · 1.12 GB", 1_180_000_000L,
            "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e")
    }

    @Synchronized fun download(context: Context, model: Choice, progress: (Long) -> Unit) {
        val dir = File(context.filesDir, "models").apply { mkdirs() }
        val target = File(dir, model.file)
        check(!target.exists()) { "已有同名文件，请在列表中选择" }
        check(dir.usableSpace > model.cap + 100_000_000L) { "请至少留出 ${model.cap / 1_000_000 + 100} MB 空间" }
        val tmp = File.createTempFile("download-", ".part", dir)
        try {
            var url = URL("https://huggingface.co/Qwen/Qwen2.5-${if (model == Choice.SMALL) "0.5B" else "1.5B"}-Instruct-GGUF/resolve/main/${model.file}")
            repeat(6) {
                val host = url.host.lowercase()
                require(url.protocol == "https" && url.userInfo == null && url.port in listOf(-1,443) &&
                    (host == "huggingface.co" || host.endsWith(".huggingface.co") || host.endsWith(".hf.co")))
                val conn = url.openConnection() as HttpsURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    val code = conn.responseCode
                    if (code in listOf(301,302,303,307,308)) {
                        url = URL(url, requireNotNull(conn.getHeaderField("Location")))
                        return@repeat
                    }
                    check(code == 200) { "下载失败（HTTP $code），可改用本地导入" }
                    val md = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    conn.inputStream.use { input -> tmp.outputStream().use { output ->
                        val buf = ByteArray(131072)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            size += n
                            check(size <= model.cap) { "模型大小异常" }
                            progress(size)
                            md.update(buf, 0, n)
                            output.write(buf, 0, n)
                        }
                    } }
                    check(md.digest().joinToString("") { "%02x".format(it) } == model.sha) { "文件校验失败，请重新下载" }
                    progress(size)
                    synchronized(LocalModels) {
                        check(!target.exists() && tmp.renameTo(target)) { "保存失败或已有同名文件" }
                    }
                    return
                } finally { conn.disconnect() }
            }
            error("下载跳转过多")
        } finally { tmp.delete() }
    }
}