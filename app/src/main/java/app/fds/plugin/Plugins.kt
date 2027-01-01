package app.fds.plugin

import android.content.Context
import app.fds.CageAccess
import app.fds.Principals
import app.fds.modules.ModuleHost
import app.fds.modules.ModuleKeyPolicy
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 手机里的插件，每个一个文件夹：meta.json 和 main.js，别人做的另外留着原来的安装包。
 * 每个插件是一个单独的身份（local:plugin:<编号>），有自己的信任级别、名单和禁令，不借用任何智能体的权限。
 */
internal object Plugins {
    /** 身份编号的前缀。智能体的编号里没有冒号，不会撞上。 */
    const val ROLE = "plugin:"
    const val MAX = 50

    /** mine：在这台手机上写的，可以改；否则是导入的，只能看。author：作者钥匙的指纹。ai：手机里的智能体写的，用户同意过才留下来。 */
    data class Plugin(val manifest: PluginManifest, val mine: Boolean, val author: String, val ai: Boolean = false) {
        val id: String get() = manifest.id
        val role: String get() = ROLE + manifest.id
        val subject: String get() = Principals.localId(role)
    }

    private val NAME = Regex("fds\\.local\\.k[0-9a-f]{32}\\.[a-z][a-z0-9-]{0,19}")
    private fun root(c: Context) = File(c.applicationContext.filesDir, "plugins")
    private fun dir(c: Context, id: String): File { require(NAME.matches(id)); return File(root(c), id) }
    /** 增删改一次加一，页面据此刷新。 */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun isRole(role: String) = role.startsWith(ROLE)
    /** 现存的插件才算数：删掉之后，它的身份立即失效。 */
    fun knows(c: Context, role: String): Boolean = isRole(role) && role.removePrefix(ROLE).let { NAME.matches(it) && File(dir(c, it), "meta.json").isFile }
    fun roles(c: Context): List<String> = all(c).map { it.role }
    fun titleOf(c: Context, role: String): String = get(c, role.removePrefix(ROLE))?.manifest?.title ?: "已删除的插件"

    @Synchronized fun all(c: Context): List<Plugin> = root(c).listFiles().orEmpty().filter { NAME.matches(it.name) }
        .mapNotNull { f -> read(f)?.let { it to File(f, "meta.json").lastModified() } }.sortedByDescending { it.second }.map { it.first }
    @Synchronized fun get(c: Context, id: String): Plugin? = if (NAME.matches(id)) read(dir(c, id)) else null
    /** 插件自己存的东西。 */
    fun data(c: Context, id: String) = File(dir(c, id), "store.json")
    fun store(c: Context, id: String) = PluginStore(data(c, id))
    @Synchronized fun code(c: Context, id: String): String = File(dir(c, id), "main.js").readText()

    private fun read(d: File): Plugin? = try {
        val o = JSONObject(File(d, "meta.json").readText())
        fun list(k: String) = o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } }
        Plugin(PluginManifest(o.getString("id"), o.getString("title"), o.getString("summary"), o.getInt("version"),
            list("permissions").mapNotNull(PluginPermission::of).toSet(), list("sites").toSet()), o.getBoolean("mine"), o.getString("author"), o.optBoolean("ai")).takeIf { it.id == d.name }
    } catch (_: Exception) { null }

    private fun write(c: Context, p: Plugin, code: String?) {
        val d = dir(c, p.id); d.mkdirs()
        fun put(name: String, text: String) { val t = File(d, "$name.new"); t.writeText(text); check(t.renameTo(File(d, name))) { "未保存，存储空间可能不够" } }
        if (code != null) put("main.js", code)
        val m = p.manifest
        put("meta.json", JSONObject().put("id", m.id).put("title", m.title).put("summary", m.summary).put("version", m.version)
            .put("permissions", JSONArray(m.permissions.map { it.key })).put("sites", JSONArray(m.sites.sorted())).put("mine", p.mine).put("author", p.author).put("ai", p.ai).toString())
        changes.value++
    }

    /** 新插件从 Z 级开始：什么都能申请，每一步都要用户同意。 */
    private fun fresh(c: Context, subject: String) { check(CageAccess.startPlugin(c, subject)) { "权限记录无法读取，未保存" }; Principals.put(c, subject, Principals.Policy(level = Principals.Level.ASK)) }

    @Synchronized fun create(c: Context, title: String): Plugin {
        require(all(c).size < MAX) { "最多 $MAX 个插件，先删除不用的" }
        val key = ModuleHost.author(); var id: String
        do { id = ModuleKeyPolicy.phoneId(key, "p" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)) } while (dir(c, id).exists())
        val p = Plugin(PluginManifest(id, title.trim().take(48), "", 0, emptySet(), emptySet()), true, key.fingerprint)
        write(c, p, ""); fresh(c, p.subject); return p
    }

    /**
     * 智能体写的插件：用户在弹窗里同意之后才调用。old 空 = 新的；只能改智能体自己写的那些。
     * 代码换了，用户以前给的信任级别就不算数，退回 Z：什么都能申请，每一步重新问。
     */
    @Synchronized fun keep(c: Context, old: Plugin?, title: String, about: String, permissions: Set<PluginPermission>, sites: Set<String>, code: String): Plugin {
        require(code.isNotBlank() && code.length <= PluginManifest.MAX_CODE) { "代码是空的或过长" }
        val base = if (old == null) create(c, title) else requireNotNull(get(c, old.id)) { "插件已不存在" }.also { check(it.mine && it.ai) { "这个插件不是智能体写的，不能改" } }
        val p = base.copy(ai = true, manifest = base.manifest.copy(title = title.trim().take(48), summary = about.trim().take(240), permissions = permissions, sites = sites))
        PluginAllow.put(c, p.id, false); PluginAuto.put(c, p.id, null); LiveShare.put(c, p.id, false); fresh(c, p.subject)
        write(c, p, code); PluginAllow.put(c, p.id, true); return p
    }

    @Synchronized fun saveCode(c: Context, id: String, code: String) {
        val p = get(c, id) ?: return
        check(p.mine) { "该插件的代码不可修改" }
        check(code.length <= PluginManifest.MAX_CODE) { "代码共 ${code.length} 个字符，超过 ${PluginManifest.MAX_CODE} 的上限，未保存" }
        write(c, p, code)
    }

    /** 自己写的插件改名字、简介和申请的权限。只是「可以申请」，不改信任级别。 */
    @Synchronized fun saveAbout(c: Context, id: String, change: (PluginManifest) -> PluginManifest) {
        val p = get(c, id) ?: return; check(p.mine)
        val m = change(p.manifest).copy(id = p.id, version = p.manifest.version)
        write(c, p.copy(manifest = m), null); if (m.permissions != p.manifest.permissions || m.sites != p.manifest.sites) Principals.invalidate(p.subject)
    }

    /** 分享：版本号加一，用本机的钥匙签名，返回安装包。 */
    @Synchronized fun share(c: Context, id: String): ByteArray {
        val p = requireNotNull(get(c, id)) { "插件已不存在" }
        if (!p.mine) return File(dir(c, id), "pack.fdsmod").readBytes()
        require(p.manifest.summary.isNotBlank()) { "请先在「设置」中填写简介，以便他人了解其用途" }
        val m = p.manifest.copy(version = p.manifest.version + 1)
        return PluginPackage.pack(m, code(c, id), ModuleHost.author(), ModuleHost::signPlugin).also { write(c, p.copy(manifest = m), null) }
    }

    /** 能不能装。返回空 = 可以；否则是理由。 */
    @Synchronized fun problem(c: Context, o: PluginPackage.Opened): String? {
        val old = get(c, o.manifest.id)
        return when {
            old == null -> if (all(c).size >= MAX) "最多 $MAX 个插件，先删除不用的" else null
            old.mine -> "这是您在本机编写的插件，已在列表中"
            o.manifest.version < old.manifest.version -> "手机中的是更新的版本（第 ${old.manifest.version} 版），没有换成旧的"
            else -> null
        }
    }

    /** 只在用户于本机确认之后调用。更新时要的权限变多了，信任级别退回 Z，让用户重新决定。 */
    @Synchronized fun install(c: Context, bytes: ByteArray): Plugin {
        val o = PluginPackage.open(bytes); problem(c, o)?.let { throw IllegalStateException(it) }
        val old = get(c, o.manifest.id); val p = Plugin(o.manifest, false, o.author.fingerprint)
        val d = dir(c, p.id); d.mkdirs(); File(d, "pack.fdsmod").writeBytes(bytes)
        write(c, p, o.code)
        if (old == null || !old.manifest.permissions.containsAll(p.manifest.permissions) || !old.manifest.sites.containsAll(p.manifest.sites)) { fresh(c, p.subject); PluginAuto.put(c, p.id, null); LiveShare.put(c, p.id, false); PluginAllow.put(c, p.id, false) }
        else Principals.invalidate(p.subject)
        return p
    }

    @Synchronized fun remove(c: Context, id: String) {
        val p = get(c, id)
        dir(c, id).deleteRecursively()
        if (p != null) Principals.remove(c, p.subject)
        PluginAuto.put(c, id, null); LiveShare.put(c, id, false); PluginAllow.put(c, id, false); PluginAi.forget(id); PluginTools.forget(id); PluginConsole.forget(id)
        changes.value++
    }

    /** 刚新建、什么都没写也没改名：删掉，不留下空的。返回是否删了。 */
    @Synchronized fun dropIfUntouched(c: Context, id: String): Boolean {
        val p = get(c, id) ?: return false; val m = p.manifest
        if (!p.mine || code(c, id).isNotBlank() || !Regex("我的插件 \\d+").matches(m.title) || m.summary.isNotEmpty() || m.permissions.isNotEmpty() || m.sites.isNotEmpty()) return false
        remove(c, id); return true
    }

    // ---- 正在运行 ----

    /** 这一步是哪个插件在做；不是插件就返回空。弹窗和记录用它写明是谁，不能写成当前的智能体。 */
    val caller: String? get() = app.fds.Workspaces.currentId().takeIf(::isRole)
}
