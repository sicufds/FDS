package app.fds

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * 1.9.193：每个智能体一个自己的工作区。
 *
 * - 工作区是用户在手机存储里划给它的文件夹（默认 FDS工作区/<名字>），用文件管理器就能看、能拷走。
 * - 智能体只在自己的工作区里读写；工作区外的文件先复制进来，原件不动。
 * - 空间由用户批，FDS 不设上限；工作区里的文件是智能体的草稿，不再逐个备份。
 * - 还没划工作区的智能体继续用应用里的老工作区 code_ws（保持兼容，经中转的外部 AI 也在这里）。
 *
 * 哪个智能体在用：发起调用的线程上记一个 id，协调器把它带到执行工具的线程上。
 */
object Workspaces {
    const val MAIN = "main"
    const val REMOTE = "remote"
    const val TOP = "FDS工作区"
    private const val KEY = "ws_dirs"

    private val agent = ThreadLocal<String?>()

    /** 1.9.196：对话页里当前打开的智能体（角色）。默认角色沿用 main，老数据不搬。 */
    @Volatile var activeAgent: String = MAIN
    fun agentOfCharacter(charId: String): String = if (charId == Characters.DEFAULT_ID) MAIN else charId

    fun currentId(): String = agent.get() ?: if (RemoteCaller.active) REMOTE else activeAgent

    fun <T> withAgent(id: String?, block: () -> T): T {
        val old = agent.get()
        agent.set(id)
        try { return block() } finally { if (old == null) agent.remove() else agent.set(old) }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    private fun map(ctx: Context): JSONObject = try { JSONObject(prefs(ctx).getString(KEY, "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    fun legacy(ctx: Context): File = File(ctx.applicationContext.filesDir, "code_ws").also { it.mkdirs() }

    /** 这个智能体的工作区；没划过就是老工作区。 */
    fun rootFor(ctx: Context, id: String): File {
        val p = map(ctx).optString(id, "")
        if (p.isNotEmpty()) {
            val f = File(p)
            if (f.isDirectory || f.mkdirs()) return f
        }
        return legacy(ctx)
    }

    fun root(ctx: Context): File = rootFor(ctx, currentId())

    fun assigned(ctx: Context, id: String): String? = map(ctx).optString(id, "").ifEmpty { null }

    fun all(ctx: Context): Map<String, String> = map(ctx).let { m -> m.keys().asSequence().associateWith { m.optString(it) } }

    /** 划给智能体的工作区在手机存储里（不是应用私有目录）。 */
    fun isExternal(ctx: Context, f: File): Boolean = try {
        !f.canonicalPath.startsWith(ctx.applicationContext.filesDir.canonicalPath)
    } catch (e: Exception) { false }

    fun currentIsExternal(ctx: Context): Boolean = isExternal(ctx, root(ctx))

    fun assign(ctx: Context, id: String, dir: File) {
        val m = map(ctx)
        m.put(id, dir.absolutePath)
        prefs(ctx).edit().putString(KEY, m.toString()).apply()
    }

    fun release(ctx: Context, id: String) {
        val m = map(ctx)
        m.remove(id)
        prefs(ctx).edit().putString(KEY, m.toString()).apply()
    }

    /** 文件夹名：只留字母数字中文和 - _，最多 40 字。 */
    fun safeName(name: String): String =
        name.trim().replace(Regex("[^\\w一-龥-]"), "_").trim('_').take(40).ifEmpty { "智能体" }

    fun bytes(f: File): Long = try { f.walkTopDown().filter { it.isFile }.sumOf { it.length() } } catch (e: Exception) { 0L }
}
