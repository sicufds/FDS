package app.fds

import android.content.Context
import android.os.Environment
import java.io.File

/** 看清 FDS 在手机里占了哪些空间，并清理能安全清理的（旧安装包、回收站）。 */
object StorageUsage {
    class Row(val label: String, val bytes: Long, val hint: String = "")

    fun sizeOf(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        var n = 0L
        f.listFiles()?.forEach { n += sizeOf(it) }
        return n
    }

    private fun apkDir(c: Context): File? = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

    /** 更新时下载的安装包：版本不比现在新的（已经装过了）都没用了。返回删掉的字节数。 */
    fun cleanOldApks(c: Context): Long {
        var freed = 0L
        try {
            val local = Updater.localVersion(c)
            apkDir(c)?.listFiles()?.forEach { f ->
                if (!f.isFile || !f.name.startsWith("fds-", ignoreCase = true)) return@forEach
                val isApk = f.name.endsWith(".apk")
                val isPart = f.name.endsWith(".apk.part")
                if (!isApk && !isPart) return@forEach
                val ver = f.name.substring(4).removeSuffix(".part").removeSuffix(".apk")
                if (!Updater.isNewer(ver, local)) { freed += f.length(); f.delete() }
            }
        } catch (e: Throwable) { }
        return freed
    }

    /** 回收站里超过 30 天的东西自动删掉（文件名开头是放进去的时间）。返回删掉的字节数。 */
    fun purgeRecycle(c: Context, days: Int = 30): Long = synchronized(app.fds.update.JournalScan) {
        if (app.fds.update.JournalScan.anyUnknown(app.fds.core.kernel.fs.FsProgram.txDir(c))) return@synchronized 0L
        var freed = 0L
        try {
            val limit = System.currentTimeMillis() - days * 86_400_000L
            recycled(app.fds.tools.files.FsGuard.recycleDir(c)).forEach { (f, t) ->
                if (t in 1 until limit) { val n = sizeOf(f); if (f.deleteRecursively()) freed += n }
            }
            // 1.9.163：审计——回收站以前只按天数清，没有大小上限（30 天内就积了 3GB）。超过 1GB 就从最旧的开始删。
            freed += trimToCap(app.fds.tools.files.FsGuard.recycleDir(c), RECYCLE_CAP)
        } catch (e: Throwable) { }
        freed
    }

    /** 1.9.165：回收站上限由用户定（「本机 → 存储占用与上限」），默认 1GB。 */
    @Volatile var appCtx: Context? = null
    const val KEY_RECYCLE_CAP = "recycle_cap_mb"
    val RECYCLE_CHOICES = listOf(300L to "300MB", 1024L to "1GB", 3072L to "3GB", 10240L to "10GB")
    fun recycleCapMb(c: Context): Long = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getLong(KEY_RECYCLE_CAP, 1024L)
    fun setRecycleCapMb(c: Context, v: Long) { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putLong(KEY_RECYCLE_CAP, v).apply() }
    val RECYCLE_CAP: Long get() = (appCtx?.let { try { recycleCapMb(it) } catch (e: Throwable) { null } } ?: 1024L) * 1024 * 1024

    /**
     * 回收站里的每一项和放进去的时间。用户手动删的放在 own 里，要逐项算：
     * 以前把 own 当成一项，超过上限时会连刚删的一起清掉。
     */
    internal fun recycled(dir: File): List<Pair<File, Long>> = (dir.listFiles() ?: emptyArray()).flatMap { f ->
        if (f.name == "own" && f.isDirectory) f.listFiles().orEmpty().map { it to (it.name.substringBefore('_').toLongOrNull() ?: it.lastModified()) }
        else listOf(f to (f.name.substringBefore("__").toLongOrNull() ?: f.lastModified()))
    }

    /** 把文件夹里的东西从最旧的开始删，直到不超过 cap。纯文件操作，方便测试。 */
    fun trimToCap(dir: File, cap: Long): Long {
        val items = recycled(dir).sortedBy { it.second }.map { it.first }
        var total = items.sumOf { sizeOf(it) }
        var freed = 0L
        for (f in items) {
            if (total <= cap) break
            val n = sizeOf(f)
            if (f.deleteRecursively()) { total -= n; freed += n } else break
        }
        return freed
    }

    fun clearRecycle(c: Context): Long = synchronized(app.fds.update.JournalScan) {
        val d = app.fds.tools.files.FsGuard.recycleDir(c)
        val n = sizeOf(d)
        if (d.deleteRecursively()) n else 0L
    }

    fun scan(c: Context): List<Row> {
        val files = c.filesDir
        val rows = ArrayList<Row>()
        val models = File(files, "models")
        rows.add(Row("本地模型（导入的 .gguf）", sizeOf(models), "在“模型”页可以删除不用的"))
        rows.add(Row("未完成的下载", sizeOf(File(files, "downloads")), "在这一页的「下载」里继续或删除"))
        rows.add(Row("语音识别模型", sizeOf(File(files, "asr")), "在“模型”页可以删除"))
        rows.add(Row("更新安装包", apkDir(c)?.let { sizeOf(it) } ?: 0L, "旧的可以清理"))
        rows.add(Row("回收站", sizeOf(app.fds.tools.files.FsGuard.recycleDir(c)), "AI 删除的文件先放这里"))
        // 1.9.165：最大的两块以前被算进「其它」里，用户看不到
        rows.add(Row("撤回备份", sizeOf(File(files, "undo")), "AI 改文件前的备份，在「撤回改动」里管"))
        rows.add(Row("工作区", sizeOf(File(files, "code_ws")), "AI 工作文件，可在「我的文件」中删除"))
        rows.add(Row("项目素材", sizeOf(File(files, "projects")), "项目工作台中的文件"))
        rows.add(Row("AI 下载/整理的文件", sizeOf(File(files, "userfiles")) + sizeOf(File(files, "webtools"))))
        val known = setOf("models", "downloads", "asr", "recycle", "projects", "userfiles", "webtools", "undo", "code_ws")
        rows.add(Row("其它（日志、记忆、设置等）", (files.listFiles() ?: emptyArray()).filter { it.name !in known }.sumOf { sizeOf(it) }))
        val web = (c.dataDir.listFiles() ?: emptyArray()).filter { it.name.startsWith("app_webview") || it.name == "app_textures" }.sumOf { sizeOf(it) }
        rows.add(Row("网页 AI 的浏览数据", web, "清掉会退出登录，不建议"))
        rows.add(Row("缓存", sizeOf(c.cacheDir) + sizeOf(c.codeCacheDir)))
        return rows.filter { it.bytes > 0 }.sortedByDescending { it.bytes }
    }

    fun human(b: Long): String = when {
        b >= 1L shl 30 -> String.format("%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format("%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> (b shr 10).toString() + " KB"
        else -> "$b B"
    }
}
