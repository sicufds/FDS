package app.fds.webai

import android.content.Context
import app.fds.Updater
import app.fds.webai.config.WebSiteConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Downloads newer site recipes from the public release repo (webai/index.json and webai/<id>.json), so a website
 * redesign is fixed by changing a file, not by reinstalling the app. Safety rules:
 * only sites the app already ships can be updated (no new sites appear from the network); the address must stay on the
 * same domain; no script (quirkJs) is accepted from the network; only https; small files only.
 */
object RecipeUpdater {
    private const val MAX_BYTES = 64 * 1024

    /** Same registrable-looking domain: the last two labels match (qianwen.com vs www.qianwen.com). */
    fun sameDomain(a: String, b: String): Boolean {
        fun tail(u: String): String? {
            val host = try { URL(u).host.lowercase() } catch (e: Exception) { return null }
            val p = host.split('.')
            return if (p.size >= 2) p.takeLast(2).joinToString(".") else host
        }
        val x = tail(a)
        return x != null && x == tail(b)
    }

    /** The checked, script-free recipe to store, or null if it must be refused. */
    fun accept(text: String, expectedId: String, known: WebSiteConfig?): WebSiteConfig? {
        if (known == null) return null
        val c = WebSiteConfig.fromJson(text) ?: return null
        if (c.id != expectedId) return null
        if (!sameDomain(c.url, known.url)) return null
        if (c.newChatUrl.isNotEmpty() && !sameDomain(c.newChatUrl, known.url)) return null
        return c.copy(quirkJs = "")
    }

    fun toJson(c: WebSiteConfig): String = buildJsonObject {
        put("id", c.id); put("name", c.name); put("url", c.url); put("newChatUrl", c.newChatUrl)
        put("input", c.input); put("send", c.send); put("reply", c.reply); put("generating", c.generating)
        put("login", c.login); put("human", c.human); put("stableSeconds", c.stableSeconds)
    }.toString()

    private fun fetch(c: Context, path: String): String? {
        val raw = "https://raw.githubusercontent.com/" + Updater.repo(c) + "/HEAD/webai/" + path
        for (u in Updater.candidates(c, raw)) {
            try {
                val conn = URL(u).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 8_000; conn.readTimeout = 10_000
                    conn.setRequestProperty("User-Agent", "FDS-Android")
                    if (conn.responseCode != 200) continue
                    val out = java.io.ByteArrayOutputStream()
                    conn.inputStream.use { ins ->
                        val buf = ByteArray(4096)
                        while (out.size() <= MAX_BYTES) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    if (out.size() > MAX_BYTES) continue
                    return out.toString("UTF-8")
                } finally { conn.disconnect() }
            } catch (e: Exception) {
                // try the next line
            }
        }
        return null
    }

    /** Returns a one-paragraph result for the screen. Run off the main thread. */
    fun update(c: Context): String {
        val app = c.applicationContext
        val indexText = fetch(app, "index.json") ?: return "无法连接配方服务器（国内网络可能无法连接 GitHub，已试过镜像）。请稍后重试。"
        val ids = try {
            val el = Json.parseToJsonElement(indexText)
            val arr = (el as? JsonArray) ?: ((el as? JsonObject)?.get("sites") as? JsonArray)
            arr?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        } catch (e: Exception) { emptyList() }
        if (ids.isEmpty()) return "服务器上暂无可用的配方。"
        val known = WebAiAdapters.load(app).associate { it.config.id to it.config }
        val dir = File(app.filesDir, "webai")
        dir.mkdirs()
        var updated = 0
        var same = 0
        var refused = 0
        for (id in ids.distinct().take(30)) {
            if (!Regex("^[a-z0-9_]{1,24}$").matches(id)) continue
            val text = fetch(app, "$id.json") ?: continue
            val cfg = accept(text, id, known[id])
            if (cfg == null) { refused++; continue }
            val json = toJson(cfg)
            val f = File(dir, "$id.json")
            if (f.exists() && f.readText() == json) { same++; continue }
            f.writeText(json)
            updated++
        }
        WebAiManager.reloadSites()
        return "配方检查完成：更新 $updated 个，已是最新 $same 个" + (if (refused > 0) "，拒绝 $refused 个（不在自带名单或网址变了域名）" else "") + "。"
    }
}
