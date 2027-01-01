package app.fds.core.cage

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageAccess
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.tools.files.FsGuard
import app.fds.tools.files.FsScope
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** 旧开关换算：只做一次、中途退出可以重来、换算前后都不会更宽；文件范围按智能体分开。 */
class SwitchOverDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val ctx = inst.targetContext
    private val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); private lateinit var before: Map<String, *>
    private fun sh(s: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(s)).use { it.readBytes() }
    private fun all(vararg r: Pair<String, CageRecord>) = JsonObject(r.associate { it.first to Cage.encode(it.second) }).toString()
    private val other = File(FsGuard.root(), "Pictures/fds-switch.txt"); private val mine = File(FsGuard.root(), "Download/fds-switch.txt")

    @Before fun setUp() { check(ctx.packageName == "app.fds.android.securitytest"); before = p.all.toMap()
        sh("appops set --uid ${ctx.packageName} MANAGE_EXTERNAL_STORAGE allow"); for (f in listOf(other, mine)) { f.parentFile!!.mkdirs(); f.writeText("x") } }
    @After fun clean() { other.delete(); mine.delete(); val e = p.edit().clear()
        for ((k, v) in before) when (v) { is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v); is Float -> e.putFloat(k, v); is String -> e.putString(k, v); is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet()) }; e.commit() }

    private fun old() { val e = p.edit().remove(CageAccess.SWITCHED).remove("cage_start_v1").remove("cage_ban_all_v1")
        e.putBoolean("allow_read", true).putBoolean("allow_touch", false).putBoolean("allow_type", true).putBoolean("allow_ocr", true).putBoolean("allow_settings", true).putBoolean("allow_clipboard", false).remove("allow_notif").putBoolean("allow_shizuku", true).putBoolean("allow_web", true)
        e.putString("files_mode", "folders").putStringSet("files_dirs", setOf("Download")).putBoolean("files_dirs_exact", true).putStringSet("app_black", setOf("com.a.b"))
        assertTrue(e.putString("cage_records_v1", all("local:default" to CageRecord(Level.T), "ext:old" to CageRecord(Level.G))).commit()) }

    @Test fun oldSwitchesBecomeEachAgentsOwn() {
        old(); val early = CageAccess.record(ctx, "local:default")!!; val earlyNew = CageAccess.record(ctx, "local:later")!!
        CageAccess.switchOver(ctx); assertTrue(CageAccess.switched(ctx)); assertTrue(CageAccess.reportPending(ctx))
        val r = CageAccess.record(ctx, "local:default")!!; assertEquals(early, r)   // 换算完成前后读到的一样
        assertEquals(Level.T, r.level); assertEquals(setOf(Feature.TOUCH, Feature.CLIPBOARD), r.off); assertEquals(setOf("Download"), r.inside); assertFalse(r.readNotifications); assertTrue(r.network)
        assertEquals(setOf(Feature.CLIPBOARD), CageAccess.record(ctx, "ext:old")!!.off)
        // 之后新建的智能体从同样的限制开始
        assertEquals(earlyNew, CageAccess.record(ctx, "local:later")); assertEquals(setOf("Download"), CageAccess.record(ctx, "local:later")!!.inside)
        assertEquals(setOf(Ban(Ban.ALL, Kind.APP, "com.a.b")), CageAccess.commonBans(ctx))
        // 用户之后放宽的，重新启动不会被旧开关改回去；旧开关再变也不起作用
        assertTrue(p.edit().putString("cage_records_v1", all("local:default" to r.copy(off = emptySet(), inside = null))).putString("files_mode", "off").commit()); CageAccess.switchOver(ctx)
        assertTrue(CageAccess.record(ctx, "local:default")!!.off.isEmpty()); assertNull(CageAccess.record(ctx, "local:default")!!.inside)
    }

    @Test fun eachAgentHasItsOwnFolders() {
        old(); CageAccess.switchOver(ctx)
        assertTrue(p.edit().putString("cage_records_v1", all("local:default" to CageRecord(Level.T, inside = setOf("Download")), "local:b" to CageRecord(Level.T), "local:c" to CageRecord(Level.T, inside = emptySet()))).commit())
        fun can(who: String?, f: File) = runCatching { FsScope.on(who) { FsGuard.resolve(ctx, f.path) } }.isSuccess
        assertTrue(can("local:default", mine)); assertFalse(can("local:default", other)); assertTrue(can("local:b", other)); assertFalse(can("local:c", mine)); assertFalse(can(null, mine))
        FsScope.asUser { assertEquals(other.canonicalFile, FsGuard.resolve(ctx, other.path)) }; assertFalse(can(null, mine))
        // 记录损坏：什么也不给
        assertTrue(p.edit().putString("cage_records_v1", "{\"local:b\":{\"v\":9}}").commit()); assertFalse(can("local:b", other))
        // 真的从 Core 走一遍：范围以外拒绝，范围以内读得到
        assertTrue(p.edit().putString("cage_records_v1", all("local:default" to CageRecord(Level.T, inside = setOf("Download")))).commit()); app.fds.Principals.invalidate("local:default")
        val core = (ctx.applicationContext as app.fds.FdsApp).core; val pin = app.fds.Principals.pinLocal(ctx)!!; assertEquals("default", pin.roleId)
        fun read(f: File) = core.coordinator.submit(app.fds.core.tool.ToolCall("sw-" + System.nanoTime(), "fs.read", JsonObject(mapOf("path" to JsonPrimitive(f.path.removePrefix(FsGuard.root().path + "/"))))), pin)
        read(mine).let { assertTrue("$it", it is app.fds.core.tool.ToolResult.Success) }; read(other).let { assertTrue("$it", it is app.fds.core.tool.ToolResult.Failure && "不在用户允许" in it.message) }
    }
}
