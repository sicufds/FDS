package app.fds

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * 主程序之外、用到才下载的官方安装包。身份由签名确认：和 FDS 是同一把钥匙签的，才算官方。
 * hash：固定了某一个文件时填；不填就只看签名、包名和版本，以后模块可以单独更新。
 */
internal class OptionalPackage(val id: String, val title: String, val version: String, val code: Long, private val url: String, private val hash: String? = null,
                               /** 没装时、装好后各说一句。 */
                               val about: String, val done: String, /** 两个按钮上的字。 */ val kind: String = "官方插件", val local: String = "导入本地插件 APK",
                               /** 现在最新的一版。比它旧、但不低于 code 的照样能用，只是提醒可以更新。 */ private val newest: Long = code) {
    fun installed(c: Context): Boolean = try { c.packageManager.getPackageInfo(id, 0); c.packageManager.checkSignatures(c.packageName, id) == PackageManager.SIGNATURE_MATCH } catch (_: Exception) { false }
    private fun atLeast(c: Context, v: Long) = installed(c) && try { c.packageManager.getPackageInfo(id, 0).longVersionCode >= v } catch (_: Exception) { false }
    /** 装了，而且够新。 */
    fun ready(c: Context): Boolean = atLeast(c, code)
    /** 是最新的一版。 */
    fun fresh(c: Context): Boolean = atLeast(c, newest)

    fun verify(context: Context, file: File) {
        require(hash == null || LocalPluginPackage.digest(file) == hash) { "文件与官方插件不一致，请重新下载。" }
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val p = requireNotNull(pm.getPackageArchiveInfo(file.path, flags)) { "无法读取 APK" }
        val signed = requireNotNull(p.signingInfo?.apkContentsSigners?.singleOrNull()) { "安装包没有签名" }
        require(p.packageName == id && (if (hash != null) p.longVersionCode == code && p.versionName == version else p.longVersionCode >= newest) &&
            signed == pm.getPackageInfo(context.packageName, flags).signingInfo?.apkContentsSigners?.singleOrNull()) { "插件身份或签名不匹配" }
        val old = try { pm.getPackageInfo(p.packageName, 0) } catch (_: PackageManager.NameNotFoundException) { null }
        require(old == null || old.longVersionCode <= p.longVersionCode) { "已安装更高版本，禁止降级" }
    }

    fun prepare(context: Context, uri: Uri?, progress: (Long) -> Unit): File {
        val file = File.createTempFile("fds-module-", ".apk", context.cacheDir)
        try {
            fun copy(input: InputStream) {
                input.use { stream ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        var size = 0L
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            size += n
                            require(size <= LocalPluginPackage.SIZE_LIMIT) { "插件超过 128 MB" }
                            out.write(buffer, 0, n)
                            progress(size)
                        }
                    }
                }
            }
            if (uri != null) {
                require(uri.scheme == "content") { "请使用系统文件选择器" }
                copy(requireNotNull(context.contentResolver.openInputStream(uri)))
            } else {
                val conn = URL(url).openConnection() as HttpsURLConnection
                try {
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    check(conn.responseCode == 200) { "下载失败，可导入已下载的官方 APK" }
                    copy(conn.inputStream)
                } finally { conn.disconnect() }
            }
            verify(context, file)
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    companion object {
        private const val FROM = "https://github.com/sicufds/fds-releases/releases/download/"
        val LLM = OptionalPackage(app.fds.local.LocalLlm.PKG, "本地推理", LocalPluginPackage.VERSION, LocalPluginPackage.CODE, FROM + "llm-1.0.2/FDS-LLM-1.0.2.apk", LocalPluginPackage.HASH,
            "让智能体在手机上离线运行 GGUF 模型，仅支持官方 ARM64 插件。", "在智能体的 AI 设置里选一个 GGUF 模型即可使用。")
        /** 只有要运行模型的插件才用得到。 */
        val MODEL = OptionalPackage(app.fds.plugin.wire.ModelWire.PACKAGE, "模型运行模块", "1.1.0", 1, FROM + "onnx-1.1.0/FDS-ONNX-1.1.0.apk", null,
            "让插件在手机上运行 ONNX 模型，也能练自己的小模型。下载约 17 MB。它只管算，没有联网、文件和屏幕权限。", "插件可以在手机上运行和训练模型了。", "官方模块", "从手机里选安装包", newest = app.fds.plugin.wire.ModelWire.CAN_TRAIN)
    }
}

internal object LocalPluginPackage {
    const val VERSION = "1.0.2"
    const val CODE = 3L
    const val SIZE_LIMIT = 128L * 1024 * 1024
    const val HASH = "ad3e89f8518386877a4f3d6e71e37fb38e1833f9b2538e27ed15ea1bd8eec89b"

    fun digest(file: File): String {
        require(file.length() in 1..SIZE_LIMIT) { "插件大小异常" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val n = input.read(bytes)
                if (n < 0) break
                digest.update(bytes, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
