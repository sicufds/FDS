package app.fds.local

import android.content.Context
import app.fds.net.Downloads
import java.io.File

/** 可以直接下载的两个本地模型。下载在后台进行，见 [Downloads]；下完核对过内容才会出现在模型列表里。 */
internal object StarterModel {
    enum class Choice(val file: String, val label: String, val cap: Long, val sha: String) {
        SMALL("qwen2.5-0.5b-instruct-q4_k_m.gguf", "0.5B · 轻量 · 491 MB", 520_000_000L,
            "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"),
        LARGE("qwen2.5-1.5b-instruct-q4_k_m.gguf", "1.5B · 更占内存 · 1.12 GB", 1_180_000_000L,
            "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e")
    }

    fun id(m: Choice) = "model-" + m.file

    fun start(c: Context, m: Choice) {
        // 1.9.343 以前中断后留下的临时文件，不知道是哪个模型、下到哪，接不上
        File(c.filesDir, "models").listFiles { f -> f.isFile && f.name.startsWith("download-") && f.name.endsWith(".part") }?.forEach { it.delete() }
        // 直连不通时用镜像；内容按固定的校验值核对，从哪下都一样
        val path = "/Qwen/Qwen2.5-${if (m == Choice.SMALL) "0.5B" else "1.5B"}-Instruct-GGUF/resolve/main/${m.file}"
        Downloads.start(c, Downloads.Item(id(m), "Qwen2.5 " + m.label.substringBefore(" ·"), listOf("https://huggingface.co$path", "https://hf-mirror.com$path"), Downloads.Kind.MODEL, m.file, m.sha, m.cap))
    }
}