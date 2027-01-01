package app.fds.tools.shizuku

import android.content.Context
import app.fds.launcher.BuiltInShell
import app.fds.update.confirmationGate
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

/**
 * The only door to Shizuku. It runs a fixed, small set of commands built by FDS code
 * (see ShizukuTools); the AI never supplies a command line.
 */
object ShizukuShell {
    const val PACKAGE = "moe.shizuku.privileged.api"
    const val REQUEST_CODE = 1001

    fun installed(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun running(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Throwable) {
        false
    }

    private fun granted(): Boolean = try {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    fun state(context: Context): ShizukuState = when {
        !running() -> if (installed(context)) ShizukuState.NOT_RUNNING else ShizukuState.NOT_INSTALLED
        !granted() -> ShizukuState.NO_PERMISSION
        else -> ShizukuState.READY
    }

    /** Set from the user's choice on the advanced-permission page: the phone is rooted and the user allowed FDS to use it. */
    @Volatile
    var rootEnabled = false

    private fun shizukuReady(): Boolean = running() && granted()

    /** True when commands can be run right now (FDS 自带的服务、Shizuku，或用户允许的 root). */
    fun ready(): Boolean = BuiltInShell.ready() || shizukuReady() || rootEnabled

    /**
     * Asks for root once (the root manager app, e.g. Magisk or KernelSU, shows its own allow box).
     * Returns whether it worked and a short message. Waits up to 30 seconds; call from a background thread.
     */
    fun testRoot(): Pair<Boolean, String> {
        return try {
            val process = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val result = java.util.concurrent.CompletableFuture<String>()
            Thread { result.complete(process.inputStream.bufferedReader().readText()) }.start()
            val out = try {
                result.get(30, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: Exception) {
                process.destroy()
                return false to "等待超时：没有在 30 秒内点击“允许”"
            }
            if (process.waitFor() == 0 && "uid=0" in out) true to "Root 可用 ✓" else false to "未取得 Root 权限（被拒绝，或手机未 root）"
        } catch (e: Exception) {
            false to "本机没有 Root（未找到 su）"
        }
    }

    private fun runRoot(command: String): Pair<Int, String> {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        return process.waitFor() to out.trim().take(6000)
    }

    /** Shows Shizuku's own permission box ("allow FDS?"). */
    fun requestPermission() {
        try {
            if (running() && !Shizuku.isPreV11()) Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Throwable) {
            // state() will keep saying "no permission"
        }
    }

    /** Runs one shell command with Shizuku's privileges. Returns exit code and the output (shortened). */
    fun run(command: String): Pair<Int, String> =
        confirmationGate.input(-1 to "正在进行本人确认，已暂停自动操作") { runAdmitted(command) }

    // Typed read-only diagnostic used only by the existing foreground/account path.
    // If Shizuku goes away, fail closed. Never surprise the user with a Root fallback.
    internal fun authorizedShizuku(): Boolean = BuiltInShell.ready() || shizukuReady()

    internal fun readResumedActivities(): String? = confirmationGate.input<String?>(null) {
        if (!authorizedShizuku()) null else try {
            val (code, out) = (if (BuiltInShell.ready()) BuiltInShell::run2 else ::runShizuku)("dumpsys activity activities | grep -E '^[[:space:]]*(topResumedActivity[[:space:]]*=|mResumedActivity[[:space:]]*:)'")
            out.takeIf { code == 0 && authorizedShizuku() && it.length < 6000 }
        } catch (_: Exception) { null }
    }

    /** 见 [app.fds.launcher.ShellGuard.SHARE]。返回做成了没有。 */
    internal fun share(pkg: String, on: Boolean): Boolean = try {
        val command = "appops set $pkg PROJECT_MEDIA " + if (on) "allow" else "default"; check(app.fds.launcher.ShellGuard.SHARE.matches(command))
        (if (BuiltInShell.ready()) BuiltInShell.run(command, 5_000) else if (shizukuReady()) runShizuku(command) else if (rootEnabled) runRoot(command) else -1 to "").first == 0
    } catch (_: Exception) { false }

    /** 见 [app.fds.launcher.LiftFingers]。只有这一种命令，内容由 FDS 自己写。 */
    internal fun lift(command: String): String { check(Regex("app_process -Djava\\.class\\.path=[\\w/=.~+-]+ /system/bin app\\.fds\\.launcher\\.LiftFingers( [0-9](,[0-9])*)+").matches(command)); return (if (BuiltInShell.ready()) BuiltInShell.run(command, 5_000) else if (shizukuReady()) runShizuku(command) else if (rootEnabled) runRoot(command) else -1 to "no shell").second.trim() }

    private fun runAdmitted(command: String): Pair<Int, String> {
        app.fds.launcher.ShellGuard.refuse(command)?.let { return 126 to it }
        // 先用自带的。它断开时不能换一条路再做一遍：刚才那一步可能已经执行了
        if (BuiltInShell.ready()) return BuiltInShell.run(command).let { (code, out) -> code to out.trim().take(6000) }
        if (!shizukuReady() && rootEnabled) return runRoot(command)
        return runShizuku(command)
    }

    private fun runShizuku(command: String): Pair<Int, String> {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        method.isAccessible = true
        val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        val code = process.waitFor()
        return code to (out + err).trim().take(6000)
    }
}
