package app.fds.webai

import android.content.Context
import app.fds.webai.config.WebSiteConfig
import java.io.File

/**
 * 一个网站的适配器 = 它的配方（WebSiteConfig）。
 * 配方来自两处：App 自带的 assets 里 webai 文件夹下的 json 文件，以及用户目录 files 里 webai 文件夹下的 json 文件（同名 id 覆盖自带的，
 * 以后用来联网更新：网站改版只换配方，不用重装）。
 */
class WebAiAdapter(val config: WebSiteConfig)

object WebAiAdapters {
    fun load(context: Context): List<WebAiAdapter> {
        val app = context.applicationContext
        val byId = LinkedHashMap<String, WebSiteConfig>()
        try {
            for (name in app.assets.list("webai") ?: emptyArray()) {
                if (!name.endsWith(".json")) continue
                val text = app.assets.open("webai/$name").bufferedReader().use { it.readText() }
                WebSiteConfig.fromJson(text)?.let { byId[it.id] = it }
            }
        } catch (e: Exception) {
        }
        try {
            val dir = File(app.filesDir, "webai")
            for (f in dir.listFiles { x -> x.isFile && x.name.endsWith(".json") } ?: emptyArray()) {
                WebSiteConfig.fromJson(f.readText())?.let { byId[it.id] = it }
            }
        } catch (e: Exception) {
        }
        return byId.values.map { WebAiAdapter(it) }
    }
}
