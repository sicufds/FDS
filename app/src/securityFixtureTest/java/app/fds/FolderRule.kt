package app.fds

import android.content.Context
import app.fds.core.cage.Cage
import app.fds.core.cage.CageRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 测试用：只改一个智能体能用的手机文件夹，级别等保持原样。 */
internal object FolderRule {
    fun set(c: Context, subject: String, folders: Set<String>?) {
        val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); val all = Json.parseToJsonElement(p.getString("cage_records_v1", "{}")!!) as JsonObject
        val r = CageAccess.record(c, subject) ?: CageRecord(); check(p.edit().putString("cage_records_v1", JsonObject(all + (subject to Cage.encode(r.copy(inside = folders)))).toString()).commit())
    }
}
