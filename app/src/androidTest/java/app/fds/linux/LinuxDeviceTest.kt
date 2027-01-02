package app.fds.linux

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在真的 FDS 里走一遍：下载、安装、运行、隔离、文件进出、停止、删除。需要网络。 */
@RunWith(AndroidJUnit4::class)
class LinuxDeviceTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private fun log(s: String) = android.util.Log.i("LINUXTEST", s)
    private fun sh(cmd: String, s: Long = 120, cwd: String = "/root"): Pair<Int?, String> { val j = LinuxBox.run(c, cmd, cwd, "test"); if (!j.done.await(s, TimeUnit.SECONDS)) { LinuxBox.kill(j); j.done.await(5, TimeUnit.SECONDS); fail("超时：$cmd\n" + j.text().takeLast(1500)) }; val t = j.text().trim(); log("$cmd -> ${j.exit} ${t.takeLast(300)}"); return j.exit to t }

    @Test fun theWholeLife() {
        val t0 = System.currentTimeMillis(); LinuxBox.refresh(c); assertEquals(LinuxBox.Phase.ABSENT, LinuxBox.phase)
        LinuxBox.install(c); var tries = 0
        while (true) { Thread.sleep(1000); if (!LinuxBox.busy) { if (LinuxBox.ready(c)) break; log("重试：" + LinuxBox.note); assertTrue("装不上：" + LinuxBox.note, ++tries < 4); LinuxBox.install(c) }; assertTrue("安装超时：" + LinuxBox.phase + LinuxBox.note, System.currentTimeMillis() - t0 < 12 * 60_000) }
        log("安装用时 ${(System.currentTimeMillis() - t0) / 1000} 秒，占用 ${LinuxBox.size(c) shr 20} MB"); assertEquals(LinuxBox.Phase.READY, LinuxBox.phase)

        assertEquals(0 to "root", sh("whoami")); assertEquals(0 to "你好 3", sh("python3 -c 'print(\"你好\", 1+2)'")); assertEquals(3, sh("exit 3").first); assertEquals(66, sh("true", cwd = "/没有").first); assertEquals("200", sh("curl -s -o /dev/null -w '%{http_code}' https://example.com").second)
        // 里面看到的是另一个身份，FDS 的文件和本机服务都碰不到
        val uid = sh("grep ^Uid: /proc/self/status").second.split(Regex("\\s+"))[1].toInt(); assertNotEquals(android.os.Process.myUid(), uid); assertTrue("$uid", uid in 90_000..99_999)
        val secret = File(c.filesDir, "secret.txt").apply { writeText("FDS-SECRET") }
        for (p in listOf(secret.path, "/../../../../.." + secret.path, "/proc/self/root" + secret.path)) assertFalse(sh("cat '$p'; ln -sf '$p' /tmp/l; cat /tmp/l").second.contains("FDS-SECRET"))
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { s -> assertTrue(sh("python3 -c 'import socket; socket.create_connection((\"127.0.0.1\", ${s.localPort}), 5)'").second.contains("Connection refused")) }
        assertEquals("hi", sh("python3 -c 'import socket,threading\ns=socket.socket(); s.bind((\"127.0.0.1\",0)); s.listen()\nthreading.Thread(target=lambda: s.accept()[0].send(b\"hi\")).start()\nprint(socket.create_connection(s.getsockname()).recv(9).decode())'").second)

        // 文件进出；环境里的链接带不出 FDS 的文件
        val f = File(c.cacheDir, "in").apply { deleteRecursively(); File(this, "子").mkdirs(); File(this, "子/a.txt").writeText("内容"); File(this, "big").writeBytes(ByteArray(3_000_000) { it.toByte() }) }
        assertEquals(2, LinuxBox.send(c, f, "proj", "/work").first); assertEquals("内容", sh("cat /work/proj/子/a.txt").second); sh("cd /work/proj && ln -s ${secret.path} leak && echo 好 > new.txt")
        val out = File(c.cacheDir, "out").apply { deleteRecursively(); mkdirs() }; val got = LinuxBox.fetch(c, "/work/proj", out, 50_000_000); assertEquals(1, got.skipped); assertArrayEquals(File(f, "big").readBytes(), File(out, "proj/big").readBytes()); assertEquals("好\n", File(out, "proj/new.txt").readText()); assertFalse(File(out, "proj/leak").exists())
        try { LinuxBox.fetch(c, "/没有", File(c.cacheDir, "o2").apply { deleteRecursively(); mkdirs() }, 1000); fail("应当失败") } catch (e: java.io.IOException) { log("没有的文件：" + e.message) }

        // 输入、停止、并行
        val j = LinuxBox.run(c, "read x; echo 收到 \$x; sleep 300", "/root", "test"); assertTrue(j.say("你好")); val end = System.currentTimeMillis() + 10_000; while ("收到 你好" !in j.text() && System.currentTimeMillis() < end) Thread.sleep(100); assertTrue(j.text(), "收到 你好" in j.text()); assertTrue(j.running); LinuxBox.kill(j); assertTrue(j.done.await(6, TimeUnit.SECONDS))
        val many = (1..6).map { LinuxBox.run(c, "sleep 1; echo $it", "/root", "test") }; many.forEachIndexed { n, x -> assertTrue(x.done.await(20, TimeUnit.SECONDS)); assertEquals("${n + 1}", x.text().trim()) }
        sh("true"); assertEquals("/work", LinuxBox.run(c, LinuxBox.session("cd /work"), "/root", "test").let { it.done.await(10, TimeUnit.SECONDS); LinuxBox.run(c, LinuxBox.session("pwd"), "/root", "test") }.let { it.done.await(10, TimeUnit.SECONDS); it.text().trim() })

        // 环境停掉以后，再用会自己起来
        val k = LinuxBox.run(c, "sleep 300", "/root", "test"); LinuxBox.stop(); assertTrue(k.done.await(10, TimeUnit.SECONDS)); assertNotNull(k.trouble); assertEquals(0 to "又好了", sh("echo 又好了"))
        // 添加安装包工具，改一个安装包再签名
        val add = LinuxBox.add(c, LinuxBox.Pack.APK); assertTrue(add.done.await(9, TimeUnit.MINUTES)); assertEquals(add.text().takeLast(1500), 0, add.exit); log("安装包工具后占用 ${LinuxBox.size(c) shr 20} MB")
        LinuxBox.send(c, File(InstrumentationRegistry.getInstrumentation().context.packageCodePath), "t.apk", "/work")
        val r = sh("cd /work && apktool d -s -f t.apk -o t > /dev/null && apktool b --use-aapt2 t -o n.apk > /dev/null && keytool -genkeypair -keystore k -storepass testtest -alias a -keyalg RSA -validity 9 -dname CN=test 2> /dev/null && zipalign -f 4 n.apk a.apk && apksigner sign --ks k --ks-pass pass:testtest --out done.apk a.apk && apksigner verify --print-certs done.apk | head -1", 400); assertEquals(r.second, 0, r.first); assertTrue(r.second, "CN=test" in r.second)

        LinuxBox.remove(c); val w = System.currentTimeMillis() + 120_000; while ((LinuxBox.busy || LinuxBox.phase != LinuxBox.Phase.ABSENT) && System.currentTimeMillis() < w) Thread.sleep(300)
        assertEquals(LinuxBox.note, LinuxBox.Phase.ABSENT, LinuxBox.phase); assertFalse(File(c.filesDir, "linux").exists()); assertEquals("FDS-SECRET", secret.readText()); secret.delete()
    }
}
