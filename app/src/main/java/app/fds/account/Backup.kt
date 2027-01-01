package app.fds.account

import android.content.Context
import app.fds.Characters
import app.fds.FdsCore
import app.fds.core.ai.Providers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 备份与迁移：把记忆、角色设置、露米图片、我的工具、我的文件、常规设置打成一个加密文件，换手机时恢复。
 * 加密用「恢复码」（导出时生成，只显示一次）。权限开关、本地模型文件不会迁移；API Key 默认不含，勾选才含（同样加密）。
 */
object Backup {
    private const val MAGIC = "FDSBAK1"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val SKIP_PREFIX = listOf("allow_", "root_", "files_", "trust_taps", "local_", "care_next", "lock_", "ball", "ai_source",
        // 哪些插件能由 AI 运行、能直接看屏幕，能不能被别的手机控制：也是权限，换手机后重新开
        "plugin_ai", "plugin_share", "mcp_", "last_exit", "link_host", "app_white", "cage_since", "launcher_", "undo_")

    fun newCode(): String {
        val r = SecureRandom()
        val raw = (1..20).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
        return raw.chunked(4).joinToString("-")
    }

    private fun normalize(code: String) = code.uppercase().filter { it in ALPHABET }

    private fun key(code: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(normalize(code).toCharArray(), salt, 120_000, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    private fun prefsJson(context: Context, name: String): JsonObject {
        val all = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
        return buildJsonObject {
            for ((k, v) in all) {
                if (name == "fds_prefs" && SKIP_PREFIX.any { k.startsWith(it) }) continue
                when (v) {
                    is Boolean -> put(k, buildJsonObject { put("t", "b"); put("v", v) })
                    is Int -> put(k, buildJsonObject { put("t", "i"); put("v", v) })
                    is Long -> put(k, buildJsonObject { put("t", "l"); put("v", v) })
                    is Float -> put(k, buildJsonObject { put("t", "f"); put("v", v) })
                    is String -> put(k, buildJsonObject { put("t", "s"); put("v", v) })
                    is Set<*> -> put(k, buildJsonObject {
                        put("t", "ss")
                        put("v", buildJsonArray { for (x in v) add(x.toString()) })
                    })
                }
            }
        }
    }

    private fun applyPrefs(context: Context, name: String, obj: JsonObject) {
        val ed = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        // 旧版备份里的权限记录没有各自的限制：恢复后按「没有旧开关」重新换算，本机当初定下的限制也会加上，只会更严
        if (name == "fds_prefs" && "cage_records_v1" in obj && app.fds.CageAccess.SWITCHED !in obj) ed.remove(app.fds.CageAccess.SWITCHED)
        for ((k, e) in obj) {
            if (name == "fds_prefs" && SKIP_PREFIX.any { k.startsWith(it) }) continue
            val o = e as? JsonObject ?: continue
            val t = (o["t"] as? JsonPrimitive)?.contentOrNull
            val v = o["v"]
            try {
                when (t) {
                    "b" -> ed.putBoolean(k, (v as JsonPrimitive).booleanOrNull ?: false)
                    "i" -> ed.putInt(k, (v as JsonPrimitive).content.toInt())
                    "l" -> ed.putLong(k, (v as JsonPrimitive).content.toLong())
                    "f" -> ed.putFloat(k, (v as JsonPrimitive).content.toFloat())
                    "s" -> ed.putString(k, (v as JsonPrimitive).content)
                    "ss" -> ed.putStringSet(k, (v as JsonArray).map { (it as JsonPrimitive).content }.toSet())
                }
            } catch (e: Exception) {
            }
        }
        ed.apply()
    }

    private fun addFile(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    /** 单个文件的上限。超过的不放进备份，名字记进 skipped，导出时告诉用户。 */
    internal const val MAX_ONE = 20L * 1024 * 1024

    internal fun addDir(zip: ZipOutputStream, base: File, dir: File, prefix: String, skipped: MutableList<String>) {
        if (!dir.isDirectory) return
        for (f in dir.walkTopDown()) {
            if (!f.isFile) continue
            val rel = f.relativeTo(base).path.replace('\\', '/')
            if (f.length() > MAX_ONE) { skipped.add(rel + "（" + app.fds.StorageUsage.human(f.length()) + "）"); continue }
            addFile(zip, prefix + rel, f.readBytes())
        }
    }

    fun export(context: Context, core: FdsCore, includeKeys: Boolean, code: String, skipped: MutableList<String> = ArrayList()): ByteArray {
        val files = context.filesDir
        val zipBytes = ByteArrayOutputStream()
        ZipOutputStream(zipBytes).use { zip ->
            addFile(zip, "prefs/fds_prefs.json", prefsJson(context, "fds_prefs").toString().toByteArray())
            addFile(zip, "prefs/fds_persona.json", prefsJson(context, "fds_persona").toString().toByteArray())
            // 其他角色各自的人设
            val appPrefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            for (cid in Characters.ids(appPrefs)) {
                if (cid != Characters.DEFAULT_ID) addFile(zip, "prefs/fds_persona_$cid.json", prefsJson(context, "fds_persona_$cid").toString().toByteArray())
            }
            // 记忆：共用的铁律 + 每个角色各自的事实
            for (mem in files.listFiles { f -> f.isFile && f.name.startsWith("memory") && f.name.endsWith(".json") } ?: emptyArray()) {
                addFile(zip, "files/" + mem.name, mem.readBytes())
            }
            for (d in listOf("lumi", "webtools", "userfiles")) addDir(zip, files, File(files, d), "files/", skipped)
            if (skipped.isNotEmpty()) addFile(zip, "skipped.json", buildJsonArray { for (x in skipped) add(x) }.toString().toByteArray())
            if (includeKeys) {
                val keys = buildJsonObject {
                    for (p in Providers.ALL) {
                        val k = core.keyVault.load(Providers.slot(p.id))
                        if (k != null) put(p.id, k)
                    }
                }
                addFile(zip, "keys.json", keys.toString().toByteArray())
            }
        }
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(code, salt), GCMParameterSpec(128, iv))
        val enc = cipher.doFinal(zipBytes.toByteArray())
        return MAGIC.toByteArray() + salt + iv + enc
    }

    const val MAX_BYTES = 100 * 1024 * 1024

    class Result(val ok: Boolean, val message: String)

    /** 恢复。用 Result.ok 判断成败，message 只是给人看的话。 */
    fun import(context: Context, core: FdsCore, data: ByteArray, code: String): Result {
        val head = MAGIC.length
        if (data.size < head || String(data, 0, head) != MAGIC) return Result(false, "这不是 FDS 的备份文件")
        if (data.size < head + 28 + 16) return Result(false, "文件不完整，请更换备份文件")
        val salt = data.copyOfRange(head, head + 16)
        val iv = data.copyOfRange(head + 16, head + 28)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(code, salt), GCMParameterSpec(128, iv))
            cipher.doFinal(data, head + 28, data.size - head - 28)
        } catch (e: Exception) {
            return Result(false, "恢复码错误或文件已损坏。请先核对恢复码的字母和连字符（不区分大小写）；确认无误后，请更换备份文件。")
        }
        var n = 0
        val base = context.filesDir.canonicalFile
        var keys = 0
        var left = 0
        try {
        ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val bytes = zip.readBytes()
                val name = entry.name
                when {
                    name == "prefs/fds_prefs.json" -> (Json.parseToJsonElement(String(bytes)) as? JsonObject)?.let { applyPrefs(context, "fds_prefs", it); n++ }
                    name == "prefs/fds_persona.json" -> (Json.parseToJsonElement(String(bytes)) as? JsonObject)?.let { applyPrefs(context, "fds_persona", it); n++ }
                    name.startsWith("prefs/fds_persona_") && name.endsWith(".json") -> {
                        val cid = Characters.safeId(name.removePrefix("prefs/fds_persona_").removeSuffix(".json"))
                        if (cid != Characters.DEFAULT_ID) {
                            (Json.parseToJsonElement(String(bytes)) as? JsonObject)?.let { applyPrefs(context, "fds_persona_$cid", it); n++ }
                        }
                    }
                    name == "skipped.json" -> left = (Json.parseToJsonElement(String(bytes)) as? JsonArray)?.size ?: 0
                    name == "keys.json" -> {
                        val o = Json.parseToJsonElement(String(bytes)) as? JsonObject
                        if (o != null) for ((id, v) in o) {
                            val secret = (v as? JsonPrimitive)?.contentOrNull ?: continue
                            core.keyVault.save(secret, Providers.slot(id))
                            keys++
                        }
                    }
                    name.startsWith("files/") -> {
                        val dest = File(base, name.removePrefix("files/")).canonicalFile
                        if (dest.path.startsWith(base.path + "/")) {
                            dest.parentFile?.mkdirs()
                            dest.writeBytes(bytes)
                            n++
                        }
                    }
                }
            }
        }
        } catch (e: Exception) {
            return Result(false, "备份内容损坏，已停止恢复（已恢复的部分可能不完整）。请更换备份文件。")
        }
        return Result(true, "恢复完成（$n 项" + (if (keys > 0) "，API Key $keys 个" else "") + "）。" + (if (left > 0) "该备份导出时有 $left 个大文件未包含，需另行复制。" else "") + "请完全关闭 FDS 再重新打开。权限类开关（无障碍、悬浮窗、文件管理、高级权限等）需要在新手机上重新授予。")
    }
}
