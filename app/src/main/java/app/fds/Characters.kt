package app.fds

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import org.json.JSONArray

/**
 * 角色：每个角色有自己的“事实记忆”和对话记录，铁律（用户亲手写的规则）所有角色共用。
 * 露米（lumi）沿用老文件名，所以老用户的数据不用搬。小G 只是换皮肤，和露米是同一个角色。
 */
internal object AgentModel {
    fun local(p: String?) = p?.startsWith("local:") == true
    fun fileName(p: String?) = p?.takeIf { local(it) }?.removePrefix("local:")
        ?.takeIf { it.matches(Regex("[A-Za-z0-9._-]+[.]gguf", RegexOption.IGNORE_CASE)) }
    /** 这个智能体现在能不能开始任务，判断顺序和 [AgentRunner] 一致：先看它自己绑定的，没有绑定或绑定的不可用再看默认的 [common]。 */
    fun ready(c: Context, agent: String, common: Boolean): Boolean {
        val core = (c.applicationContext as FdsApp).core; val p = try { Characters.providerOf(c, agent) } catch (_: Exception) { null }
        return if (local(p)) fileName(p)?.let { n -> core.localModelsDir()?.let { java.io.File(it, n).isFile } } == true && app.fds.local.LocalLlm.installed(c)
        else if (p == "web" || p?.startsWith("web:") == true) true
        else common || p != null && core.keyVault.hasKey(app.fds.core.ai.Providers.slot(p))
    }
}

object Characters {
    const val DEFAULT_ID = "lumi"
    private val ID_OK = Regex("^[a-z0-9]{1,16}$")

    fun safeId(id: String?): String = if (id != null && ID_OK.matches(id)) id else DEFAULT_ID

    fun activeId(prefs: SharedPreferences): String = safeId(prefs.getString("char_active", DEFAULT_ID))

    fun factsFile(dir: File, id: String): File {
        val s = safeId(id)
        return File(dir, if (s == DEFAULT_ID) "memory.json" else "memory_$s.json")
    }

    fun chatFile(dir: File, id: String): File {
        val s = safeId(id)
        return File(dir, if (s == DEFAULT_ID) "conversation.json" else "conversation_$s.json")
    }

    /** 所有角色共用的铁律文件。 */
    fun rulesFile(dir: File): File = File(dir, "memory_rules.json")

    /** 把记忆和对话切到这个角色。 */
    fun switchTo(dir: File, memory: MemoryStore, conversation: ConversationStore, id: String, episodes: EpisodeStore? = null) {
        memory.useFactsFile(factsFile(dir, id))
        conversation.useFile(chatFile(dir, id))
        try { (episodes ?: return).useFile(EpisodeStore.file(dir, id)) } catch (e: Exception) { }
    }

    // 1.9.197：不限制数量（界面上提示「开得越多越费 token」）
    const val MAX_CHARACTERS = 9999

    /** 角色编号列表：露米永远排第一，不能删。 */
    fun ids(prefs: SharedPreferences): List<String> {
        val out = arrayListOf(DEFAULT_ID)
        try {
            val arr = JSONArray(prefs.getString("char_ids", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val id = safeId(arr.optString(i))
                if (id != DEFAULT_ID && id !in out) out.add(id)
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun saveIds(prefs: SharedPreferences, ids: List<String>) {
        val arr = JSONArray()
        for (id in ids) if (id != DEFAULT_ID) arr.put(id)
        prefs.edit().putString("char_ids", arr.toString()).apply()
    }

    /** 每个角色一份人设（名字、称呼、说话方式）。露米沿用老的 fds_persona。 */
    fun personaPrefs(context: Context, id: String): SharedPreferences {
        val s = safeId(id)
        return context.applicationContext.getSharedPreferences(if (s == DEFAULT_ID) "fds_persona" else "fds_persona_$s", Context.MODE_PRIVATE)
    }

    /** 1.9.196：这个智能体用哪家 AI（空 = 跟随「模型」页的主力）。 */
    fun providerOf(context: Context, id: String): String? =
        personaPrefs(context, id).getString("ai_provider", "")?.trim()?.ifEmpty { null }

    fun setProvider(context: Context, id: String, provider: String?) {
        personaPrefs(context, id).edit().putString("ai_provider", provider ?: "").apply()
    }

    fun nameOf(context: Context, id: String): String = if (app.fds.plugin.Plugins.isRole(id)) "插件「" + app.fds.plugin.Plugins.titleOf(context, id) + "」" else
        (personaPrefs(context, id).getString("name", PersonaStore.DEFAULT_NAME) ?: PersonaStore.DEFAULT_NAME)
            .trim().ifBlank { PersonaStore.DEFAULT_NAME }

    /** 新建角色，返回编号；数量到上限返回 null。inherit=true 时带一份露米的记忆过去。 */
    fun create(context: Context, prefs: SharedPreferences, name: String, inherit: Boolean): String? {
        val list = ids(prefs)
        if (list.size >= MAX_CHARACTERS) return null
        val dir = context.applicationContext.filesDir
        // A role is a security identity, not a display name or timestamp.
        val id = generateSequence { "c" + java.util.UUID.randomUUID().toString().replace("-", "").take(15) }
            .first { it !in list && !Principals.has(context, Principals.localId(it)) }
        personaPrefs(context, id).edit().putString("name", name.trim().take(30).ifBlank { "新角色" }).apply()
        if (inherit) {
            val src = factsFile(dir, DEFAULT_ID)
            if (src.isFile) try { src.copyTo(factsFile(dir, id), overwrite = true) } catch (e: Exception) { }
        }
        saveIds(prefs, list + id)
        return id
    }

    /** 删除角色和它的记忆、聊天记录。露米和当前正在用的角色不能删。 */
    fun delete(context: Context, prefs: SharedPreferences, id: String): Boolean {
        val s = safeId(id)
        if (s == DEFAULT_ID || s == activeId(prefs)) return false
        val dir = context.applicationContext.filesDir
        factsFile(dir, s).delete()
        val chat = chatFile(dir, s)
        for (f in listOf(chat, File(dir, chat.nameWithoutExtension + "-view.json"), EpisodeStore.file(dir, s))) { f.delete(); File(f.path + ".bak").delete() }
        personaPrefs(context, s).edit().clear().apply()
        try { context.applicationContext.deleteSharedPreferences("fds_persona_$s") } catch (e: Exception) { }
        Principals.remove(context, Principals.localId(s))
        saveIds(prefs, ids(prefs) - s)
        try { SocialDuties.drop(context, s) } catch (_: Exception) { }
        try { Groups.drop(context, s) } catch (e: Exception) { }
        return true
    }

    /** 切换角色。任务进行中不让切，免得记忆写到错的人身上。返回 false 表示没切。 */
    fun switch(app: FdsApp, id: String): Boolean {
        if (app.runner.taskBusy) return false
        val prefs = app.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val s = if (safeId(id) in ids(prefs)) safeId(id) else DEFAULT_ID
        prefs.edit().putString("char_active", s).apply()
        Workspaces.activeAgent = Workspaces.agentOfCharacter(s)
        switchTo(app.filesDir, app.core.memory, app.conversation, s, app.core.episodes)
        app.core.persona.useCharacter(app, s)
        GptChan.sync(prefs)
        return true
    }
}
