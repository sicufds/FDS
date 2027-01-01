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
    private val me get() = app.fds.Principals.localId(app.fds.Characters.activeId(p))
    private fun sh(s: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(s)).use { it.readBytes() }
    private fun all(vararg r: Pair<String, CageRecord>) = JsonObject(r.associate { it.first to Cage.encode(it.second) }).toString()
    private val other = File(FsGuard.root(), "Pictures/fds-switch.txt"); private val mine = File(FsGuard.root(), "Download/fds-switch.txt")

    @Before fun setUp() { check(ctx.packageName == "app.fds.android.securitytest"); before = p.all.toMap()
        sh("appops set --uid ${ctx.packageName} MANAGE_EXTERNAL_STORAGE allow"); for (f in listOf(other, mine)) { f.parentFile!!.mkdirs(); f.writeText("x") } }
    @After fun clean() { other.delete(); mine.delete(); val e = p.edit().clear()
        for ((k, v) in before) when (v) { is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v); is Float -> e.putFloat(k, v); is String -> e.putString(k, v); is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet()) }; e.commit() }

    private fun old() { val e = p.edit().remove(CageAccess.SWITCHED).remove("cage_start_v1").remove("cage_ban_all_v1").remove("cage_since_v1")
        e.putBoolean("allow_read", true).putBoolean("allow_touch", false).putBoolean("allow_type", true).putBoolean("allow_ocr", true).putBoolean("allow_settings", true).putBoolean("allow_clipboard", false).remove("allow_notif").putBoolean("allow_shizuku", true).putBoolean("allow_web", true)
        e.putString("files_mode", "folders").putStringSet("files_dirs", setOf("Download")).putBoolean("files_dirs_exact", true).putStringSet("app_black", setOf("com.a.b"))
        assertTrue(e.putString("cage_records_v1", all(me to CageRecord(Level.T), "ext:old" to CageRecord(Level.G))).commit()) }

    @Test fun oldSwitchesBecomeEachAgentsOwn() {
        old(); val early = CageAccess.record(ctx, me)!!; val earlyNew = CageAccess.record(ctx, "local:later")!!
        CageAccess.switchOver(ctx); assertTrue(CageAccess.switched(ctx)); assertTrue(CageAccess.reportPending(ctx))
        val r = CageAccess.record(ctx, me)!!; assertEquals(early, r)   // 换算完成前后读到的一样
        assertEquals(Level.T, r.level); assertEquals(setOf(Feature.TOUCH, Feature.CLIPBOARD), r.off); assertEquals(setOf("Download"), r.inside); assertFalse(r.readNotifications); assertTrue(r.network)
        assertEquals(setOf(Feature.CLIPBOARD), CageAccess.record(ctx, "ext:old")!!.off)
        // 之后新建的智能体从同样的限制开始
        assertEquals(earlyNew, CageAccess.record(ctx, "local:later")); assertEquals(setOf("Download"), CageAccess.record(ctx, "local:later")!!.inside)
        assertEquals(setOf(Ban(Ban.ALL, Kind.APP, "com.a.b")), CageAccess.commonBans(ctx))
        // 旧值换算完就删掉
        for (k in listOf("allow_read", "allow_touch", "allow_web", "files_mode", "files_dirs", "app_black")) assertFalse(k, p.contains(k))
        // 用户之后放宽的，重新启动不会被旧开关改回去；旧开关再变也不起作用
        assertTrue(p.edit().putString("cage_records_v1", all(me to r.copy(off = emptySet(), inside = null))).putString("files_mode", "off").commit()); CageAccess.switchOver(ctx)
        assertTrue(CageAccess.record(ctx, me)!!.off.isEmpty()); assertNull(CageAccess.record(ctx, me)!!.inside)
    }

    /** 删掉旧值以后恢复旧版备份：备份里没有开关，按关闭算，当初的限制也不丢。 */
    @Test fun restoringAnOldBackupIsNeverWider() {
        old(); assertTrue(p.edit().putBoolean("allow_web", false).commit()); CageAccess.switchOver(ctx); assertFalse(CageAccess.record(ctx, me)!!.network)
        assertTrue(p.edit().remove(CageAccess.SWITCHED).putString("cage_records_v1", all(me to CageRecord(Level.T))).commit())
        val early = CageAccess.record(ctx, me)!!; assertFalse(early.network); assertFalse(early.readNotifications); assertEquals(emptySet<String>(), early.inside); assertTrue(Feature.TOUCH in early.off)
        CageAccess.switchOver(ctx); assertEquals(early, CageAccess.record(ctx, me))
        // 当初的起点读不出来：不换算，也不放行
        assertTrue(p.edit().remove(CageAccess.SWITCHED).putString("cage_start_v1", "坏").commit()); CageAccess.switchOver(ctx); assertFalse(CageAccess.switched(ctx)); assertNull(CageAccess.record(ctx, me))
    }

    /** 之后新添加的外部 AI 和插件默认不能读取通知；以前已有的不变。 */
    @Test fun newcomersCannotReadNotifications() {
        val was = app.fds.relay.ExternalPairing.current
        try {
            assertTrue(p.edit().remove("cage_records_v1").remove("cage_start_v1").remove("cage_since_v1").putBoolean(CageAccess.SWITCHED, true).commit()); CageAccess.switchOver(ctx); val now = System.currentTimeMillis()
            app.fds.relay.ExternalPairing.current = object : app.fds.relay.ExternalPairing by was { override fun connections() = listOf(app.fds.relay.ExternalPairing.Conn("old", "a", now - 86_400_000, now), app.fds.relay.ExternalPairing.Conn("new", "b", now + 1_000, now)) }
            assertTrue(CageAccess.record(ctx, "ext:old")!!.readNotifications); assertFalse(CageAccess.record(ctx, "ext:new")!!.readNotifications); assertTrue(CageAccess.record(ctx, me)!!.readNotifications)
            val plugin = app.fds.plugin.Plugins.create(ctx, "试"); try { assertFalse(CageAccess.record(ctx, plugin.subject)!!.readNotifications); assertEquals(Level.Z, CageAccess.effective(ctx, plugin.subject)) } finally { app.fds.plugin.Plugins.remove(ctx, plugin.id) }
        } finally { app.fds.relay.ExternalPairing.current = was }
    }

    @Test fun eachAgentHasItsOwnFolders() {
        old(); CageAccess.switchOver(ctx)
        assertTrue(p.edit().putString("cage_records_v1", all(me to CageRecord(Level.T, inside = setOf("Download")), "local:b" to CageRecord(Level.T), "local:c" to CageRecord(Level.T, inside = emptySet()))).commit())
        fun can(who: String?, f: File) = runCatching { FsScope.on(who) { FsGuard.resolve(ctx, f.path) } }.isSuccess
        assertTrue(can(me, mine)); assertFalse(can(me, other)); assertTrue(can("local:b", other)); assertFalse(can("local:c", mine)); assertFalse(can(null, mine))
        FsScope.asUser { assertEquals(other.canonicalFile, FsGuard.resolve(ctx, other.path)) }; assertFalse(can(null, mine))
        // 记录损坏：什么也不给
        assertTrue(p.edit().putString("cage_records_v1", "{\"local:b\":{\"v\":9}}").commit()); assertFalse(can("local:b", other))
        // 真的从 Core 走一遍：范围以外拒绝，范围以内读得到
        assertTrue(p.edit().putString("cage_records_v1", all(me to CageRecord(Level.T, inside = setOf("Download")))).commit()); app.fds.Principals.invalidate(me)
        val core = (ctx.applicationContext as app.fds.FdsApp).core; val pin = app.fds.Principals.pinLocal(ctx)!!; assertEquals(me, app.fds.Principals.localId(pin.roleId))
        fun read(f: File) = core.coordinator.submit(app.fds.core.tool.ToolCall("sw-" + System.nanoTime(), "fs.read", JsonObject(mapOf("path" to JsonPrimitive(f.path.removePrefix(FsGuard.root().path + "/"))))), pin)
        read(mine).let { assertTrue("$it", it is app.fds.core.tool.ToolResult.Success) }; read(other).let { assertTrue("$it", it is app.fds.core.tool.ToolResult.Failure && "不在用户允许" in it.message) }
    }
}
