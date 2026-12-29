package app.fds

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/** 往资料库里放文件。在后台一份一份读，能停；结果记在那个智能体名下，切到别的智能体不会串。 */
internal object KbImport {
    class State(val running: Boolean, val done: Int, val total: Int, val text: String, internal val stop: java.util.concurrent.atomic.AtomicBoolean)

    private val states = mutableStateMapOf<String, State>()
    private val worker by lazy { Executors.newSingleThreadExecutor() }
    /** 资料有变化就加一，列表据此重读。 */
    val version = mutableIntStateOf(0)

    fun of(agent: String): State? = states[agent]
    fun stop(agent: String) { states[agent]?.stop?.set(true) }

    fun start(c: Context, agent: String, uris: List<Uri>) {
        if (uris.isEmpty() || states[agent]?.running == true) return
        val app = c.applicationContext; val stop = java.util.concurrent.atomic.AtomicBoolean()
        states[agent] = State(true, 0, uris.size, "", stop)
        worker.execute {
            val got = ArrayList<Knowledge.Added>()
            try {
                for (u in uris) { got.add(Knowledge.add(app, agent, u, nameOf(app, u)) { stop.get() }); states[agent] = State(true, got.size, uris.size, "", stop); version.intValue++ }
            } catch (_: CancellationException) { }
            states[agent] = State(false, got.size, uris.size, words(got, uris.size), stop); version.intValue++
        }
    }

    private fun nameOf(c: Context, u: Uri): String = try {
        c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Throwable) { null } ?: "资料.txt"

    /** 分别说清放进了几份、改了名的、本来就有的、没放进的。 */
    internal fun words(got: List<Knowledge.Added>, total: Int): String {
        fun of(g: Knowledge.Got) = got.filter { it.got == g }
        val fresh = of(Knowledge.Got.NEW).size + of(Knowledge.Got.RENAMED).size
        return listOfNotNull(
            if (fresh > 0) "已添加 $fresh 份" else null,
            of(Knowledge.Got.RENAMED).takeIf { it.isNotEmpty() }?.let { l -> "其中 " + l.size + " 份与其他资料同名，已另存为：" + l.joinToString("、") { it.name } },
            of(Knowledge.Got.SAME).takeIf { it.isNotEmpty() }?.let { l -> l.size.toString() + " 份内容与已有资料相同，未重复添加" },
            of(Knowledge.Got.FAILED).takeIf { it.isNotEmpty() }?.let { l -> "添加失败 " + l.size + " 份：\n" + l.joinToString("\n") { it.name + "：" + it.why } },
            if (got.size < total) "已停止，剩余 " + (total - got.size) + " 份未添加" else null
        ).joinToString("\n")
    }
}
