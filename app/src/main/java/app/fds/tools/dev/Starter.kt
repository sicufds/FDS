package app.fds.tools.dev

import android.content.Context
import android.os.Environment
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 一站式起步：没有电脑、没用过 GitHub 的人，在 FDS 里点几下就有一个能自动构建的项目。
 * 起步代码打包在 assets/starters/<种类>/ 里（以 . 开头的文件存成 _ 开头，因为安卓打包会丢掉点开头的文件）。
 */
object Starter {
    enum class Kind(val id: String, val title: String, val defaultName: String, val private: Boolean) {
        ANDROID("android", "安卓应用", "my-app", true),
        WEB("web", "网页小工具", "my-site", false)
    }

    class Created(val repo: String, val kind: Kind, val pagesUrl: String)

    /**
     * GitHub 上已经有同名仓库。fromFds：根目录有 fds.json，看起来是 FDS 建的起步项目。
     * empty：几乎是空的（只有 README 之类），多半是上次没建完，可以把起步代码补进去。
     */
    class RepoExists(val repo: String, val fromFds: Boolean, val empty: Boolean = false) :
        Exception("你的 GitHub 上已有叫 " + repo.substringAfter('/') + " 的仓库")

    /** 删仓库要的令牌权限页（比平时多勾一个 delete_repo）。 */
    const val TOKEN_URL_WITH_DELETE = "https://github.com/settings/tokens/new?scopes=repo,workflow,delete_repo&description=FDS"

    /** 仓库名：只留小写字母、数字、- 和 _，1~60 个字。不合格返回 null。 */
    fun safeName(raw: String): String? {
        val s = raw.trim().lowercase().replace(' ', '-')
        if (s.isEmpty() || s.length > 60) return null
        if (!Regex("[a-z0-9][a-z0-9_.-]*").matches(s)) return null
        if (s.endsWith(".git")) return null
        return s
    }

    /**
     * 存进 assets 时把开头的点换成“dot-”（.github → dot-github）。
     * 不能用点也不能用下划线开头：安卓打包会悄悄丢掉点开头的文件和下划线开头的文件夹（以前就这样丢了 build.yml）。
     */
    fun storedPath(real: String): String =
        real.split('/').joinToString("/") { if (it.startsWith(".")) "dot-" + it.substring(1) else it }

    fun pagesUrl(owner: String, name: String) = "https://" + owner.lowercase() + ".github.io/" + name + "/"

    /** 令牌缺哪些权限（经典令牌才查得到；新式令牌查不到就当没问题，真缺了提交时会报错）。 */
    fun missingScopes(token: String): List<String> {
        val c = URL("https://api.github.com/user").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "FDS-Android")
            val code = c.responseCode
            if (code == 401) throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "该令牌无效（可能复制不完整或已过期），请重新生成后粘贴")
            if (code !in 200..299) throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "GitHub 返回错误 [$code]，请稍后重试")
            val scopes = c.getHeaderField("X-OAuth-Scopes") ?: return emptyList()
            val have = scopes.split(',').map { it.trim() }.toSet()
            return listOf("repo", "workflow").filter { it !in have }
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "无法连接 GitHub：" + (e.message ?: e.javaClass.simpleName) + "。当前网络可能无法访问 GitHub，请切换网络或稍后重试")
        } finally {
            c.disconnect()
        }
    }

    private fun copyStarter(ctx: Context, kind: Kind, to: File): Int {
        val base = "starters/" + kind.id + "/"
        val list = ctx.assets.open(base + "files.txt").bufferedReader().use { it.readLines() }.map { it.trim() }.filter { it.isNotEmpty() }
        for (p in list) {
            val out = File(to, p)
            out.parentFile?.mkdirs()
            try {
                ctx.assets.open(base + storedPath(p)).use { inp -> out.outputStream().use { inp.copyTo(it) } }
            } catch (e: java.io.FileNotFoundException) {
                throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "FDS 安装包缺少起步文件 $p（与网络无关）。请更新 FDS 后重试")
            }
        }
        return list.size
    }

    /** 仓库几乎是空的：空仓库，或者根目录只有 README、.gitignore、LICENSE。 */
    private fun looksEmpty(token: String, repo: String): Boolean = try {
        val r = GitHub.call(token, "GET", "/repos/$repo/contents")
        when {
            r.code == 404 -> true
            r.code in 200..299 -> (GitHub.json(r) as? JsonArray)?.all {
                GitHub.str(it as? JsonObject, "name").lowercase() in setOf("readme.md", ".gitignore", "license")
            } ?: false
            else -> false
        }
    } catch (e: Exception) { false }

    /** 在用户的 GitHub 上建好项目、放进起步代码并提交。每一步用 step 报给界面。 */
    fun create(ctx: Context, token: String, kind: Kind, name: String, step: (String) -> Unit): Created {
        val owner = GitHub.whoami(token)
        val repo = "$owner/$name"
        step("检查 GitHub 上是否存在同名仓库")
        val existing = GitHub.call(token, "GET", "/repos/$repo")
        if (existing.code in 200..299) {
            val marker = try { GitHub.call(token, "GET", "/repos/$repo/contents/fds.json").code in 200..299 } catch (e: Exception) { false }
            throw RepoExists(repo, marker, !marker && looksEmpty(token, repo))
        }
        step("在 GitHub 上建仓库 $repo")
        val r = GitHub.call(token, "POST", "/user/repos", buildJsonObject {
            put("name", name)
            put("private", kind.private)
            put("auto_init", true)
            put("description", "由 FDS 创建的" + kind.title)
        })
        if (r.code == 422 && r.text.contains("already exists")) throw RepoExists(repo, false)
        GitHub.json(r)
        return fill(ctx, token, kind, repo, step)
    }

    /** 把起步代码放进一个仓库（刚建的，或者上次没建完、几乎是空的）并提交。 */
    fun fill(ctx: Context, token: String, kind: Kind, repo: String, step: (String) -> Unit): Created {
        val owner = repo.substringBefore('/')
        val name = repo.substringAfter('/')
        step("把仓库下载到手机")
        var branch = "main"
        var lastErr: Exception? = null
        for (i in 0 until 6) {
            try {
                branch = GitHub.defaultBranch(token, repo)
                GitHub.pull(ctx, token, repo, branch, emptyList())
                lastErr = null
                break
            } catch (e: Exception) {
                if (e is ToolException && e.code == app.fds.core.tool.ErrorCodes.TARGET_NOT_ALLOWED) throw e   // 有没提交的改动，重试也一样
                lastErr = e
                Thread.sleep(2500)
            }
        }
        if (lastErr != null) throw lastErr
        step("写入起步代码")
        copyStarter(ctx, kind, GitHub.dir(ctx, repo))
        step("提交到 GitHub")
        try {
            GitHub.push(ctx, token, repo, "FDS 起步模板：" + kind.title)
        } catch (e: ToolException) {
            val m = e.message ?: ""
            if (kind == Kind.ANDROID && (m.contains("[404]") || m.contains("[403]")))
                throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "提交被 GitHub 拒绝：令牌可能未勾选 workflow。请重新生成令牌，并勾选 repo 和 workflow")
            throw e
        }
        var url = ""
        if (kind == Kind.WEB) {
            step("开通网页地址")
            url = pagesUrl(owner, name)
            val p = GitHub.call(token, "POST", "/repos/$repo/pages", buildJsonObject {
                put("source", buildJsonObject { put("branch", branch); put("path", "/") })
            })
            if (p.code !in 200..299 && p.code != 409) GitHub.json(p)
            try { GitHub.call(token, "PATCH", "/repos/$repo", buildJsonObject { put("homepage", url) }) } catch (e: Exception) { }
        }
        ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit()
            .putString(DevMode.KEY_REPO, repo)
            .putString(KEY_LAST_REPO, repo).putString(KEY_LAST_KIND, kind.id).putString(KEY_LAST_URL, url)
            .apply()
        return Created(repo, kind, url)
    }

    /** 直接用 GitHub 上已有的仓库：开发模式和“看成果”都指向它，不改里面的任何东西。 */
    fun useExisting(ctx: Context, token: String, kind: Kind, repo: String): Created {
        val url = if (kind == Kind.WEB) pagesUrl(repo.substringBefore('/'), repo.substringAfter('/')) else ""
        ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit()
            .putString(DevMode.KEY_REPO, repo)
            .putString(KEY_LAST_REPO, repo).putString(KEY_LAST_KIND, kind.id).putString(KEY_LAST_URL, url)
            .apply()
        return Created(repo, kind, url)
    }

    /** 删掉 GitHub 上的仓库（不能恢复）。令牌没有 delete_repo 权限时给出能看懂的说明。 */
    fun deleteRepo(token: String, repo: String) {
        val r = GitHub.call(token, "DELETE", "/repos/$repo")
        if (r.code == 204 || r.code == 404) {
            // 删完 GitHub 要一小会儿才放开这个名字
            Thread.sleep(3000)
            return
        }
        if (r.code == 403) throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED,
            "令牌没有删除仓库的权限。请点击“前往开启删除权限”，生成新令牌时勾选 repo、workflow、delete_repo，粘贴后再删除；也可以更换名称")
        GitHub.json(r)
    }

    /** 删掉同名仓库（连手机里的旧副本）再重新建。 */
    fun recreate(ctx: Context, token: String, kind: Kind, name: String, step: (String) -> Unit): Created {
        val repo = GitHub.whoami(token) + "/" + name
        step("删除 GitHub 上的 $repo")
        deleteRepo(token, repo)
        try { GitHub.dir(ctx, repo).deleteRecursively() } catch (e: Exception) { }
        return create(ctx, token, kind, name, step)
    }

    const val KEY_LAST_REPO = "starter_repo"
    const val KEY_LAST_KIND = "starter_kind"
    const val KEY_LAST_URL = "starter_url"

    /** 最近一次构建：running / success / failure / none。 */
    fun buildState(token: String, repo: String): String {
        val runs = GitHub.obj(GitHub.json(GitHub.call(token, "GET", "/repos/$repo/actions/runs?per_page=1")))["workflow_runs"] as? JsonArray
        val run = runs?.firstOrNull() as? JsonObject ?: return "none"
        if (GitHub.str(run, "status") != "completed") return "running"
        return if (GitHub.str(run, "conclusion") == "success") "success" else "failure"
    }

    /** 网页开通了没（GitHub Pages 第一次一般要一两分钟）。 */
    fun pagesReady(url: String): Boolean = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 15_000
        c.instanceFollowRedirects = true
        val ok = c.responseCode in 200..299
        c.disconnect()
        ok
    } catch (e: Exception) { false }

    /** 下载 Releases 里最新的 APK 到 FDS 自己的下载文件夹。 */
    fun downloadApk(ctx: Context, token: String, repo: String): File {
        val rel = GitHub.obj(GitHub.json(GitHub.call(token, "GET", "/repos/$repo/releases/tags/latest")))
        val asset = (rel["assets"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.firstOrNull { GitHub.str(it, "name").endsWith(".apk") }
            ?: throw ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, "Releases 里尚未 APK，构建可能尚未完成")
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir
        val out = File(dir, repo.substringAfter('/') + ".apk")
        GitHub.download(token, GitHub.str(asset, "url"), out, 300_000_000L, accept = "application/octet-stream")
        return out
    }
}
