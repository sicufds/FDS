package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * 检查更新：去一个公开的 GitHub 仓库看最新的 Release。Release 的标签写成 v0.49.2 这样，
 * 里面放一个 .apk 文件。比本机版本新就提示更新，下载后直接弹系统安装界面。
 * 仓库名默认用 [DEFAULT_REPO]，也可以在 prefs 的 "update_repo" 里改（格式 用户名/仓库名）。
 */
object Updater {
    const val DEFAULT_REPO = "sicufds/fds-releases"

    /** 国内直连 GitHub 常常超时：直连失败后依次试这些镜像前缀（也可在 prefs 的 "update_mirrors" 里自己填，逗号分隔）。 */
    val DEFAULT_MIRRORS = listOf("https://ghfast.top/", "https://gh-proxy.com/")

    fun mirrors(c: Context): List<String> {
        val custom = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("update_mirrors", null)
            ?.split(',')?.map { it.trim() }?.filter { it.startsWith("https://") }
        return (if (custom.isNullOrEmpty()) DEFAULT_MIRRORS else custom).map { if (it.endsWith("/")) it else "$it/" }
    }

    /** 先直连，再依次走镜像。 */
    fun candidates(c: Context, url: String): List<String> = listOf(url) + mirrors(c).map { it + url }

    class Info(val version: String, val notes: String, val url: String)

    fun repo(c: Context): String =
        c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("update_repo", null)?.trim()?.ifEmpty { null } ?: DEFAULT_REPO

    fun localVersion(c: Context): String =
        try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0" } catch (e: Exception) { "0" }

    private fun parts(v: String): List<Int> = Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    fun isNewer(remote: String, local: String): Boolean {
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** 两个里取更新的那个；第二个可以没有。 */
    fun newest(known: Info, latest: Info?): Info = if (latest != null && isNewer(latest.version, known.version)) latest else known

    /** 有新版返回 Info，已是最新返回 null；网络或仓库有问题抛异常，message 是给用户看的。 */
    fun check(c: Context): Info? {
        // 桥接版/正式版：FDS 自身只能走签名配对更新（update/PairUpdater），旧入口关闭
        if (BuildConfig.FDS_WORKER_PRODUCTION) return null
        val api = "https://api.github.com/repos/" + repo(c) + "/releases/latest"
        var last: Exception? = null
        // 1. 直连接口；2. 直连「最新版」跳转地址（不限次数，手机流量网络常因同一出口被限流）；3. 镜像，带时间戳避开旧缓存
        try { return checkOne(c, api) } catch (e: IllegalStateException) { throw e } catch (e: Exception) { last = e }
        try { return checkRedirect(c) } catch (e: Exception) { last = e }
        for (u in mirrors(c).map { it + api + "?t=" + System.currentTimeMillis() / 60_000 }) {
            try {
                return checkOne(c, u)
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw IllegalStateException("无法连接更新服务器（已尝试镜像）。请稍后重试，或更换网络。" + (last?.message?.let { "（$it）" } ?: ""))
    }

    /** releases/latest 会跳转到 releases/tag/v版本号；安装包文件名固定，由版本号推出。 */
    private fun checkRedirect(c: Context): Info? {
        val base = "https://github.com/" + repo(c) + "/releases"
        val conn = URL("$base/latest").openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8_000; conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", "FDS-Android")
            val v = versionFromTagUrl(conn.getHeaderField("Location"), base) ?: throw java.io.IOException("HTTP ${conn.responseCode}")
            return if (isNewer(v, localVersion(c))) Info(v, "", "$base/download/v$v/FDS-$v.apk") else null
        } finally { conn.disconnect() }
    }

    internal fun versionFromTagUrl(location: String?, base: String): String? =
        location?.takeIf { it.startsWith("$base/tag/v") }?.removePrefix("$base/tag/v")?.takeIf { it.matches(Regex("[0-9]+(\\.[0-9]+){1,3}")) }

    private fun checkOne(c: Context, link: String): Info? {
        val conn = URL(link).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000; conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "FDS-Android")
            val code = conn.responseCode
            if (code == 404) throw IllegalStateException("未找到公开的发布仓库（" + repo(c) + "），或仓库中没有发布版本。")
            if (code != 200) throw java.io.IOException("HTTP $code")
            val o = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = o.optString("tag_name")
            val assets = o.optJSONArray("assets")
            var url = ""
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break }
            }
            UpdateStorage.validateVersion(tag.trimStart('v', 'V'))
            if (tag.isEmpty() || url.isEmpty()) throw IllegalStateException("最新发布中没有 apk 文件。")
            return if (isNewer(tag, localVersion(c))) Info(tag.trimStart('v', 'V'), o.optString("body"), url) else null
        } finally { conn.disconnect() }
    }

    class Progress(val version: String, val state: Int, val done: Long, val total: Long, val message: String = "") {
        val percent: Int get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
    }

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun apkFile(c: Context, version: String): File =
        File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: c.cacheDir, "FDS-${UpdateStorage.validateVersion(version)}.apk")

    /** 交给后台下载服务：通知栏有进度，断网自动续传，切页面或离开 App 都不受影响。 */
    fun startDownload(c: Context, info: Info) {
        if (BuildConfig.FDS_WORKER_PRODUCTION) return
        prefs(c).edit().putString("update_dl_ver", info.version).putString("update_dl_url", info.url)
            .putBoolean("update_dl_failed", false).putBoolean("update_dl_paused", false).apply()
        // 正在下另一个版本时，先让它停下；停下后由服务自己接着下新的
        if (UpdateService.running && UpdateService.version != info.version) UpdateService.interrupt()
        UpdateService.start(c)
    }

    /** 当前这次更新下载的进度；没有下载过（或已经装上了）返回 null。state：1 下载中，2 已下载好，3 失败，4 用户暂停了。 */
    fun progress(c: Context): Progress? {
        if (BuildConfig.FDS_WORKER_PRODUCTION) { clearDownload(c); return null }   // 清掉旧的待安装状态
        val ver = prefs(c).getString("update_dl_ver", null) ?: return null
        if (runCatching { UpdateStorage.validateVersion(ver) }.isFailure || !isNewer(ver, localVersion(c))) { clearDownload(c); return null }
        val f = apkFile(c, ver)
        if (f.exists()) return Progress(ver, 2, f.length(), f.length())
        val part = File(f.path + ".part").length()
        if (prefs(c).getBoolean("update_dl_paused", false)) return Progress(ver, 4, part, prefs(c).getLong("update_dl_total", 0))
        if (prefs(c).getBoolean("update_dl_failed", false)) return Progress(ver, 3, part, prefs(c).getLong("update_dl_total", 0), UpdateService.message)
        // 进程被系统杀掉过：下载服务没在跑，就从断点接着下
        if (!UpdateService.running) UpdateService.start(c)
        // 刚换了版本、旧的还没停下时，不把旧的进度算到新版本头上
        if (UpdateService.version != ver) return Progress(ver, 1, 0, 0)
        return Progress(ver, 1, UpdateService.done, UpdateService.total, UpdateService.message)
    }

    fun clearDownload(c: Context) {
        val ver = prefs(c).getString("update_dl_ver", null)
        if (ver != null) runCatching { File(apkFile(c, ver).path + ".part").delete() }
        prefs(c).edit().remove("update_dl_ver").remove("update_dl_url").remove("update_dl_failed").remove("update_dl_paused").remove("update_dl_total").apply()
    }

    /** 停下，已经下好的留着，[startDownload] 或 [proceed] 会接着下。 */
    fun pause(c: Context) { prefs(c).edit().putBoolean("update_dl_paused", true).commit(); UpdateService.interrupt() }
    fun proceed(c: Context) { prefs(c).edit().putBoolean("update_dl_paused", false).putBoolean("update_dl_failed", false).commit(); UpdateService.start(c) }

    /** 用户确认删除后才调用：正在下的会自己停下，下好的部分一并删掉。 */
    fun discard(c: Context) {
        val ver = prefs(c).getString("update_dl_ver", null)
        if (ver != null) runCatching { apkFile(c, ver).delete() }
        clearDownload(c)
        UpdateService.interrupt()
    }

    /** 带用户去系统里打开“允许 FDS 安装应用”。 */
    fun requestInstallPermission(c: Context) {
        c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private const val INSTALL_CHANNEL = "fds_install"

    private fun installNotice(c: Context, i: Intent, name: String) {
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(INSTALL_CHANNEL, "新版本安装", android.app.NotificationManager.IMPORTANCE_HIGH))
        val tap = android.app.PendingIntent.getActivity(c, 7, i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(4343, android.app.Notification.Builder(c, INSTALL_CHANNEL)
            .setContentTitle("FDS 新版本已就绪")
            .setContentText("点击安装（" + name + "）")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build())
    }

    /** 弹系统安装界面。第一次需要先在系统里允许 FDS 安装应用，这时会先跳到设置页，返回 false。 */
    /** Freeze exactly the bytes handed to Android. Never reuse a previous grant URI. */
    @Synchronized private fun freeze(c: Context, f: File, selfVersion: String?): File {
        val dir = File(c.cacheDir, "updates/verified")
        check(dir.mkdirs() || dir.isDirectory)
        check(dir.canonicalFile == File(c.cacheDir.canonicalFile, "updates/verified"))
        require(!f.canonicalPath.startsWith(dir.canonicalPath + File.separator))
        val old = requireNotNull(dir.listFiles())
        for (previous in old) check(previous.delete())
        val copy = File.createTempFile("verified-", ".apk", dir)
        try {
            UpdateStorage.checkSize(0, f.length())
            f.inputStream().use { input -> copy.outputStream().use { UpdateStorage.copy(input,it,0) } }
            val pm = c.packageManager
            val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            val apk = requireNotNull(pm.getPackageArchiveInfo(copy.path, flags)) { "安装包无法解析" }
            val cert = requireNotNull(apk.signingInfo?.apkContentsSigners?.singleOrNull())
            if (selfVersion != null) {
                check(!BuildConfig.FDS_WORKER_PRODUCTION)
                val current = pm.getPackageInfo(c.packageName, flags)
                check(apk.packageName == c.packageName && apk.versionName == selfVersion &&
                    apk.longVersionCode > current.longVersionCode &&
                    apk.applicationInfo!!.minSdkVersion <= android.os.Build.VERSION.SDK_INT) { "应用、版本或系统要求不匹配" }
                check(cert == current.signingInfo?.apkContentsSigners?.singleOrNull()) { "更新签名与本机不一致" }
                check(apk.applicationInfo!!.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0)
            } else {
                check(apk.packageName != c.packageName && !apk.packageName.startsWith("app.fds.android") &&
                    apk.packageName != app.fds.update.PairRelease.WORKER) { "FDS 更新请使用设置页" }
            }
            return copy
        } catch(e: Exception) { copy.delete(); throw e }
    }

    fun confirmUpdate(c: Context, version: String, done: (String) -> Unit) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            requestInstallPermission(c)
            return done("请允许安装后重试")
        }
        app.fds.update.SensitiveConfirm.request(app.fds.update.SensitivePolicy.OPTIONAL, c,"安装 FDS 更新",
            "版本 " + version + "。确认后将验证包名、签名、系统和版本，再提交系统安装。", {
                val target = freeze(c,apkFile(c,version),version)
                if (launchInstaller(c,target)) "已请求系统安装。如未出现安装界面，请从通知栏打开，或返回此处重试" else "无法启动系统安装"
            }, done)
    }

    internal fun confirmLocalPlugin(c: Context, p: OptionalPackage, file: File, done: (String) -> Unit) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            requestInstallPermission(c)
            return done("请允许 FDS 安装应用，返回后重新点击安装。")
        }
        app.fds.update.SensitiveConfirm.request(app.fds.update.SensitivePolicy.OPTIONAL, c, "安装「${p.title}」",
            "FDS 官方安装包 " + p.version + "。" + p.about + "确认后将再次核对 APK，最终由系统询问是否安装。", {
                val target = freeze(c, file, null)
                try { p.verify(c, target) }
                catch (e: Exception) { target.delete(); throw e }
                if (launchInstaller(c, target)) "已请求系统安装，完成后请返回此处。如未出现安装界面，请重试" else "无法启动系统安装"
            }, done)
    }

    fun install(c: Context, f: File): Boolean = try {
        launchInstaller(c,freeze(c,f,null))
    } catch (_:Exception) { false }

    private fun launchInstaller(c:Context, target:File):Boolean {
        if (!c.packageManager.canRequestPackageInstalls()) {
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(c, c.packageName + ".fileprovider", target)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // 1.9.116：FDS 在后台时，系统（荣耀等）会悄悄拦下弹出的安装界面；同时发一条通知，点它也能装
        try { installNotice(c, i, target.name) } catch (e: Throwable) { }
        try { c.startActivity(i) } catch (e: Exception) { }
        return true
    }
}
