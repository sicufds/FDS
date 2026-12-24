package app.fds.local

import android.content.Context
import android.util.Base64
import java.nio.ByteBuffer

internal class StyleProfile(context: Context, agent: String, model: String) {
    private val prefs = context.getSharedPreferences("local_styles_v1", Context.MODE_PRIVATE)
    private val key = "${agent.length}:$agent:$model"
    val count get() = prefs.getInt("n$key", 0)
    val enabled get() = prefs.getBoolean("on$key", false)
    fun enable(on: Boolean) { prefs.edit().putBoolean("on$key", on).apply() }
    fun reset() { prefs.edit().remove("w$key").remove("n$key").remove("on$key").apply() }
    private fun weights(): FloatArray {
        val saved = prefs.getString("w$key", null) ?: return FloatArray(2048)
        val bytes = Base64.decode(saved, Base64.NO_WRAP)
        check(bytes.size == 8192)
        return FloatArray(2048).also { ByteBuffer.wrap(bytes).asFloatBuffer().get(it) }
    }
    fun train(llm: LocalLlm, question: String, choice: Int) {
        val w = llm.train(StyleFeatures.vector(question), weights(), choice)
        val bytes = ByteArray(8192)
        ByteBuffer.wrap(bytes).asFloatBuffer().put(w)
        check(prefs.edit().putString("w$key", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .putInt("n$key", count + 1).putBoolean("on$key", true).commit()) { "偏好保存失败" }
    }
    fun preview(question: String) = runCatching { StyleFeatures.predict(question, weights()) }.getOrNull()
    fun hint(task: String): String {
        if (!enabled) return ""
        val style = preview(task) ?: return ""
        return "\n仅当用户未指定回答形式时，优先使用「$style」。不改变工具权限或执行规则。"
    }
}