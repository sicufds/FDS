package app.fds.webai

import android.content.ComponentCallbacks2
import android.content.Context

/** 管理所有网站的会话。每个网站一个会话，同一时间只让一个在忙。 */
object WebAiManager {
    private val sessions = HashMap<String, WebAiSession>()
    @Volatile private var adapters: List<WebAiAdapter>? = null

    @Synchronized
    fun sites(context: Context): List<WebAiAdapter> {
        val cached = adapters
        if (cached != null) return cached
        val loaded = WebAiAdapters.load(context)
        adapters = loaded
        return loaded
    }

    /** 配方更新后调用，下次使用时重新读取。 */
    @Synchronized
    fun reloadSites() {
        adapters = null
    }

    @Synchronized
    fun session(context: Context, id: String): WebAiSession? {
        val adapter = sites(context).firstOrNull { it.config.id == id } ?: return sessions[id]
        // 配方更新过：旧的那个拿着旧规则，空下来就换掉
        sessions[id]?.let { old -> if (old.config == adapter.config || old.asking) return old; sessions.remove(id); try { old.release() } catch (_: Exception) { } }
        val s = WebAiSession(context.applicationContext, adapter.config)
        sessions[id] = s
        return s
    }

    /**
     * 内存吃紧时：先把窗口收起来，更紧就把网页整个释放掉（登录状态在 Cookie 里，不会丢，
     * 下次提问时会自动重建网页）。
     */
    @Synchronized
    fun onTrimMemory(level: Int) {
        for (s in sessions.values) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) s.release()
            else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) s.show(false)
        }
    }
}
