package app.fds.core.runtime

import java.io.File
import java.util.zip.ZipFile

/**
 * 验收：做没做成由 FDS 自己查，不听模型说「搞定了」。
 * 能查的查到底（存在、非空、格式能打开）；查不了的（数字对不对）如实标「未确认」。
 */
object Acceptance {
    class Item(val path: String, val ok: Boolean, val note: String)
    class Report(val items: List<Item>) {
        val ok: Boolean get() = items.all { it.ok }
        val problems: List<String> get() = items.filter { !it.ok }.map { it.path + "：" + it.note }
        fun summary(): String = if (items.isEmpty()) "" else items.joinToString("\n") { (if (it.ok) "✓ " else "✗ ") + it.path + "（" + it.note + "）" }
    }

    fun check(root: File?, outputs: List<String>, startedAt: Long = 0L): Report {
        if (root == null || outputs.isEmpty()) return Report(emptyList())
        return Report(outputs.map { one(root, it, startedAt) })
    }

    private fun one(root: File, rel: String, startedAt: Long): Item {
        if (!Envelopes.safeRel(rel)) return Item(rel, false, "不是工作区里的相对路径")
        val f = File(root, rel.trim())
        if (!DirectoryBoundary.contains(root, f)) return Item(rel, false, "路径跑出了工作区")
        if (!f.exists()) return Item(rel, false, "没有生成")
        if (f.isDirectory) return if ((f.list()?.size ?: 0) > 0) Item(rel, true, "文件夹里有东西") else Item(rel, false, "文件夹是空的")
        if (f.length() == 0L) return Item(rel, false, "文件是空的")
        if (startedAt > 0 && f.lastModified() + 2000 < startedAt) return Item(rel, false, "文件是旧的，这次没有写它")
        val ext = f.extension.lowercase()
        return try {
            when (ext) {
                "xlsx", "docx", "pptx" -> {
                    ZipFile(f).use { z ->
                        val names = z.entries().asSequence().map { it.name }.toList()
                        if (names.none { it.startsWith("[Content_Types]") }) Item(rel, false, "不是有效的 Office 文件")
                        else {
                            val charts = names.count { it.contains("/charts/chart") }
                            Item(rel, true, "能打开" + (if (ext == "xlsx") "，图表 $charts 张" else ""))
                        }
                    }
                }
                "pdf" -> {
                    val head = f.inputStream().use { s -> ByteArray(5).also { s.read(it) } }
                    if (String(head) != "%PDF-") Item(rel, false, "不是有效的 PDF")
                    else {
                        val body = f.readBytes().toString(Charsets.ISO_8859_1)
                        val pages = Regex("/Type\\s*/Page[^s]").findAll(body).count()
                        Item(rel, true, "能打开" + (if (pages > 0) "，$pages 页" else ""))
                    }
                }
                "json" -> { kotlinx.serialization.json.Json.parseToJsonElement(f.readText()); Item(rel, true, "JSON 格式正确") }
                "zip", "apk", "jar" -> { ZipFile(f).use { } ; Item(rel, true, "压缩包能打开") }
                "png", "jpg", "jpeg", "webp", "gif" -> Item(rel, f.length() > 100, if (f.length() > 100) "图片" else "图片太小")
                else -> Item(rel, true, "已生成（" + f.length() + " 字节）")
            }
        } catch (e: Exception) {
            Item(rel, false, "打不开：" + (e.message ?: e.javaClass.simpleName).take(80))
        }
    }
}
