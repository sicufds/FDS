package app.fds.core.isolation

import android.os.SystemClock
import android.util.Log
import androidx.javascriptengine.JavaScriptSandbox
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 试验：Python 的 WebAssembly 版放进系统的 JavaScript 隔离进程。
 * 需要的文件由 tools/pywasm/prepare.py 放进测试包（-PfdsPythonWasm=true），平时没有就跳过。
 */
class PythonWasmDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val assets = inst.context.assets
    private fun data(name: String) = assets.open("pywasm/$name").use { it.readBytes() }
    private fun note(t: String) { Log.i("FdsPython", t) }

    private fun start(): JsBox.Lease {
        val lease = JsBox.open(inst.targetContext); val box = lease.box
        note("features wasm=${box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_WASM_COMPILATION)} promise=${box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN)} " +
            "data=${box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER)} heap=${box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)} big=${box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)}")
        val t = SystemClock.elapsedRealtime()
        for (n in listOf("asm.js", "api.js", "python.wasm", "stdlib.zip")) lease.isolate.provideNamedData(n, data(n))
        lease.isolate.evaluateJavaScriptAsync(String(data("extras.js")) + ";0").get(20, TimeUnit.SECONDS)
        lease.isolate.evaluateJavaScriptAsync(String(data("boot.js")) + ";0").get(60, TimeUnit.SECONDS)
        val times = lease.isolate.evaluateJavaScriptAsync("__py.then(e=>JSON.stringify([e.times,e.log]))").get(120, TimeUnit.SECONDS)
        note("start ${SystemClock.elapsedRealtime() - t} ms, scripts/data/python $times")
        return lease
    }

    private fun JsBox.Lease.py(code: String, secs: Long = 60): String {
        val t = SystemClock.elapsedRealtime()
        val r = isolate.evaluateJavaScriptAsync("__py.then(e=>{try{const r=e.py.runPython(${JSONObject.quote(code)});return String(r)+e.out.splice(0).join('/')}catch(x){return 'ERR '+String(x.message).trim().split('\\n').pop()}})").get(secs, TimeUnit.SECONDS)
        note("${SystemClock.elapsedRealtime() - t} ms ${code.take(60).replace('\n', ' ')} -> ${r.take(160)}")
        return r
    }

    @Test fun pythonRunsInTheSystemSandbox() {
        assumeTrue("测试包里没有放 Python", assets.list("pywasm").orEmpty().isNotEmpty())
        start().use { p ->
            assertTrue(p.py("import sys; sys.version").startsWith("3.14"))
            assertEquals("4999950000", p.py("sum(range(100000))"))
            p.py("n=0\nfor i in range(3000000): n+=i*i\nn")
            assertEquals("[['x', '1'], ['y', '2']]", p.py("import csv\nopen('a.csv','w').write('x,1\\ny,2\\n')\nstr([r for r in csv.reader(open('a.csv'))])"))
            // 里面什么都没有：没有手机的文件，也连不上网
            assertEquals("False", p.py("import os; str(os.path.exists('/data') or os.path.exists('/sdcard') or os.path.exists('/proc/self'))"))
            assertTrue(p.py("import urllib.request; urllib.request.urlopen('http://1.1.1.1', timeout=5)").startsWith("ERR"))
            for (mb in listOf(64, 200, 400)) p.py("b=bytearray($mb*1024*1024); n=len(b); del b; n")
        }
        val t = SystemClock.elapsedRealtime(); start().close(); note("second start ${SystemClock.elapsedRealtime() - t} ms")
    }

    @Test fun anEndlessLoopIsStopped() {
        assumeTrue(assets.list("pywasm").orEmpty().isNotEmpty())
        val p = start(); val f = p.isolate.evaluateJavaScriptAsync("__py.then(e=>e.py.runPython('while True: pass'))")
        Thread.sleep(2_000); val t = SystemClock.elapsedRealtime(); p.close()
        val how = try { f.get(20, TimeUnit.SECONDS); "finished" } catch (e: Exception) { (e.cause ?: e).javaClass.simpleName }
        note("stopped in ${SystemClock.elapsedRealtime() - t} ms: $how"); assertTrue(how, how.contains("Isolate") || how.contains("Dead"))
        start().use { assertEquals("2", it.py("1+1")) }
    }
}
