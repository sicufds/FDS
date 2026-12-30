package app.fds.tools.dev

import android.content.Context
import android.os.Environment
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 没电脑的开发闭环：一次 dev.ship 把「版本号加一 → 推送 → 等构建 → 红了把报错交回来 / 绿了下载并弹安装」做完。
 * 红了 AI 按报错改了再调一次；连续红 [DevMode.MAX_FIX_ROUNDS] 轮就停下来告诉用户。每一步都写进 AI 终端。
 */
object Ship {
    private val codeRe = Regex("""(versionCode\s*=?\s*)(\d+)""")
    private val nameRe = Regex("""(versionName\s*=?\s*")([^"]*)(")""")

    /** 纯逻辑：1.2.9 → 1.2.10；没有数字就在后面加 .1。 */
    fun nextName(v: String): String {
        val m = Regex("""(\d+)(?!.*\d)""").find(v) ?: return if (v.isBlank()) "1" else "$v.1"
        return v.substring(0, m.range.first) + (m.value.toLong() + 1) + v.substring(m.range.last + 1)
    }

    /** 纯逻辑：把 gradle 文件里的 versionCode +1、versionName 最后一位 +1。返回 (新文字, 新版本名)，找不到 versionCode 返回 null。 */
    fun bumpGradle(text: String): Pair<String, String>? {
        val c = codeRe.find(text) ?: return null
        var out = text.replaceRange(c.range, c.groupValues[1] + (c.groupValues[2].toLong() + 1))
        var name = ""
        nameRe.find(out)?.let { n ->
            name = nextName(n.groupValues[2])
            out = out.replaceRange(n.range, n.groupValues[1] + name + n.groupValues[3])
        }
        return out to name
    }

    private val SIDE = Regex("test|security|emulator|probe|lint|release|publish|deploy|测试|发布|检查", RegexOption.IGNORE_CASE)
    private val BUILD = Regex("fds ci|public ci|build|构建|android|apk|\\bci\\b", RegexOption.IGNORE_CASE)
    /** 纯逻辑：几个工作流里哪个是产出安装包的构建。名字各仓库不同，先排除测试和发布，再选名字像构建的；都不像就用剩下的第一个。 */
    fun mainBuild(names: List<String>): Int { val left = names.indices.filter { !SIDE.containsMatchIn(names[it]) }
        return left.firstOrNull { BUILD.containsMatchIn(names[it]) } ?: left.firstOrNull() ?: names.indices.firstOrNull { BUILD.containsMatchIn(names[it]) } ?: -1 }

    /** 纯逻辑：第 round 轮构建红了之后让 AI 怎么做。 */
    fun advice(round: Int, max: Int = DevMode.MAX_FIX_ROUNDS): String =
        if (round < max) "第 $round 轮构建没过（最多自己修 $max 轮）。按 errors 中的文件和行号先 code.read 看准，再 code.edit 修，然后再调一次 dev.ship（bump=false，版本号已加过了）。"
        else "已连续 $round 轮没修好：停下来，不要再试。用大白话告诉用户卡在哪、报错关键的一两行、你试过什么。"

    /** 在仓库副本里找版本号文件。 */
    fun gradleFile(root: File): File? =
        listOf("app/build.gradle.kts", "app/build.gradle", "build.gradle.kts", "build.gradle").map { File(root, it) }
            .firstOrNull { it.isFile && codeRe.containsMatchIn(it.readText()) }

    private fun failKey(repo: String) = "ship_fail_" + repo.replace('/', '_')
    fun rounds(c: Context, repo: String) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getInt(failKey(repo), 0)
    fun setRounds(c: Context, repo: String, n: Int) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putInt(failKey(repo), n).apply()
}

private fun term(text: String) { try { app.fds.AiTerminal.add("sys", "dev.ship · " + text) } catch (e: Throwable) { } }
private fun arg(args: JsonObject, k: String): String? = (args[k] as? JsonPrimitive)?.contentOrNull

class DevShipTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "dev.ship", version = 1, name = "发版：推送、等构建、装到手机",
        description = "改完代码后用它一步发版：版本号自动加一（bump，默认开）→ 推送工作区中的改动 → 等 CI 跑完（最多等 wait_seconds，默认 300）。" +
            "构建红了：返回报错行和第几轮，按报错修好再调一次（bump=false），最多 3 轮。构建绿了：自动下载 APK 并弹出系统安装界面（install，默认开，用户点安装）。" +
            "还在跑就返回 running，用 action=status 再看。网页项目 install=false。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("repo", buildJsonObject { put("type", "string"); put("maxLength", 200) })
                put("message", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("action", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add("ship"); add("status"); add("install") }) })
                put("bump", buildJsonObject { put("type", "boolean") })
                put("install", buildJsonObject { put("type", "boolean") })
                put("wait_seconds", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 300) })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.ALWAYS, timeoutMs = 400_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        if (arg(arguments, "action") == "status" || arg(arguments, "action") == "install") "看 " + (arg(arguments, "repo") ?: "项目") + " 的构建，完成后安装到手机"
        else "发版 " + (arg(arguments, "repo") ?: "") + "：" + (arg(arguments, "message") ?: "") +
            (if (arg(arguments, "bump") == "false") "" else "（版本号加一）") + "，推送后等构建" + (if (arg(arguments, "install") == "false") "" else "，成功就弹安装")

    override fun execute(arguments: JsonObject): JsonObject {
        // 1.9.186：只是「装最新构建」时在后台做。安装包上百 MB，下载常超过远程连接的 110 秒，
        // 以前远程 AI 看到「手机没回应（可能没点允许）」，其实只是还在下载，过一会安装界面就弹了。
        if (arg(arguments, "action") == "install" && arguments["_bg"] == null) {
            val bgArgs = JsonObject(arguments + ("_bg" to kotlinx.serialization.json.JsonPrimitive(true)))
            Thread {
                try { execute(bgArgs) } catch (e: Throwable) {
                    try { term("安装失败：" + (e.message ?: "")) } catch (_: Throwable) { }
                }
            }.start()
            return buildJsonObject {
                put("state", "downloading")
                put("next", "已在后台下载最新构建，下完自动弹安装界面（大约 1~3 分钟）。不用重复调用。")
            }
        }
        val t = GitHub.token(context)
        val prefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val repo = GitHub.repo(t, arg(arguments, "repo") ?: DevMode.repo(prefs).ifEmpty { null })
        val onlyLook = arg(arguments, "action") == "status" || arg(arguments, "action") == "install"
        val wait = (arg(arguments, "wait_seconds")?.toIntOrNull() ?: if (onlyLook) 60 else 300).coerceIn(0, 300)
        val install = arg(arguments, "install") != "false"
        var version = ""
        var commit = ""
        // 1.9.90：action=install 和 status 一样只看最近一次构建、装上它。以前不认识 install，
        // 会偏偷又加一次版本号、推送、等整整一轮构建——连接早就超时了，用户也迟迟收不到安装
        val act = arg(arguments, "action")
        if (act != "status" && act != "install") {
            val root = GitHub.dir(context, repo)
            if (!root.isDirectory) throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区里没有 $repo 的副本，先 gh.pull")
            if (arg(arguments, "bump") != "false") {
                val f = Ship.gradleFile(root)
                val b = f?.let { Ship.bumpGradle(it.readText()) }
                if (f != null && b != null) { f.writeText(b.first); version = b.second; term("版本号加一 → " + version.ifEmpty { "（只加了 versionCode）" }) }
            }
            val msg = arg(arguments, "message").orEmpty().ifBlank { "Update from FDS" } + (if (version.isNotEmpty()) "（v$version）" else "")
            val pushed = GitHub.push(context, t, repo, msg)
            commit = (pushed["commit"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            term(if (commit.isNotEmpty()) "已推送 $commit，等构建…" else "没有新改动，看最近一次构建")
        }
        // 等这次推送触发的构建（没推送就看最近一次）
        val end = System.currentTimeMillis() + wait * 1000L
        var run: JsonObject? = null
        var looks = 0
        while (true) {
            val runs = (GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/repos/$repo/actions/runs?per_page=20")))["workflow_runs"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.filter { commit.isEmpty() || GitHub.str(it, "head_sha").startsWith(commit) } ?: emptyList()
            // 只看产出安装包的主构建；安全/组件测试工作流的运行不算
            run = runs.getOrNull(Ship.mainBuild(runs.map { GitHub.str(it, "name") }))
            val done = run != null && GitHub.str(run, "status") == "completed"
            if (done || System.currentTimeMillis() >= end) break
            looks++
            if (looks % 4 == 0) term((if (run == null) "尚未找到这次推送的构建，继续等待（约 " else "正在构建（已等待约 ") + looks * 15 + " 秒）")
            try { Thread.sleep(15_000) } catch (e: InterruptedException) { break }
        }
        if (run == null) return buildJsonObject {
            put("state", "no_run"); put("commit", commit); put("version", version)
            put("next", "尚未看到这次推送的构建：可能仓库没有自动构建（.github/workflows），或 GitHub 尚未排上。过一会儿用 action=status 再看。")
        }
        val id = GitHub.str(run, "id")
        if (GitHub.str(run, "status") != "completed") {
            term("构建尚未完成，先将控制权交还给 AI")
            return buildJsonObject {
                put("state", "running"); put("run_id", id); put("commit", commit); put("version", version)
                put("next", "构建还在跑：用 dev.ship action=status 再等一会儿（或者 task.later 过几分钟回来看）。")
            }
        }
        if (GitHub.str(run, "conclusion") != "success") {
            val round = Ship.rounds(context, repo) + 1
            Ship.setRounds(context, repo, round)
            term("构建失败（第 $round 轮），已将错误信息交给 AI")
            val jobs = (GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/repos/$repo/actions/runs/$id/jobs")))["jobs"] as? JsonArray) ?: JsonArray(emptyList())
            val failed = jobs.mapNotNull { it as? JsonObject }.filter { GitHub.str(it, "conclusion") == "failure" }
            return buildJsonObject {
                put("state", "failed"); put("round", round); put("run_id", id); put("commit", commit); put("version", version)
                put("jobs", buildJsonArray {
                    for (j in failed.take(2)) {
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
                put("next", Ship.advice(round))
            }
        }
        Ship.setRounds(context, repo, 0)
        term("构建通过 ✓")
        if (!install) return buildJsonObject {
            put("state", "success"); put("run_id", id); put("commit", commit); put("version", version)
            put("next", "构建成功。网页项目请用 device.open_url 打开查看。")
        }
        // 下载 APK：先看这次构建的产物，再看 Releases 里的 latest
        val apk: File? = try {
            val got = GhArtifactTool(context).execute(buildJsonObject { put("repo", repo); put("run_id", id) })
            val saved = (got["saved"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val f = File(CodeWorkspace.root(context), saved)
            if (saved.endsWith(".apk") && f.isFile) {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                val out = File(dir, repo.substringAfter('/') + ".apk")
                f.copyTo(out, overwrite = true)
                out
            } else null
        } catch (e: Exception) { null } ?: try { Starter.downloadApk(context, t, repo) } catch (e: Exception) { null }
        if (apk == null) return buildJsonObject {
            put("state", "success"); put("run_id", id); put("version", version); put("installed", false)
            put("next", "构建通过了，但没找到 APK（CI 可能没上传产物）。告诉用户去 GitHub 的 Actions 页下载。")
        }
        term("已下载 " + apk.name + "（" + apk.length() / 1024 + " KB），弹出安装界面")
        val asked = try { app.fds.Updater.install(context, apk) } catch (e: Exception) { false }
        // 1.9.116：以前只要发出请求就报「已弹出」；现在核对安装界面是不是真的到了前台
        var seen = false
        if (asked) for (k in 0 until 15) {
            try { Thread.sleep(200) } catch (e: InterruptedException) { break }
            val front = try { app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString().orEmpty() } catch (e: Exception) { "" }
            if (front.contains("installer", true) || front.contains("packageinstaller", true)) { seen = true; break }
        }
        val shown = asked
        if (asked && !seen) term("安装界面未在前台显示（FDS 位于后台时可能被系统拦截），已发送通知「点击此处安装」")
        return buildJsonObject {
            put("state", "success"); put("run_id", id); put("commit", commit); put("version", version)
            put("apk", apk.name); put("install_dialog", seen)
            if (asked && !seen) put("notice", "安装界面没有弹到前台（系统可能拦了后台弹窗）。已发一条通知「FDS 新版本已就绪，点击此处安装」：请用户下拉通知栏点它。")
            put("next", if (shown && !seen) "已请求系统安装，但未确认安装界面出现。请用户从通知栏点击「FDS 新版本已就绪」打开；不要说已经安装或正在安装。"
                else if (shown) "系统安装界面已弹出，等用户点击“安装”。安装完成后自己验收：能用 display.own 就先打开你自己的屏幕（不占用户的），再 device.open_app 打开新版，用 screen.capture 看界面对不对，把这次改的功能亲手点一遍。"
                else "要先允许 FDS 安装应用：系统设置页已打开，让用户打开开关后，再调 dev.ship action=status 安装。")
        }
    }
}
