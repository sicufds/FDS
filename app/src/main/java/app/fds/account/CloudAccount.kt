package app.fds.account

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * FDS 账号（恢复码账号）：不要手机号、邮箱、密码。注册时服务器给一个 20 位恢复码，它就是登录凭证。
 * 恢复码加密存在这台手机上（KeyVault），服务器只存它的哈希。
 * 服务器地址是一个列表：按顺序试，记住最后能用的；只在连不上/超时/5xx 时换下一个。
 */
object CloudAccount {
    /** 以后买了域名，把它加在最前面。 */
    val BASES = listOf("https://fds-backend.anan2007102199.workers.dev")
    const val SLOT = "fds_account"
    private const val KEY_BASE = "acct_base"
    private const val KEY_ID = "acct_id"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    class Reply(val status: Int, val body: String) {
        val json: JSONObject? get() = try { JSONObject(body) } catch (e: Exception) { null }
        /** 连上了服务器（哪怕是 4xx）。 */
        val reached: Boolean get() = status in 200..499
    }

    /** 纯逻辑：只留恢复码里的字符，不分大小写，空格短横都忽略。 */
    fun normalize(code: String): String = code.uppercase().filter { it in ALPHABET }

    fun valid(code: String): Boolean = normalize(code).length == 20

    /** 纯逻辑：排成 XXXX-XXXX-XXXX-XXXX-XXXX。 */
    fun pretty(code: String): String = normalize(code).chunked(4).joinToString("-")

    /** 纯逻辑：试地址的顺序（上次能用的排最前）。 */
    fun order(bases: List<String>, preferred: String?): List<String> =
        if (preferred != null && preferred in bases) listOf(preferred) + bases.filter { it != preferred } else bases

    /** 纯逻辑：服务器返回的错误用人话说。 */
    fun explain(r: Reply?): String {
        if (r == null || r.status == 0) return "连不上账号服务：可能是网络问题，或者服务还没上线。稍后再试。"
        val code = r.json?.optString("error") ?: ""
        return when {
            r.status == 429 || code == "rate_limited" -> "这个网络一小时内注册太多次了，过一会儿再试。"
            code == "not_human" -> "人机验证没通过，再试一次。"
            r.status == 401 -> "恢复码不对，或这个账号已经注销了。"
            r.status == 404 && code == "verify_not_configured" -> "账号服务的人机验证还没配好。"
            r.status >= 500 -> "账号服务出了点问题（" + r.status + "），稍后再试。"
            else -> "没成功（" + r.status + (if (code.isNotEmpty()) " " + code else "") + "）。"
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    /** 一次请求：按顺序试地址。要在后台线程调用。 */
    fun call(c: Context, method: String, path: String, body: String? = null, auth: String? = null): Reply {
        var last = Reply(0, "")
        for (base in order(BASES, prefs(c).getString(KEY_BASE, null))) {
            val r = try {
                val conn = URL(base + path).openConnection() as HttpURLConnection
                conn.requestMethod = method
                conn.connectTimeout = 6000
                conn.readTimeout = 10000
                conn.setRequestProperty("accept", "application/json")
                if (auth != null) conn.setRequestProperty("authorization", "Bearer " + normalize(auth))
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("content-type", "application/json")
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val st = conn.responseCode
                val text = (if (st >= 400) conn.errorStream else conn.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8).take(20000) } ?: ""
                Reply(st, text)
            } catch (e: Exception) {
                Reply(0, "")
            }
            if (r.reached) {
                prefs(c).edit().putString(KEY_BASE, base).apply()
                return r
            }
            last = r
        }
        return last
    }

    /** 现在用的服务器地址（没连过就是列表第一个）。 */
    fun base(c: Context): String = order(BASES, prefs(c).getString(KEY_BASE, null)).first()

    fun savedCode(c: Context): String? = try { app.fds.core.ai.KeyVault(c).load(SLOT) } catch (e: Throwable) { null }
    fun userId(c: Context): String = prefs(c).getString(KEY_ID, "") ?: ""
    fun loggedIn(c: Context): Boolean = savedCode(c) != null

    fun remember(c: Context, code: String, id: String) {
        app.fds.core.ai.KeyVault(c).save(pretty(code), SLOT)
        prefs(c).edit().putString(KEY_ID, id).apply()
    }

    fun forget(c: Context) {
        try { app.fds.core.ai.KeyVault(c).clear(SLOT) } catch (e: Throwable) { }
        prefs(c).edit().remove(KEY_ID).apply()
    }

    /** 服务在不在、注册要不要人机验证。null = 连不上。 */
    fun health(c: Context): JSONObject? = call(c, "GET", "/v1/health").let { if (it.status == 200) it.json else null }

    /** 不需要人机验证时直接注册。成功返回恢复码（已存好）。 */
    fun registerDirect(c: Context): Pair<String?, String> = handleRegister(c, call(c, "POST", "/v1/register", "{}"))

    /** 人机验证页把注册结果交回来时用。 */
    fun handleRegister(c: Context, r: Reply): Pair<String?, String> {
        val j = r.json
        val code = j?.optString("recovery_code") ?: ""
        val id = j?.optString("user_id") ?: ""
        if (r.status == 201 && valid(code) && id.isNotEmpty()) {
            remember(c, code, id)
            return pretty(code) to "注册好了"
        }
        return null to explain(r)
    }

    /** 用恢复码登录：先问服务器这个码对不对。 */
    fun login(c: Context, code: String): String? {
        if (!valid(code)) return "恢复码应该是 20 个字母和数字（不分大小写，短横可有可无）。"
        val r = call(c, "GET", "/v1/me", auth = code)
        val id = r.json?.optString("user_id") ?: ""
        if (r.status == 200 && id.isNotEmpty()) { remember(c, code, id); return null }
        return explain(r)
    }

    /** 注销：服务器上删掉这个账号的一切，再忘掉本机的恢复码。 */
    fun deleteAccount(c: Context): String? {
        val code = savedCode(c) ?: return "还没登录。"
        val r = call(c, "DELETE", "/v1/me", auth = code)
        if (r.status == 200 || r.status == 401) { forget(c); return null }
        return explain(r)
    }
}
