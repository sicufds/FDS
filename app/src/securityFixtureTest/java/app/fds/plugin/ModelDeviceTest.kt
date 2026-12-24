package app.fds.plugin

import android.content.Context
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.FdsApp
import app.fds.OptionalPackage
import app.fds.Principals
import app.fds.core.cage.Cage
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 真的模型运行模块（单独的安装包）、真的权限核心。模型很小：算出一张图红绿蓝的平均值，再说哪个最大。 */
class ModelDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val app get() = ctx.applicationContext as FdsApp
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private var saved: Map<String, String?> = emptyMap()
    private val dir = File("/storage/emulated/0/Download/fds_model_test")
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString() }

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest")
        saved = listOf("cage_records_v1", "principal_policies", "files_mode").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        sh("appops set --uid " + ctx.packageName + " MANAGE_EXTERNAL_STORAGE allow"); prefs.edit().putString("files_mode", "all").commit()
        val end = System.currentTimeMillis() + 10_000; while (!android.os.Environment.isExternalStorageManager() && System.currentTimeMillis() < end) Thread.sleep(100)
        dir.deleteRecursively(); assertTrue("folder", dir.mkdirs())
        File(dir, "mean.onnx").writeBytes(java.util.Base64.getDecoder().decode(MODEL)); File(dir, "bad.onnx").writeText("这不是模型")
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(51, 102, 204)) }; File(dir, "a.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @After fun tearDown() {
        app.runner.cancel(); dir.deleteRecursively(); Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
        // 「所有文件」权限不收回：一收回，系统会当场结束这个应用，测试也跟着断
    }
    private fun plugin(vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, "认一认"); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf(p.subject to Cage.encode(CageRecord(Level.T)))).toString()).commit()); Principals.invalidate(p.subject); return Plugins.get(ctx, p.id)!! }
    private fun run(p: Plugins.Plugin, code: String): Pair<String, List<String>> {
        val end = System.currentTimeMillis() + 15_000; while (app.runner.taskBusy && System.currentTimeMillis() < end) Thread.sleep(50)
        inst.runOnMainSync { PluginConsole.begin(p.id) }; val done = CountDownLatch(1); var said = ""
        assertTrue(app.runner.startPlugin(PluginRun(p, code)) { said = it; done.countDown() }); assertTrue("no answer", done.await(90, TimeUnit.SECONDS)); inst.waitForIdleSync(); Thread.sleep(200)
        return said to PluginConsole.lines.toList()
    }

    @Test fun aPluginRunsItsOwnModelAndIsToldToDownloadTheModule() {
        assertTrue("the module is installed and trusted", OptionalPackage.MODEL.ready(ctx)); val at = "/sdcard/Download/fds_model_test"
        val pm = ctx.packageManager.getPackageInfo(OptionalPackage.MODEL.id, android.content.pm.PackageManager.GET_PERMISSIONS); assertTrue("it may not ask for anything", pm.requestedPermissions.isNullOrEmpty())
        val p = plugin(PluginPermission.MODEL, PluginPermission.FILES)
        val (said, out) = run(p, """
            const m = await model("$at/mean.onnx")
            print("in " + m.inputs[0].name + " " + m.inputs[0].type + " " + m.inputs[0].shape)
            const pic = await picture("$at/a.png")
            const o = await m.run(pic)
            print("mean " + Array.from(o.mean.data).map(v => v.toFixed(2)).join(","))
            print("top " + o.top.data[0] + " " + typeof o.top.data[0] + " " + o.top.shape)
            const n = await m.run({image: {data: new Float32Array(3 * 32 * 32).fill(0.5)}}, {})
            print("raw " + n.mean.data[1])
            const start = Date.now()
            for (let i = 0; i < 50; i++) await m.run(pic, {order: "bgr"})
            print("each " + ((Date.now() - start) / 50) + " ms, bgr top " + (await m.run(pic, {order: "bgr"})).top.data[0])
            const x = await model("$at/mean.onnx", {use: "xnnpack"})
            print("xnnpack " + (await x.run(pic)).top.data[0])
            await m.close()
            try { await m.run(pic) } catch (e) { print("closed: " + e.message) }
            try { await model("$at/bad.onnx") } catch (e) { print("bad: " + e.message.slice(0, 40)) }
            try { await model("$at/none.onnx") } catch (e) { print("none: " + e.message) }
        """.trimIndent())
        android.util.Log.i("FdsModel", out.toString()); assertEquals("$out", "插件运行完成", said)
        for (l in listOf("in image float32 1,3,32,32", "mean 0.20,0.40,0.80", "top 2 number 1", "raw 0.5", "xnnpack 2", "closed: 模型已经关闭", "none: 模型文件不存在，或者这是文件夹")) assertTrue("$l in $out", l in out)
        assertTrue("$out", out.any { it.startsWith("each ") && it.endsWith("bgr top 0") } && out.any { it.startsWith("bad: 模型出错") })
        // 没写明要用模型：不行
        assertTrue(run(plugin(PluginPermission.FILES), "await model('$at/mean.onnx')").first.contains("没有申请「本地模型」权限"))
        // 卸载模块之后：说清要下载什么，而且不会先去问能不能读文件
        sh("pm uninstall " + OptionalPackage.MODEL.id); val end = System.currentTimeMillis() + 20_000; while (OptionalPackage.MODEL.installed(ctx) && System.currentTimeMillis() < end) Thread.sleep(200)
        assertFalse(OptionalPackage.MODEL.ready(ctx)); run(plugin(PluginPermission.MODEL), "await model('$at/mean.onnx')").first.let { assertTrue(it, ModelRunner.MISSING in it && "第 1 行" in it) }
    }

    private companion object { const val MODEL = "CAk6xgEKMAoFaW1hZ2UKBGF4ZXMSBG1lYW4iClJlZHVjZU1lYW4qDwoIa2VlcGRpbXMYAKABAgoxCgRtZWFuEgN0b3AiBkFyZ01heCoLCgRheGlzGAGgAQIqDwoIa2VlcGRpbXMYAKABAhIDZmRzKg4IAhAHOgICA0IEYXhlc1ofCgVpbWFnZRIWChQIARIQCgIIAQoCCAMKAgggCgIIIGIWCgRtZWFuEg4KDAgBEggKAggBCgIIA2IRCgN0b3ASCgoICAcSBAoCCAFCBAoAEBI=" }
}
