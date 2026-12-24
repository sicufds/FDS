package app.fds.tools.files

/** 图片、视频文件的判断，纯逻辑，方便测试。 */
object MediaKinds {
    private val IMAGE = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp")
    private val VIDEO = setOf("mp4", "mov", "mkv", "webm", "3gp", "avi", "m4v")

    fun kindOf(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            in IMAGE -> "image"
            in VIDEO -> "video"
            else -> null
        }
    }

    /** 还没下载完的临时文件。 */
    fun isTemp(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith(".") || n.endsWith(".tmp") || n.endsWith(".crdownload") || n.endsWith(".part") ||
            n.endsWith(".download") || n.endsWith(".pending") || n.contains(".trashed")
    }

    /** want: image / video / any */
    fun matches(name: String, want: String): Boolean {
        if (isTemp(name)) return false
        val k = kindOf(name) ?: return false
        return want == "any" || want.isEmpty() || want == k
    }

    fun mimeOf(name: String): String = when (kindOf(name)) {
        "image" -> "image/*"
        "video" -> "video/*"
        else -> "*/*"
    }

    /** 同名文件已存在时，换一个不冲突的名字：a.png → a_2.png */
    fun uniqueName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 2
        while (true) {
            val candidate = if (ext.isEmpty()) base + "_" + i else base + "_" + i + "." + ext
            if (!taken(candidate)) return candidate
            i++
        }
    }
}
