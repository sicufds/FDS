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
import app.fds.tools.files.FsShareTool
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
        File(dir, "mean.onnx").writeBytes(java.util.Base64.getDecoder().decode(MODEL)); File(dir, "find.onnx").writeBytes(java.util.Base64.getDecoder().decode(FIND)); File(dir, "bad.onnx").writeText("这不是模型")
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(51, 102, 204)) }; File(dir, "a.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    /** 正在看的那个插件的输出。 */
    @Volatile private var cur = "none"
    private fun con() = PluginConsole.of(cur)
    @After fun tearDown() {
        app.runner.stopAll(); dir.deleteRecursively(); Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
        // 「所有文件」权限不收回：一收回，系统会当场结束这个应用，测试也跟着断
    }
    private fun plugin(vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, "认一认"); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf(p.subject to Cage.encode(CageRecord(Level.T)))).toString()).commit()); Principals.invalidate(p.subject); return Plugins.get(ctx, p.id)!! }
    private fun run(p: Plugins.Plugin, code: String, wait: Long = 90): Pair<String, List<String>> {
        val end = System.currentTimeMillis() + 15_000; while (app.runner.plugins.busy && System.currentTimeMillis() < end) Thread.sleep(50)
        cur = p.id; inst.runOnMainSync { con().begin() }; val done = CountDownLatch(1); var said = ""
        assertTrue(app.runner.startPlugin(PluginRun(p, code)) { said = it; done.countDown() }); assertTrue("no answer", done.await(wait, TimeUnit.SECONDS)); inst.waitForIdleSync(); Thread.sleep(200)
        return said to con().lines.toList()
    }

    /** 打包、用户挑、导入、马上用、分享。系统的选择器和分享面板用固定的回答代替，其余都是真的。 */
    @Test fun aPlanIsPackedPickedImportedAndShared() {
        val at = "/sdcard/Download/fds_model_test"
        val (said, out) = run(plugin(PluginPermission.MODEL, PluginPermission.FILES), """
            const r = await file.zip("$at/方案", ["$at/find.onnx", {path: "$at/a.png", name: "图/甲.png"}, {name: "设置.json", text: {speed: 5}}])
            print(r.path + " " + r.count)
        """.trimIndent()); assertEquals("$out", "插件运行完成", said); assertEquals(listOf("$at/方案.zip 3"), out)
        fun answer(result: Int, data: android.content.Intent?) = inst.addMonitor(android.content.IntentFilter(android.content.Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(android.content.Intent.CATEGORY_OPENABLE); addDataType("*/*"); addDataType("image/*") }, android.app.Instrumentation.ActivityResult(result, data), true)
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", File(dir, "方案.zip"))
        var m = answer(android.app.Activity.RESULT_OK, android.content.Intent().setData(uri)); val p = plugin(PluginPermission.MODEL, PluginPermission.FILES)
        val (said2, out2) = try { run(p, """
            const p = await file.pick("zip")
            print(p.name + " " + p.path.startsWith("picked:"))
            const r = await file.unzip(p, "$at/导入")
            print(r.path + " " + r.files.map(f => f.name).sort().join())
            print(JSON.parse(await file.text(r.path + "/设置.json")).speed)
            const g = await picture(r.path + "/图/甲.png")
            print(g.width)
            print((await model(r.path + "/find.onnx")).inputs.length > 0)
            print(await p.save("$at/存"))
            try { await file.unzip("$at/bad.onnx", "$at/导入") } catch (e) { print("bad " + e.message) }
            try { await file.pick("image").then(async i => print("img " + (await picture(i)).width)) } catch (e) { print("img " + e.message) }
            try { await file.share("$at/a.png") } catch (e) { print("share " + e.message) }
        """.trimIndent()) } finally { inst.removeMonitor(m) }
        assertEquals("$out2", "插件运行完成", said2); assertEquals("$out2", 2, m.hits)
        for (x in listOf("方案.zip true", "$at/导入/方案 find.onnx,图/甲.png,设置.json", "5", "64", "true", "$at/存/方案.zip")) assertTrue("$x · $out2", x in out2)
        assertTrue("$out2", out2.any { it.startsWith("bad ") && "压缩包" in it } && out2.any { it.startsWith("img ") && "图" in it } && out2.any { it.startsWith("share ") && "更多能力" in it }); assertEquals(1, File(dir, "导入").list()!!.size); assertFalse(File(ctx.cacheDir, "picked").exists())
        // 没有选就关掉：是 null，不是出错
        m = answer(android.app.Activity.RESULT_CANCELED, null); val (_, out3) = try { run(p, "print(await file.pick('any'))\nprint((await file.pick({many: true})).length)") } finally { inst.removeMonitor(m) }; assertEquals(listOf("null", "0"), out3)
        // 没写明「手机文件」的，选择器都不会打开
        val (said4, _) = run(plugin(PluginPermission.MODEL), "await file.pick('any')"); assertTrue(said4, "手机文件" in said4 || con().result?.message.orEmpty().contains("手机文件"))
        // 分享：打开的是系统面板，几个文件一起
        val tool = FsShareTool(ctx); val w = inst.addMonitor(android.content.IntentFilter(android.content.Intent.ACTION_CHOOSER), android.app.Instrumentation.ActivityResult(0, null), true)
        try { tool.execute(kotlinx.serialization.json.buildJsonObject { put("paths", kotlinx.serialization.json.JsonArray(listOf("$at/a.png", "$at/方案.zip").map { kotlinx.serialization.json.JsonPrimitive(it) })) }); assertEquals(1, w.hits) } finally { inst.removeMonitor(w) }
    }

    /** 攒图、在这台设备上练、马上用，全程不出设备。红方块是要找的，绿圆是干扰。 */
    @Test fun aModelIsTrainedOnTheDeviceAndFindsThings() {
        val at = "/sdcard/Download/fds_model_test"; val dice = java.util.Random(3)
        for (i in 0 until 41) { val b = Bitmap.createBitmap(160, 96, Bitmap.Config.ARGB_8888); val g = android.graphics.Canvas(b); g.drawColor(android.graphics.Color.rgb(dice.nextInt(90), dice.nextInt(90), dice.nextInt(90))); val p = android.graphics.Paint()
            p.color = android.graphics.Color.rgb(0, 200, 60); g.drawCircle(10f + dice.nextInt(140), 10f + dice.nextInt(76), 9f, p); p.color = android.graphics.Color.rgb(255, 30, 30); val x = dice.nextInt(130).toFloat(); val y = dice.nextInt(66).toFloat(); g.drawRect(x, y, x + 26, y + 24, p)
            File(dir, "s$i.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle() }
        val (said, out) = run(plugin(PluginPermission.MODEL, PluginPermission.FILES), """
            const set = await vision.dataset("$at/tiny", {classes: ["方块"]})
            for (let i = 0; i < 40; i++) { const p = await picture("$at/s" + i + ".png"); await set.add(p, await p.find("#ff1e1e", {near: 40, min: 100})); await p.drop() }
            let seen = 0
            const r = await set.train({size: 256, steps: 160, on: p => { seen++; if (p.step > p.steps) print("odd") }})
            print("progress " + (seen > 0) + ", " + r.steps + " steps in " + r.seconds + " s, train " + r.train + " val " + r.val)
            print("score " + r.hit + "/" + r.all + " extra " + r.extra)
            print("file " + r.path)
            const m = await model(r.path)
            const last = await picture("$at/s40.png")
            const truth = (await last.find("#ff1e1e", {near: 40, min: 100}))[0]
            const d = await m.detect(last)
            print("new " + (d.items.length > 0 && Math.abs(d.items[0].x - truth.x) < 6 && Math.abs(d.items[0].y - truth.y) < 6) + " " + JSON.stringify(d.items.slice(0, 2)) + " " + truth.x + "," + truth.y)
        """.trimIndent(), 420)
        android.util.Log.i("FdsModel", "NOTICE train: $out"); assertEquals("$out", "插件运行完成", said); assertTrue("$out", out.any { it.startsWith("progress true, 160 steps") } && "file $at/tiny/model-1.onnx" in out && out.any { it.startsWith("new true") })
        val s = Regex("score (\\d+)/(\\d+) extra (\\d+)").find(out.first { it.startsWith("score") })!!.groupValues.drop(1).map { it.toInt() }; assertTrue("$out", s[0] >= s[1] * 3 / 4)
        // 练到一半停掉：马上停，不留半个模型
        val begun = System.currentTimeMillis(); val p = plugin(PluginPermission.MODEL, PluginPermission.FILES); Thread { Thread.sleep(6_000); app.runner.stopAll() }.start(); run(p, "const s = await vision.dataset('$at/tiny', {classes: ['方块']})\nawait s.train({size: 256, steps: 20000})")
        assertTrue(System.currentTimeMillis() - begun < 30_000); assertEquals(listOf("model-1.onnx"), File(dir, "tiny").list()!!.filter { it.startsWith("model") })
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
            const y = await model("$at/find.onnx")
            const d = await y.detect(pic)
            print("found " + d.items.map(t => [t.classId, t.x, t.y, t.box, t.score.toFixed(2)].join(" ")).join("; "))
            try { await m.detect(pic) } catch (e) { print("not a detector: " + e.code) }
            const set = await vision.dataset("$at/set", {classes: ["甲", "乙"]})
            for (let i = 0; i < 12; i++) await set.add(pic, d.items)
            print("pack " + JSON.stringify(await set.pack()) + " " + set.count)
            try { await vision.dataset("$at", {classes: ["甲"]}) } catch (e) { print("taken: " + e.code) }
            await y.close()
            try { await y.detect(pic) } catch (e) { print("gone: " + e.code) }
            await m.close()
            try { await m.run(pic) } catch (e) { print("closed: " + e.message) }
            try { await model("$at/bad.onnx") } catch (e) { print("bad: " + e.message.slice(0, 40)) }
            try { await model("$at/none.onnx") } catch (e) { print("none: " + e.message) }
        """.trimIndent())
        android.util.Log.i("FdsModel", out.toString()); assertEquals("$out", "插件运行完成", said)
        for (l in listOf("in image float32 1,3,32,32", "mean 0.20,0.40,0.80", "top 2 number 1", "raw 0.5", "xnnpack 2", "found 1 32 32 24,16,40,48 0.93", "not a detector: ARG", "pack {\"path\":\"/sdcard/Download/fds_model_test/set/fds-yolo.zip\",\"train\":10,\"val\":2} 12", "taken: ARG", "gone: MODEL_CLOSED", "closed: 模型已经关闭", "none: 模型文件不存在，或者这是文件夹")) assertTrue("$l in $out", l in out)
        assertTrue("$out", out.any { it.startsWith("each ") && it.endsWith("bgr top 0") } && out.any { it.startsWith("bad: 模型出错") })
        assertEquals("1 0.500000 0.500000 0.250000 0.500000\n", File(dir, "set/labels/000001.txt").readText()); android.graphics.BitmapFactory.decodeFile(File(dir, "set/images/000001.jpg").path).let { b -> assertEquals(64, b.width); val c = b.getPixel(30, 30); assertTrue(Integer.toHexString(c), Math.abs(android.graphics.Color.red(c) - 51) < 6 && Math.abs(android.graphics.Color.blue(c) - 204) < 6) }
        assertTrue(run(plugin(PluginPermission.SCREEN), "await vision.dataset('$at/no', {classes: ['甲']})").first.contains("没有申请「手机文件」权限")); assertFalse(File(dir, "no").exists())
        // 没写明要用模型：不行
        assertTrue(run(plugin(PluginPermission.FILES), "await model('$at/mean.onnx')").first.contains("没有申请「本地模型」权限"))
        // 卸载模块之后：说清要下载什么，而且不会先去问能不能读文件
        sh("pm uninstall " + OptionalPackage.MODEL.id); val end = System.currentTimeMillis() + 20_000; while (OptionalPackage.MODEL.installed(ctx) && System.currentTimeMillis() < end) Thread.sleep(200)
        assertFalse(OptionalPackage.MODEL.ready(ctx)); run(plugin(PluginPermission.MODEL), "await model('$at/mean.onnx')").first.let { assertTrue(it, ModelRunner.MISSING in it && "第 1 行" in it) }
    }

    private companion object { const val FIND = "CAg6mQMKOQoGaW1hZ2VzEgFtIgpSZWR1Y2VNZWFuKg8KBGF4ZXNAAUACQAOgAQcqDwoIa2VlcGRpbXMYAKABAgoOCgFtCgF3EgFzIgNNdWwKJgoDYm94CgFzEgdvdXRwdXQwIgZDb25jYXQqCwoEYXhpcxgBoAECEgFnKpABCAEIBAgIEAFCA2JveEqAAQAAAEIAAARCAACgQAAAoEAAAKBAAACgQAAAoEAAAKBAAAAAQgAAAEIAAKBAAACgQAAAoEAAAKBAAACgQAAAoEAAAIBBAACAQQAAoEAAAKBAAACgQAAAoEAAAKBAAACgQAAAAEIAAABCAACgQAAAoEAAAKBAAACgQAAAoEAAAKBAKk0IAQgCCAgQAUIBd0pAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAADAPwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFogCgZpbWFnZXMSFgoUCAESEAoCCAEKAggDCgIIQAoCCEBiHQoHb3V0cHV0MBISChAIARIMCgIIAQoCCAYKAggIQgQKABAN"
        const val MODEL = "CAk6xgEKMAoFaW1hZ2UKBGF4ZXMSBG1lYW4iClJlZHVjZU1lYW4qDwoIa2VlcGRpbXMYAKABAgoxCgRtZWFuEgN0b3AiBkFyZ01heCoLCgRheGlzGAGgAQIqDwoIa2VlcGRpbXMYAKABAhIDZmRzKg4IAhAHOgICA0IEYXhlc1ofCgVpbWFnZRIWChQIARIQCgIIAQoCCAMKAgggCgIIIGIWCgRtZWFuEg4KDAgBEggKAggBCgIIA2IRCgN0b3ASCgoICAcSBAoCCAFCBAoAEBI=" }
}
