package app.fds.tools.dev

import android.content.Context
import android.util.Base64
import app.fds.core.ai.KeyVault
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * 直接用 GitHub 的接口干活（不再去点网页）：拉代码到工作区、提交改动、看 CI、读报错、下载构建好的 APK。
 * 令牌由用户在「我的 → 右上角齿轮 → 工具与扩展 → GitHub」粘贴，加密存在手机里，只发给 api.github.com。
 */
internal object GitHub {
    const val SLOT = "github"
    private const val API = "https://api.github.com"
    private const val MAX_FILE = 2_000_000L
    private const val MAX_REPO = 80_000_000L
    /** 再大就读不进内存了，当作没改。 */
    private const val MAX_PUSH = 40_000_000L

    class Resp(val code: Int, val text: String)

    fun token(ctx: Context): String {
        val t = try { KeyVault(ctx).load(SLOT) } catch (e: Exception) { null }
        if (t.isNullOrBlank()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "未配置 GitHub 令牌：请用户到「我的 → 右上角齿轮 → 工具与扩展 → GitHub」粘贴令牌（不要自行编造）")
        return t.trim()
    }

    private fun conn(token: String, method: String, url: String): HttpURLConnection {
        val c = URL(if (url.startsWith("http")) url else API + url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
        } catch (e: java.net.ProtocolException) {
            c.requestMethod = "POST"
            c.setRequestProperty("X-HTTP-Method-Override", method)
        }
        c.connectTimeout = 20_000
        c.readTimeout = 90_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        c.setRequestProperty("User-Agent", "FDS-Android")
        return c
    }

    /** 国内连 GitHub 时好时坏：查询（GET）断了会自动再试两次，服务器忙（502~504）也再试。 */
    fun call(token: String, method: String, url: String, body: JsonElement? = null): Resp {
        val tries = if (method == "GET") 3 else 1
        var last: ToolException? = null
        for (i in 0 until tries) {
            if (i > 0) try { Thread.sleep(1500L * i) } catch (e: InterruptedException) { break }
            try {
                val r = callOnce(token, method, url, body)
                if (r.code in 502..504 && i < tries - 1) continue
                return r
            } catch (e: ToolException) {
                if (!(e.message ?: "").startsWith(OFFLINE)) throw e
                last = e
            }
        }
        val m = last?.message ?: OFFLINE
        throw ToolException(ErrorCodes.EXECUTION_FAILED, if (tries > 1) "$m（已自动重试 ${tries - 1} 次。当前网络连接 GitHub 不稳定，请切换网络或稍后重试）" else m)
    }

    private const val OFFLINE = "无法连接 GitHub"

    private fun callOnce(token: String, method: String, url: String, body: JsonElement?): Resp {
        val c = conn(token, method, url)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val s = (if (code < 400) c.inputStream else c.errorStream)
            val text = s?.use { inp ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 30_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "返回的内容过大")
                }
                String(out.toByteArray(), Charsets.UTF_8)
            } ?: ""
            return Resp(code, text)
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, OFFLINE + "：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            c.disconnect()
        }
    }

    private class Fatal(val e: ToolException) : Exception()

    private fun plain(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 90_000
        setRequestProperty("User-Agent", "FDS-Android")
    }

    /**
     * 下载到文件（压缩包、构建产物）。国内网络常常下到一半断掉：断了就接着已经下好的部分续传，
     * 服务器忙也等一会儿再试，最多试 5 次。
     */
    fun download(token: String, url: String, to: File, max: Long, accept: String? = null): Long {
        to.parentFile?.mkdirs()
        to.delete()
        // 发布里的文件会跳转到存储服务器：跳过去时不能再带令牌，否则对方会拒绝。跳转后的地址记下来，续传时直接用
        var direct: String? = null
        var last: ToolException? = null
        for (attempt in 0 until 5) {
            if (attempt > 0) try { Thread.sleep(2000L * attempt) } catch (e: InterruptedException) { break }
            val have = if (to.exists()) to.length() else 0L
            var c: HttpURLConnection? = null
            try {
                var cc = if (direct != null) plain(direct!!) else conn(token, "GET", url)
                if (direct == null && accept != null) {
                    cc.setRequestProperty("Accept", accept)
                    cc.instanceFollowRedirects = false
                    val first = cc.responseCode
                    if (first in 300..399) {
                        val loc = cc.getHeaderField("Location") ?: ""
                        cc.disconnect()
                        if (!loc.startsWith("https://")) throw Fatal(ToolException(ErrorCodes.EXECUTION_FAILED, "下载地址不对"))
                        direct = loc
                        cc = plain(loc)
                    }
                }
                c = cc
                if (have > 0) cc.setRequestProperty("Range", "bytes=$have-")
                val code = cc.responseCode
                if (code !in 200..299) {
                    val t = cc.errorStream?.use { String(it.readBytes()) } ?: ""
                    val err = ToolException(ErrorCodes.EXECUTION_FAILED, explain(code, t))
                    when {
                        code == 416 && have > 0 -> return have
                        code in 500..599 || code == 429 -> { last = err; continue }
                        // 存储服务器的临时地址过期了：重新要一个
                        (code == 403 || code == 400) && direct != null -> { direct = null; last = err; continue }
                        else -> throw Fatal(err)
                    }
                }
                // 服务器不支持续传（回 200）就从头下
                val append = have > 0 && code == 206
                var total = if (append) have else 0L
                cc.inputStream.use { inp ->
                    FileOutputStream(to, append).use { out ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > max) throw Fatal(ToolException(ErrorCodes.EXECUTION_FAILED, "文件过大（超过 " + (max / 1_000_000) + " MB）"))
                            out.write(buf, 0, n)
                        }
                    }
                }
                return total
            } catch (f: Fatal) {
                to.delete()
                throw f.e
            } catch (e: ToolException) {
                last = e
            } catch (e: Exception) {
                last = ToolException(ErrorCodes.EXECUTION_FAILED, "下载中断：" + (e.message ?: e.javaClass.simpleName))
            } finally {
                c?.disconnect()
            }
        }
        to.delete()
        throw ToolException(ErrorCodes.EXECUTION_FAILED, (last?.message ?: "下载失败") +
            "（已自动续传重试 5 次，仍未成功。当前网络连接 GitHub 不稳定，请切换网络或稍后重试）")
    }

    fun explain(code: Int, text: String): String {
        val msg = try { (Json.parseToJsonElement(text).jsonObject["message"] as? JsonPrimitive)?.contentOrNull ?: "" } catch (e: Exception) { "" }
        val hint = when (code) {
            401 -> "令牌无效或过期，请用户重新生成并粘贴"
            403 -> "令牌权限不足（经典令牌需勾选 repo 和 workflow），或请求过于频繁"
            404 -> "未找到：仓库名称错误，或令牌没有该仓库的权限"
            409 -> "仓库是空的或有冲突"
            422 -> "GitHub 拒绝了这个请求"
            else -> "GitHub 返回错误"
        }
        return "$hint [$code]" + if (msg.isNotEmpty()) "：" + msg.take(200) else ""
    }

    fun json(r: Resp): JsonElement {
        if (r.code !in 200..299) throw ToolException(ErrorCodes.EXECUTION_FAILED, explain(r.code, r.text))
        return try { Json.parseToJsonElement(r.text.ifBlank { "{}" }) } catch (e: Exception) { JsonObject(emptyMap()) }
    }

    fun obj(e: JsonElement): JsonObject = e as? JsonObject ?: JsonObject(emptyMap())
    fun str(o: JsonObject?, k: String): String = (o?.get(k) as? JsonPrimitive)?.contentOrNull ?: ""

    /** 哪个令牌对应哪个用户名：换了令牌就重新问。 */
    @Volatile
    private var login: Pair<String, String>? = null

    fun whoami(token: String): String {
        login?.takeIf { it.first == token }?.let { return it.second }
        val l = str(obj(json(call(token, "GET", "/user"))), "login")
        login = token to l
        return l
    }

    /** 仓库里每个文件的类型：能直接运行的脚本（100755）提交后还得能运行。 */
    internal fun modes(tree: JsonObject): Map<String, String> = (tree["tree"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { str(it, "type") == "blob" }.associate { str(it, "path") to str(it, "mode") }

    private val REPO = Regex("""[A-Za-z0-9_.-]{1,100}(/[A-Za-z0-9_.-]{1,100})?""")

    /** "owner/name"；只给名字时补上自己的用户名。 */
    fun repo(token: String, raw: String?): String {
        var r = raw.orEmpty().trim().removePrefix("https://github.com/").removeSuffix(".git").trim('/')
        if (!REPO.matches(r)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "仓库要写成 用户名/仓库名")
        if (!r.contains('/')) r = whoami(token) + "/" + r
        return r
    }

    // ---------- 工作区里的仓库副本 ----------

    fun dir(ctx: Context, repo: String): File = File(CodeWorkspace.root(ctx), "repos").let { File(it, folder(it, repo)) }

    /** 一条 .meta_ 记录说自己的副本放在哪。dir 为空是 1.9.346 以前写的，都放在 仓库名 下。 */
    private class Claim(val repo: String, val dir: String?, val time: Long)

    private fun claims(repos: File, name: String): List<Claim> = repos.listFiles().orEmpty()
        .filter { it.isFile && it.name.startsWith(".meta_") && it.name.endsWith("_$name.json") }.mapNotNull { f ->
            try { val o = Json.parseToJsonElement(f.readText()).jsonObject; val r = str(o, "repo")
                if (r.substringAfter('/') == name) Claim(r, str(o, "dir").ifEmpty { null }, f.lastModified()) else null } catch (e: Exception) { null } }

    /**
     * 这个仓库的副本放在 repos/ 下哪个文件夹：平时就是仓库名；这个名字已经被另一个所有者的同名仓库占了，就用 仓库名@所有者。
     * 以前两个同名仓库共用一个文件夹，拉第二个会把第一个没提交的改动一起删掉。
     */
    internal fun folder(repos: File, repo: String): String {
        val name = repo.substringAfter('/'); val other = name + "@" + repo.substringBefore('/')
        val all = claims(repos, name); val own = all.firstOrNull { it.repo == repo }
        own?.dir?.let { if (it == name || it == other) return it }
        val rivals = all.filter { it.repo != repo && (it.dir ?: name) == name }
        // 旧记录里两个都说在这里：最后拉的那个才是真的
        return if (rivals.all { it.dir == null && own != null && it.time < own.time }) name else other
    }
    private fun metaFile(ctx: Context, repo: String): File = File(CodeWorkspace.root(ctx), "repos/.meta_" + repo.replace('/', '_') + ".json")

    /** git：GitHub 上的指纹和下载下来的不一样的文件（仓库设了换行转换），不记下来会以为别人改过。 */
    class Meta(val repo: String, val branch: String, val base: String, val files: Map<String, String>, val git: Map<String, String> = emptyMap()) {
        /** 上次拉取或提交时，这个文件在 GitHub 上的指纹。 */
        fun known(path: String): String? = git[path] ?: files[path]
    }

    fun saveMeta(ctx: Context, m: Meta) {
        val o = buildJsonObject {
            put("repo", m.repo); put("branch", m.branch); put("base", m.base); put("dir", dir(ctx, m.repo).name)
            put("files", buildJsonObject { for ((k, v) in m.files) put(k, v) })
            if (m.git.isNotEmpty()) put("git", buildJsonObject { for ((k, v) in m.git) put(k, v) })
        }
        app.fds.SafeWrite.text(metaFile(ctx, m.repo), o.toString())
    }

    fun loadMeta(ctx: Context, repo: String): Meta? = try {
        val o = Json.parseToJsonElement(metaFile(ctx, repo).readText()).jsonObject
        fun map(k: String) = (o[k] as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: "" } ?: emptyMap()
        val files = map("files")
        // 旧记录，而那个文件夹后来被同名仓库换掉了：副本已经不在，当成没拉过。否则会把整个仓库看成被删光，一推送就真删了
        if (str(o, "dir").isEmpty() && dir(ctx, repo).name != repo.substringAfter('/')) null
        else Meta(str(o, "repo"), str(o, "branch"), str(o, "base"), files, map("git"))
    } catch (e: Exception) { null }

    /** 和 git 一样的文件指纹，用来判断哪些文件改过。 */
    fun blobSha(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update(("blob " + bytes.size + "\u0000").toByteArray())
        md.update(bytes)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 大文件一段一段算，不整个读进内存。 */
    fun blobSha(f: File): String {
        val md = MessageDigest.getInstance("SHA-1"); md.update(("blob " + f.length() + "\u0000").toByteArray())
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** big：确实改了、但太大提交不了的。不会被推送，重拉时照样要拦住。 */
    class Changes(val changed: List<String>, val added: List<String>, val deleted: List<String>, val big: List<String> = emptyList()) {
        val all get() = changed + added + deleted
        /** 重拉会丢掉的，包括提交不了的大文件。 */
        val local get() = all + big
        /** 只留路径以 only 里某一项开头的。空 = 全部。写文件夹时按整段比，src/a 不会带上 src/ab.kt。 */
        fun only(l: List<String>): Changes { if (l.isEmpty()) return this; val want = l.map { it.trim().trim('/') }.filter { it.isNotEmpty() }
            fun f(x: List<String>) = x.filter { p -> want.any { p == it || p.startsWith("$it/") } }
            return Changes(f(changed), f(added), f(deleted), f(big)) }
    }

    fun localChanges(ctx: Context, m: Meta): Changes = changes(dir(ctx, m.repo), m.files)

    /** 改了什么，和能不能提交是两回事：太大的单独列出来，不能当成没改。 */
    internal fun changes(root: File, files: Map<String, String>): Changes {
        val now = HashMap<String, String>(); val big = ArrayList<String>()
        if (root.isDirectory) for (f in root.walkTopDown()) {
            if (!f.isFile) continue
            val rel = f.relativeTo(root).path.replace('\\', '/')
            // 新加的大文件不提交；原来就有的改大了照样算改动。漏掉它会被当成「已删除」，一推送就从 GitHub 上删掉了
            if (f.length() > MAX_FILE && rel !in files) { big.add(rel); continue }
            now[rel] = blobSha(f); if (f.length() > MAX_PUSH && now[rel] != files[rel]) { big.add(rel); now[rel] = files.getValue(rel) }
        }
        val changed = now.filter { (k, v) -> files[k] != null && files[k] != v }.keys.sorted()
        val added = now.keys.filter { it !in files }.sorted()
        val deleted = files.keys.filter { it !in now }.sorted()
        return Changes(changed, added, deleted, big.sorted())
    }

    /** 将要提交的内容的指纹：文件名和每个文件的内容。读不出来时返回空。 */
    fun changesStamp(ctx: Context, raw: String): String? = try {
        val m = loadMeta(ctx, repo(token(ctx), raw)); val root = m?.let { dir(ctx, it.repo) }
        if (m == null || root == null) null else localChanges(ctx, m).let { ch ->
            blobSha(((ch.changed + ch.added).joinToString("\n") { it + " " + blobSha(File(root, it).readBytes()) } + "\n-" + ch.deleted.joinToString("\n")).toByteArray()) }
    } catch (_: Exception) { null }

    fun headSha(token: String, repo: String, branch: String): String {
        val r = call(token, "GET", "/repos/$repo/git/ref/heads/$branch")
        if (r.code == 404 || r.code == 409) throw ToolException(ErrorCodes.EXECUTION_FAILED, "仓库 $repo 暂无分支 $branch（空仓库）：用 gh.create_repo 新建会自动初始化，或请用户在网页上先建一个 README")
        return str(obj(json(r))["object"] as? JsonObject, "sha")
    }

    fun defaultBranch(token: String, repo: String): String =
        str(obj(json(call(token, "GET", "/repos/$repo"))), "default_branch").ifEmpty { "main" }

    /** 某次提交里每个文件的指纹和类型。文件太多、GitHub 没给全时 full 为 false。 */
    class Tree(val shas: Map<String, String>, val modes: Map<String, String>, val full: Boolean)
    fun tree(token: String, repo: String, sha: String): Tree { val o = obj(json(call(token, "GET", "/repos/$repo/git/trees/$sha?recursive=1")))
        return Tree((o["tree"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { str(it, "type") == "blob" }.associate { str(it, "path") to str(it, "sha") }, modes(o), str(o, "truncated") != "true") }

    /**
     * 要提交的文件里，哪些在 GitHub 上已经不是上次拉取时的样子了。逐个文件比，不看整个仓库的提交号：
     * 只推过 A 之后，没拉下来的 B 仍然算别人改过的。
     */
    internal fun clashes(m: Meta, ch: Changes, now: Map<String, String>): List<String> =
        ch.changed.filter { now[it] != m.known(it) } + ch.added.filter { it in now } + ch.deleted.filter { it in now && now[it] != m.known(it) }

    /** only 一个文件都没对上时给 AI 的话；对上了返回 null。 */
    fun noMatch(names: List<String>, only: List<String>): String? {
        if (names.any { n -> only.any { n.startsWith(it.trim().trimStart('/')) } }) return null
        val top = names.map { if ('/' in it) it.substringBefore('/') + "/" else it }.distinct().sorted().take(40)
        return "未拉取任何文件：仓库中没有以 " + only.joinToString("、") + " 开头的文件。仓库最上层有：" + top.joinToString("、") + "。only 写从仓库最上层开始的路径"
    }

    /** 拉取：zip 下载、解到 repos/<名字>/，记下每个文件的指纹。 */
    fun pull(ctx: Context, token: String, repo: String, branch: String, only: List<String>, addTo: Meta? = null, overwrite: Boolean = false): JsonObject {
        if (addTo == null && !overwrite && loadMeta(ctx, repo) == null && dir(ctx, repo).list()?.isNotEmpty() == true)
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区中已有文件夹 " + CodeWorkspace.rel(ctx, dir(ctx, repo)) + "，且没有它的拉取记录，未覆盖。请先将其改名或移走；确定不需要其中内容时，再用 overwrite=true")
        // addTo != null：在已有副本上“补拉”几个文件，已经在工作区里的文件（含你的改动）一个都不动
        val sha = addTo?.base ?: headSha(token, repo, branch)
        val tmp = File(ctx.cacheDir, "gh_pull.zip")
        download(token, "/repos/$repo/zipball/$sha", tmp, 150_000_000L)
        val root = dir(ctx, repo)
        // 先看 only 有没有对上，再动旧副本：一个文件都没对上还回“成功”，AI 会以为已经拉下来了
        if (only.isNotEmpty()) try {
            ZipFile(tmp).use { z -> noMatch(z.entries().asSequence().filter { !it.isDirectory }.map { it.name.substringAfter('/') }.toList(), only) }
                ?.let { throw ToolException(ErrorCodes.TARGET_NOT_FOUND, it) }
        } catch (e: Exception) { tmp.delete(); throw e }
        // 整个重拉：先解到旁边，全部解好了再换掉旧副本。中途断了，旧副本还是完整的
        val into = if (addTo == null) File(root.parentFile, ".pull_" + root.name).also { it.deleteRecursively() } else root
        check(into.isDirectory || into.mkdirs()) { "无法新建文件夹" }
        val files = HashMap<String, String>()
        if (addTo != null) files.putAll(addTo.files)
        val there = try { tree(token, repo, sha).shas } catch (_: Exception) { emptyMap() }
        val git = HashMap<String, String>(addTo?.git.orEmpty())
        /** 已有副本里落后于 GitHub、自己又没改过的：补拉时换成新的。 */
        fun behind(rel: String) = addTo != null && rel in files && there[rel].let { it != null && it != addTo.known(rel) } && File(into, rel).let { it.isFile && blobSha(it) == files[rel] }
        var added = 0
        val skipped = ArrayList<String>()
        var total = 0L
        try {
            ZipFile(tmp).use { z ->
                for (e in z.entries()) {
                    if (e.isDirectory) continue
                    val rel = e.name.substringAfter('/')
                    if (rel.isEmpty() || rel.contains("..")) continue
                    if (only.isNotEmpty() && only.none { rel.startsWith(it.trim().trimStart('/')) }) continue
                    if (addTo != null && (rel in files || File(into, rel).exists()) && !behind(rel)) continue
                    if (e.size > MAX_FILE || total + e.size > MAX_REPO) { skipped.add(rel); continue }
                    val out = File(into, rel)
                    if (!out.canonicalPath.startsWith(into.canonicalPath + File.separator)) continue
                    out.parentFile?.mkdirs()
                    val bytes = z.getInputStream(e).use { it.readBytes() }
                    out.writeBytes(bytes)
                    total += bytes.size
                    files[rel] = blobSha(bytes); there[rel].let { if (it != null && it != files[rel]) git[rel] = it else git.remove(rel) }
                    added++
                }
            }
            if (into != root) {
                // 最后一道：不管谁来调用，换掉之前都要看一眼有没有没提交的
                if (root.exists() && !overwrite) loadMeta(ctx, repo)?.let { old -> val left = localChanges(ctx, old).local
                    if (left.isNotEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "工作区中的 $repo 有尚未提交的改动（" + left.take(8).joinToString("、") + "），未重新拉取，旧副本保持不变") }
                if (root.exists() && !root.deleteRecursively()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "旧副本未能清除，未完成拉取，请重试")
                if (!into.renameTo(root)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "新副本未能就位，请重试")
            }
        } catch (e: Exception) { if (into != root) into.deleteRecursively(); throw e
        } finally {
            tmp.delete()
        }
        saveMeta(ctx, Meta(repo, branch, sha, files, git))
        val top = (root.listFiles() ?: emptyArray()).sortedBy { it.name }.take(40).map { it.name + if (it.isDirectory) "/" else "" }
        return buildJsonObject {
            put("ok", true)
            put("repo", repo); put("branch", branch); put("commit", sha.take(7))
            put("dir", CodeWorkspace.rel(ctx, root))
            put("files", files.size)
            if (addTo != null) put("added_now", added)
            put("top", buildJsonArray { for (t in top) add(t) })
            if (skipped.isNotEmpty()) put("skipped_big_files", buildJsonArray { for (s in skipped.take(20)) add(s) })
            CodeWorkspace.rel(ctx, root).let { put("next", "看文件：file.list {\"path\":\"$it\"}；读：file.read {\"path\":\"$it/文件\"}；改：file.edit；改完 gh.push 一次提交。路径都以 $it/ 开头") }
        }
    }

    /** 提交：只上传改过的文件，一次 commit。远端在这期间也改了同样的文件时停下，不覆盖。 */
    fun push(ctx: Context, token: String, repo: String, message: String, only: List<String> = emptyList()): JsonObject {
        val m = loadMeta(ctx, repo) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区里没有 $repo 的副本，先 gh.pull")
        val every = localChanges(ctx, m); val ch = every.only(only); val left = every.all - ch.all.toSet()
        if (every.all.isEmpty()) { if (every.big.isNotEmpty()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "未提交：改动的文件过大，无法推送到 GitHub：" + every.big.take(8).joinToString("、"))
            return buildJsonObject { put("ok", true); put("note", "未改动，不用提交") } }
        if (ch.all.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "only 未匹配到任何改动，未提交。当前改动：" + every.all.take(20).joinToString("、") + "。only 写从仓库最上层开始的文件或文件夹")
        val head = headSha(token, repo, m.branch)
        val baseTree = str(obj(json(call(token, "GET", "/repos/$repo/git/commits/$head")))["tree"] as? JsonObject, "sha")
        val now = tree(token, repo, baseTree)
        if (!now.full && head != m.base) throw ToolException(ErrorCodes.EXECUTION_FAILED, "仓库文件过多，无法逐个核对他人的改动，未提交。请先另存自己的改动，重新拉取后再提交")
        val clash = if (now.full) clashes(m, ch, now.shas) else emptyList()
        if (clash.isNotEmpty()) throw ToolException(ErrorCodes.EXECUTION_FAILED,
            "GitHub 上这些文件在你拉取之后也被他人改过，直接提交会覆盖：" + clash.take(10).joinToString("、") + "。未提交。请告诉用户，由用户决定。需要合并时，先把自己的版本另存到仓库以外，再重新拉取")
        val behind = if (now.full) m.files.keys.filter { it !in ch.all && now.shas[it] != m.known(it) }.sorted() else emptyList()
        val root = dir(ctx, repo); val mode = now.modes
        val newShas = HashMap<String, String>()
        val entries = buildJsonArray {
            for (p in ch.changed + ch.added) {
                val bytes = File(root, p).readBytes()
                val blob = obj(json(call(token, "POST", "/repos/$repo/git/blobs", buildJsonObject {
                    put("content", Base64.encodeToString(bytes, Base64.NO_WRAP)); put("encoding", "base64")
                })))
                newShas[p] = blobSha(bytes)
                add(buildJsonObject { put("path", p); put("mode", mode[p]?.ifEmpty { null } ?: "100644"); put("type", "blob"); put("sha", str(blob, "sha")) })
            }
            for (p in ch.deleted) if (!now.full || p in now.shas) add(buildJsonObject { put("path", p); put("mode", "100644"); put("type", "blob"); put("sha", JsonNull) })
        }
        val tree = str(obj(json(call(token, "POST", "/repos/$repo/git/trees", buildJsonObject {
            put("base_tree", baseTree); put("tree", entries)
        }))), "sha")
        val commit = obj(json(call(token, "POST", "/repos/$repo/git/commits", buildJsonObject {
            put("message", message); put("tree", tree); put("parents", buildJsonArray { add(head) })
        })))
        val newSha = str(commit, "sha")
        json(call(token, "PATCH", "/repos/$repo/git/refs/heads/${m.branch}", buildJsonObject { put("sha", newSha); put("force", false) }))
        val files = HashMap(m.files)
        files.putAll(newShas)
        for (p in ch.deleted) files.remove(p)
        saveMeta(ctx, Meta(repo, m.branch, newSha, files, m.git - ch.all.toSet()))
        return buildJsonObject {
            put("ok", true)
            put("commit", newSha.take(7))
            put("changed", ch.changed.size); put("added", ch.added.size); put("deleted", ch.deleted.size)
            put("files", buildJsonArray { for (p in ch.all.take(30)) add(p) })
            if (left.isNotEmpty()) { put("not_pushed", buildJsonArray { for (p in left.take(30)) add(p) }); put("not_pushed_count", left.size) }
            if (every.big.isNotEmpty()) put("too_big", buildJsonArray { for (p in every.big.take(20)) add(p) })
            if (behind.isNotEmpty()) put("behind", "GitHub 上还有 ${behind.size} 个文件比工作区中的新（" + behind.take(6).joinToString("、") + "）。要改它们，先用 gh.pull 的 only 补拉这些文件")
            put("next", "用 gh.runs（wait_seconds 设 240 左右）等 CI 跑完")
        }
    }
}

// ---------------- 工具 ----------------

private fun a(args: JsonObject, k: String): String? = (args[k] as? JsonPrimitive)?.contentOrNull
private fun s(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun schema(required: List<String>, vararg p: Pair<String, JsonObject>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject { for ((k, v) in p) put(k, v) })
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}
private fun desc(id: String, name: String, d: String, sc: JsonObject, risk: RiskLevel, approval: ApprovalMode, readOnly: Boolean, timeout: Long = 120_000) =
    ToolDescriptor(id = id, version = 1, name = name, description = d, inputSchema = sc, risk = risk,
        requiredCapabilities = emptySet(), approval = approval, timeoutMs = timeout, readOnly = readOnly)

class GhWhoamiTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.whoami", "GitHub 账号", "检查 GitHub 令牌能不能用，返回用户名和最近更新的仓库。",
        schema(emptyList()), RiskLevel.LOW, ApprovalMode.NEVER, true)
    override fun describeAction(arguments: JsonObject) = "检查 GitHub 连接"
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val login = GitHub.whoami(t)
        val repos = GitHub.json(GitHub.call(t, "GET", "/user/repos?sort=updated&per_page=15")) as? JsonArray
        return buildJsonObject {
            put("login", login)
            put("repos", buildJsonArray { repos?.forEach { r -> add(GitHub.str(r as? JsonObject, "full_name")) } })
        }
    }
}

class GhCreateRepoTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.create_repo", "新建 GitHub 仓库", "在用户的 GitHub 上新建仓库（自动带一个 README，之后可以直接 gh.pull）。默认私有。",
        schema(listOf("name"), "name" to s(100), "private" to buildJsonObject { put("type", "boolean") }, "description" to s(200)),
        RiskLevel.MEDIUM, ApprovalMode.ALWAYS, false)
    override fun describeAction(arguments: JsonObject) = "在 GitHub 新建仓库 " + (a(arguments, "name") ?: "") +
        (if (a(arguments, "private") == "false") "（公开）" else "（私有）")
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val o = GitHub.obj(GitHub.json(GitHub.call(t, "POST", "/user/repos", buildJsonObject {
            put("name", a(arguments, "name").orEmpty().trim())
            put("private", a(arguments, "private") != "false")
            put("auto_init", true)
            a(arguments, "description")?.let { put("description", it) }
        })))
        return buildJsonObject { put("ok", true); put("repo", GitHub.str(o, "full_name")); put("url", GitHub.str(o, "html_url")) }
    }
}

class GhPullTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.pull", "拉取仓库代码",
        "把 GitHub 仓库的代码下载到编程工作区 repos/<仓库名>/，之后用 file.read/file.edit 改，gh.push 提交。已拉过时再给 only，会把这些文件补进现有副本，不动已有文件和改动；不给 only 会整个重拉（有没提交的改动时会停下，除非 overwrite=true）。" +
            "仓库很大时用 only 只拉需要的文件夹（如 [\"app/src\"]）。单个文件超过 2MB 的不下载。",
        schema(listOf("repo"), "repo" to s(200), "branch" to s(100),
            "only" to buildJsonObject { put("type", "array"); put("items", s(200)); put("maxItems", 10) },
            "overwrite" to buildJsonObject { put("type", "boolean") }),
        RiskLevel.LOW, ApprovalMode.NEVER, false, 300_000)
    override fun describeAction(arguments: JsonObject) = "从 GitHub 拉取 " + (a(arguments, "repo") ?: "")
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        val old = GitHub.loadMeta(context, repo)
        val only = (arguments["only"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        val overwrite = a(arguments, "overwrite") == "true"
        val wantBranch = a(arguments, "branch")?.trim()?.ifEmpty { null }
        if (old != null && !overwrite) {
            val ch = GitHub.localChanges(context, old)
            val sameBranch = wantBranch == null || wantBranch == old.branch
            if (only.isNotEmpty() && sameBranch) {
                // 只要几个文件：如果 GitHub 上没新提交，就补拉进现有副本，不动已有文件和你的改动
                val head = GitHub.headSha(t, repo, old.branch)
                if (head == old.base) return GitHub.pull(context, t, repo, old.branch, only, addTo = old)
                // GitHub 上有新提交：没改动就把原来的文件加上新要的一起重新拉，保证都是最新版
                if (ch.local.isEmpty()) return GitHub.pull(context, t, repo, old.branch, (old.files.keys + only).distinct())
            }
            if (ch.local.isNotEmpty()) throw ToolException(ErrorCodes.EXECUTION_FAILED,
                "工作区中的 $repo 有尚未提交的改动（" + ch.local.take(8).joinToString("、") + "）。先 gh.push，或确定不要了再用 overwrite=true")
        }
        val branch = wantBranch ?: old?.branch?.ifEmpty { null } ?: GitHub.defaultBranch(t, repo)
        return GitHub.pull(context, t, repo, branch, only, overwrite = overwrite)
    }
}

class GhDiffTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.diff", "看本地改动", "列出工作区里这个仓库相对上次拉取/提交改了哪些文件（提交前先看一眼）。",
        schema(listOf("repo"), "repo" to s(200)), RiskLevel.LOW, ApprovalMode.NEVER, true)
    override fun describeAction(arguments: JsonObject) = "查看 " + (a(arguments, "repo") ?: "") + " 的本地改动"
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        val m = GitHub.loadMeta(context, repo) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $repo 的副本，先 gh.pull")
        val ch = GitHub.localChanges(context, m)
        return buildJsonObject {
            put("changed", buildJsonArray { for (p in ch.changed) add(p) })
            put("added", buildJsonArray { for (p in ch.added) add(p) })
            put("deleted", buildJsonArray { for (p in ch.deleted) add(p) })
            if (ch.big.isNotEmpty()) { put("too_big", buildJsonArray { for (p in ch.big) add(p) }); put("note", "too_big 中的文件有改动，但过大，无法推送") }
        }
    }
}

class GhPushTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.push", "提交到 GitHub",
        "把工作区里这个仓库的全部改动（自动找出改了、加了、删了哪些文件）作为一次提交推到 GitHub。message 写清这次改了什么。工作区里还有他人未完成的改动时，用 only 只提交自己的文件或文件夹，其余的原样留着。推送后通常会触发 CI。",
        schema(listOf("repo", "message"), "repo" to s(200), "message" to s(300), "only" to buildJsonObject { put("type", "array"); put("items", s(300)); put("maxItems", 100) }),
        RiskLevel.MEDIUM, ApprovalMode.ALWAYS, false, 300_000)
    private fun only(o: JsonObject) = (o["only"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    override fun describeAction(arguments: JsonObject): String {
        val n = try {
            val t = GitHub.token(context)
            val repo = GitHub.repo(t, a(arguments, "repo"))
            GitHub.loadMeta(context, repo)?.let { m -> GitHub.localChanges(context, m).only(only(arguments)).all }
        } catch (e: Exception) { null }
        return "推送到 GitHub " + (a(arguments, "repo") ?: "") + "：" + (a(arguments, "message") ?: "") +
            (if (n != null) "（" + n.size + " 个文件：" + n.take(6).joinToString("、") + (if (n.size > 6) "…" else "") + "）" else "")
    }
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        return GitHub.push(context, t, repo, a(arguments, "message").orEmpty().ifBlank { "Update from FDS" }, only(arguments))
    }
}

class GhRunsTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.runs", "看 CI 结果",
        "看仓库最近的 GitHub Actions 运行（CI）：状态、结果、编号。wait_seconds>0 时会一直等到最新一次跑完（最多 300 秒，每 15 秒看一次），用在刚 gh.push 之后。",
        schema(listOf("repo"), "repo" to s(200), "wait_seconds" to buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 300) }),
        RiskLevel.LOW, ApprovalMode.NEVER, true, 330_000)
    override fun describeAction(arguments: JsonObject) = "查看 " + (a(arguments, "repo") ?: "") + " 的 CI"
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        val wait = (a(arguments, "wait_seconds")?.toIntOrNull() ?: 0).coerceIn(0, 300)
        val end = System.currentTimeMillis() + wait * 1000L
        var runs: JsonArray
        while (true) {
            runs = (GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/repos/$repo/actions/runs?per_page=5")))["workflow_runs"] as? JsonArray)
                ?: JsonArray(emptyList())
            val latest = runs.firstOrNull() as? JsonObject
            val done = latest == null || GitHub.str(latest, "status") == "completed"
            if (done || System.currentTimeMillis() >= end) break
            try { Thread.sleep(15_000) } catch (e: InterruptedException) { break }
        }
        return buildJsonObject {
            put("runs", buildJsonArray {
                for (r in runs) {
                    val o = r as? JsonObject ?: continue
                    add(buildJsonObject {
                        put("id", GitHub.str(o, "id")); put("name", GitHub.str(o, "name"))
                        put("status", GitHub.str(o, "status")); put("conclusion", GitHub.str(o, "conclusion"))
                        put("commit", GitHub.str(o, "head_sha").take(7)); put("title", GitHub.str(o, "display_title").take(80))
                        put("created", GitHub.str(o, "created_at"))
                    })
                }
            })
            put("hint", "conclusion=failure 时用 gh.run_log 读报错；success 时可用 gh.artifact 下载构建产物")
        }
    }
}

class GhRunLogTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.run_log", "读 CI 报错",
        "读一次 CI 运行里失败步骤的日志，只挑出报错行（e: 文件:行号、What went wrong、测试失败等）。run_id 来自 gh.runs。",
        schema(listOf("repo", "run_id"), "repo" to s(200), "run_id" to s(30)),
        RiskLevel.LOW, ApprovalMode.NEVER, true, 180_000)
    override fun describeAction(arguments: JsonObject) = "读 CI 报错（第 " + (a(arguments, "run_id") ?: "") + " 次运行）"
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        val id = a(arguments, "run_id").orEmpty().filter { it.isDigit() }
        if (id.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "run_id 要是数字")
        val jobs = (GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/repos/$repo/actions/runs/$id/jobs")))["jobs"] as? JsonArray) ?: JsonArray(emptyList())
        val failed = jobs.mapNotNull { it as? JsonObject }.filter { GitHub.str(it, "conclusion") == "failure" }
        return buildJsonObject {
            if (failed.isEmpty()) put("note", "这次运行没有失败的任务")
            put("jobs", buildJsonArray {
                for (j in failed.take(3)) {
                    val steps = (j["steps"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                        ?.filter { GitHub.str(it, "conclusion") == "failure" }?.map { GitHub.str(it, "name") } ?: emptyList()
                    val log = GitHub.call(t, "GET", "/repos/$repo/actions/jobs/" + GitHub.str(j, "id") + "/logs")
                    add(buildJsonObject {
                        put("job", GitHub.str(j, "name"))
                        put("failed_steps", buildJsonArray { for (st in steps) add(st) })
                        put("errors", if (log.code in 200..299) LogDigest.extract(log.text) else GitHub.explain(log.code, log.text))
                    })
                }
            })
        }
    }
}

// Integrity within this archive only. Authenticity still requires the trusted run summary.
internal fun inspectLabZip(zip: File): Map<String, String> = ZipFile(zip).use { z ->
    val files = setOf("LAB-host.apk", "LAB-worker.apk", "LAB-bridge.apk")
    val entries = z.entries().toList()
    require(entries.size == 4 && entries.map { it.name }.toSet() == files + "SHA256SUMS")
    val sums = z.getEntry("SHA256SUMS")
    require(sums.size in 1L..1024L)
    val raw = ByteArray(sums.size.toInt())
    java.io.DataInputStream(z.getInputStream(sums)).use {
        it.readFully(raw)
        require(it.read() == -1)
    }
    val lines = String(raw, Charsets.US_ASCII).removeSuffix("\n").split('\n')
    require(lines.size == files.size)
    val buffer = ByteArray(65536)
    files.associateWith { file ->
        val entry = z.getEntry(file)
        require(entry.size in 1L..300_000_000L)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var count = 0L
        z.getInputStream(entry).use { stream ->
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                count += n
                require(count <= entry.size)
                digest.update(buffer, 0, n)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        require(count == entry.size && "$hash  $file" in lines)
        hash
    }
}

class GhArtifactTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.artifact", "下载构建产物",
        "下载一次 CI 运行生成的产物（比如 APK）到工作区 files/。CLEAN-DEVICE-ONLY 内测包保留完整 ZIP 并校验，其他产物取首个 APK。不给 run_id 就用最近一次成功的运行。之后用 ws.export 存到手机 Download，告诉用户去点开安装。",
        schema(listOf("repo"), "repo" to s(200), "run_id" to s(30), "name" to s(100)),
        RiskLevel.LOW, ApprovalMode.NEVER, false, 600_000)
    override fun describeAction(arguments: JsonObject) = "下载 " + (a(arguments, "repo") ?: "") + " 的构建产物"
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        var id = a(arguments, "run_id").orEmpty().filter { it.isDigit() }
        if (id.isEmpty()) {
            val runs = GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/repos/$repo/actions/runs?status=success&per_page=1")))["workflow_runs"] as? JsonArray
            id = GitHub.str(runs?.firstOrNull() as? JsonObject, "id")
            if (id.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "尚未成功的 CI 运行")
        }
        val list = (GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/repos/$repo/actions/runs/$id/artifacts")))["artifacts"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject } ?: emptyList()
        if (list.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "本次运行没有产物（可能未上传，或已过期）")
        val want = a(arguments, "name")?.trim().orEmpty()
        val art = if (want.isEmpty()) list.first() else list.singleOrNull { GitHub.str(it, "name") == want }
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "未找到唯一同名产物，请核对名称")
        val name = GitHub.str(art, "name").ifEmpty { "artifact" }.replace(Regex("""[^\w.-]"""), "_")
        val dataDir = File(CodeWorkspace.root(context), "files")
        val zip = File(dataDir, "$name.zip")
        val size = GitHub.download(t, "/repos/$repo/actions/artifacts/" + GitHub.str(art, "id") + "/zip", zip, 300_000_000L)
        if (name.startsWith("CLEAN-DEVICE-ONLY-")) {
            // Keep the entire lab set together. Never offer an installation shortcut.
            val report = try {
                inspectLabZip(zip)
            } catch (e: Exception) {
                throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "内测压缩包不完整或校验失败，请勿安装")
            }
            return buildJsonObject {
                put("ok", true)
                put("artifact", name)
                put("run_id", id)
                put("saved", CodeWorkspace.rel(context, zip))
                put("bytes", size)
                put("sha256", buildJsonObject { report.forEach { (file, hash) -> put(file, hash) } })
                put("next", "仅限空白测试机。请先与本次 Actions 摘要核对三个 SHA-256 和签名证书，禁止覆盖日用 FDS。")
            }
        }
        var apk: String? = null
        try {
            ZipFile(zip).use { z ->
                val e = z.entries().toList().firstOrNull { !it.isDirectory && it.name.endsWith(".apk") }
                if (e != null) {
                    val out = File(dataDir, e.name.substringAfterLast('/'))
                    z.getInputStream(e).use { inp -> FileOutputStream(out).use { inp.copyTo(it) } }
                    apk = CodeWorkspace.rel(context, out)
                }
            }
        } catch (e: Exception) { }
        if (apk != null) zip.delete()
        return buildJsonObject {
            put("ok", true)
            put("artifact", GitHub.str(art, "name")); put("run_id", id)
            put("saved", apk ?: CodeWorkspace.rel(context, zip)); put("bytes", size)
            put("next", "用 ws.export（name=" + (apk ?: CodeWorkspace.rel(context, zip)) + "）存到 Download，然后告诉用户去文件管理里点开安装")
        }
    }
}


/** 1.9.162：手动启动一个 GitHub 工作流（workflow_dispatch），不用再让用户去网页上点「Run workflow」。 */
class GhDispatchTool(private val context: Context) : Tool {
    override val descriptor = desc("gh.dispatch", "手动启动工作流",
        "手动运行仓库中的一个 GitHub Actions 工作流（等于网页上点 Run workflow）。workflow 写工作流文件名（如 worker-production-build.yml）；" +
            "ref 默认 main；inputs 写输入项（如 {\"export_lab\":\"true\"}）。之后用 gh.runs 看结果。",
        schema(listOf("repo", "workflow"), "repo" to s(200), "workflow" to s(200), "ref" to s(100),
            "inputs" to buildJsonObject { put("type", "object") }),
        RiskLevel.MEDIUM, ApprovalMode.ALWAYS, false, 60_000)
    override fun describeAction(arguments: JsonObject) = "在 " + (a(arguments, "repo") ?: "") + " 手动运行工作流 " + (a(arguments, "workflow") ?: "") +
        (a(arguments, "ref")?.trim()?.takeIf { it.isNotEmpty() && it != "main" }?.let { "\n分支：$it" } ?: "") +
        ((arguments["inputs"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let { "\n输入：" + it.toString().take(500) } ?: "")
    override fun execute(arguments: JsonObject): JsonObject {
        val t = GitHub.token(context)
        val repo = GitHub.repo(t, a(arguments, "repo"))
        val wf = a(arguments, "workflow")?.trim()?.substringAfterLast('/').orEmpty()
        if (wf.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "workflow 不能为空")
        val ref = a(arguments, "ref")?.trim()?.ifEmpty { null } ?: "main"
        val inputs = (arguments["inputs"] as? JsonObject) ?: JsonObject(emptyMap())
        val body = buildJsonObject {
            put("ref", ref)
            put("inputs", buildJsonObject { for ((k, v) in inputs) put(k, (v as? JsonPrimitive)?.contentOrNull ?: v.toString()) })
        }
        val r = GitHub.call(t, "POST", "/repos/$repo/actions/workflows/" + java.net.URLEncoder.encode(wf, "UTF-8") + "/dispatches", body)
        if (r.code !in 200..299) throw ToolException(ErrorCodes.EXECUTION_FAILED, "GitHub 拒绝了（" + r.code + "）：" + r.text.take(300))
        return buildJsonObject { put("started", true); put("workflow", wf); put("ref", ref); put("next", "过 10 秒用 gh.runs 看这次运行") }
    }
}
