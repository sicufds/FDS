package app.fds.core.isolation

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.TaskFixture
import app.fds.workerprotocol.WorkerIdentity
import app.fds.core.kernel.grant.Grants
import java.util.concurrent.atomic.AtomicReference
import app.fds.FdsApp
import app.fds.core.ai.ChatBackend
import app.fds.tools.files.FsGuard
import app.fds.update.SecureComponent
import app.fds.update.UpgradeGate
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T19（GPT DESIGN-aed45a3 第 3 项）：走真实 AgentRunner.start → taskScope → Grants → AgentLoop v3 →
 * FsProgram.dryRun → 独立 worker。只替换模型回复（固定程序），不直接构造已授权句柄。
 * 按程序输出里的唯一标记断言有没有读到数据。
 */
@RunWith(AndroidJUnit4::class)
class RealTaskGrantTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as FdsApp
    private fun shell(c: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(c)).bufferedReader().use { it.readText() }

    // A read-only program delivers its output to the next model turn, not the final UI.
    private val delivered = StringBuffer()
    private val previewAtModel = AtomicReference<Boolean?>(null)
    private val marker = "MARK-" + UUID.randomUUID().toString().take(8)
    private val dirA = File(FsGuard.root(), "Download/fds-t19-" + UUID.randomUUID().toString().take(8))
    private var restoreOp: String? = null
    private var oldMode: String? = null
    private var oldFolders: Set<String>? = null

    private fun program(): String {
        val code = """
from phone import files
import fds
try:
    print("GOT:" + files.path("Download/${dirA.name}/in.txt").read_text())
except Exception as e:
    print("READFAIL")
try:
    fds.call("__fs_stat", path="Documents")
    print("B-LEAK")
except Exception as e:
    print("B-REFUSED")
""".trimStart()
        val env = buildJsonObject { put("kind", "program"); put("summary", "测试读取"); put("code", code) }
        return "<fds_plan>" + env.toString() + "</fds_plan>"
    }

    @Before fun setUp() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        TaskFixture.rejectPin = false
        val prefs = FsGuard.prefs(context)
        oldMode = prefs.getString("files_mode", null); oldFolders = prefs.getStringSet("files_dirs", null)?.toSet()
        if (!FsGuard.hasAllFilesPermission()) {
            val current = shell("appops get --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE")
            val mode = Regex("""MANAGE_EXTERNAL_STORAGE:\s*(default|ignore|deny|allow|foreground)\b""")
                .find(current)?.groupValues?.get(1)
            restoreOp = mode ?: if (current.contains("No operations") || current.contains("Default mode:"))
                "default" else error("无法读取测试包原有 app-op")
            shell("appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow")
            check(FsGuard.hasAllFilesPermission())
        }
        assertTrue(prefs.edit().putString("files_mode", "folders").putStringSet("files_dirs", setOf("Download")).commit())
        assertTrue(dirA.mkdirs() || dirA.isDirectory)
        File(dirA, "in.txt").writeText(marker)
        assertTrue("测试组件身份无效", TaskFixture.workerReady(context))
        TaskFixture.backend = { object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                val handle = requireNotNull(Grants.current)
                previewAtModel.compareAndSet(null, Grants.store.previewLive(handle))
                for (item in messages) {
                    val msg = item as? JsonObject ?: continue
                    if ((msg["role"] as? JsonPrimitive)?.content !in setOf("user", "tool")) continue
                    val body = (msg["content"] as? JsonPrimitive)?.content ?: continue
                    delivered.append(body).append('\n')
                }
                val reply = if (delivered.contains("没有改动任何文件。输出")) "预演结束" else program()
                return buildJsonObject { put("role", "assistant"); put("content", reply) }
            }
        } }
    }

    @After fun tearDown() {
        if (context.packageName != WorkerIdentity.HOST_TEST) return
        TaskFixture.backend = null
        TaskFixture.rejectPin = false
        try {
            SecureComponent.revokeWorker(context)
            dirA.deleteRecursively()
            val e = FsGuard.prefs(context).edit()
            if (oldMode == null) e.remove("files_mode") else e.putString("files_mode", oldMode)
            if (oldFolders == null) e.remove("files_dirs") else e.putStringSet("files_dirs", oldFolders)
            check(e.commit())
        } finally {
            restoreOp?.let {
                shell("appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE $it")
                check(!FsGuard.hasAllFilesPermission())
            }
        }
    }

    private fun runTask(expectPreview: Boolean = false): String {
        val done = CountDownLatch(1); var out = ""
        val events = StringBuilder()
        instrumentation.runOnMainSync {
            assertTrue("真实任务没有启动", app.runner.start("把下载文件夹里的测试文件整理一下，按类型分类", { events.append(it).append('\n') }) { out = it; done.countDown() })
        }
        assertTrue("任务没结束", done.await(150, TimeUnit.SECONDS))
        assertTrue("任务线程没有退出", UpgradeGate.awaitIdle(30000))
        assertEquals("未到达固定模型或实际任务权限错误", expectPreview, previewAtModel.get())
        return out + "\n" + events + "\n" + delivered
    }

    @Test fun t15RunnerCancelReportsStopButCannotReleaseBlockedBackend() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val count = java.util.concurrent.atomic.AtomicInteger()
        TaskFixture.backend = { object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                entered.countDown()
                check(release.await(30,TimeUnit.SECONDS))
                return buildJsonObject { put("role","assistant"); put("content","finished") }
            }
        } }
        assertTrue(UpgradeGate.awaitIdle(5000))
        try {
            instrumentation.runOnMainSync {
                assertTrue(app.runner.start("把下载文件夹里的测试文件整理一下，按类型分类", {}) {
                    count.incrementAndGet()
                    done.countDown()
                })
            }
            assertTrue("未进入固定后端",entered.await(30,TimeUnit.SECONDS))
            instrumentation.runOnMainSync { app.runner.cancel() }
            assertTrue(done.await(5,TimeUnit.SECONDS))
            assertTrue(UpgradeGate.active() > 0)
            assertFalse(UpgradeGate.awaitIdle(0))
        } finally {
            release.countDown()
            assertTrue(UpgradeGate.awaitIdle(30000))
        }
        assertEquals(1,count.get())
    }

    @Test fun t19RevokeAfterReadBeforeBinderReply() {
        SecureComponent.allowWorker(context, SecureComponent.consentSnapshot())
        val barrier = TaskFixture.ReadBarrier()
        val done = CountDownLatch(1)
        val output = StringBuffer()
        TaskFixture.barrier = barrier
        try {
            instrumentation.runOnMainSync {
                assertTrue(app.runner.start("把下载文件夹里的测试文件整理一下，按类型分类", { output.append(it) }) {
                    output.append(it)
                    done.countDown()
                })
            }
            assertTrue("未到达非空读取回包", barrier.ready.await(30, TimeUnit.SECONDS))
            val original = requireNotNull(Grants.current)
            assertTrue(Grants.store.previewLive(original))
            instrumentation.runOnMainSync { SecureComponent.revokeWorker(context) }
            assertFalse(Grants.store.previewLive(original))
            barrier.resume.countDown()
            assertTrue("未观察到回包决定", barrier.finished.await(10, TimeUnit.SECONDS))
            assertEquals(false, barrier.copied)
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally {
            barrier.resume.countDown()
            TaskFixture.barrier = null
            assertTrue(UpgradeGate.awaitIdle(30000))
        }
        assertFalse(output.toString().contains(marker))
        assertEquals(marker, File(dirA, "in.txt").readText())
    }

    @Test fun t19RejectedIdentityWithConsentNeverGetsPreview() {
        SecureComponent.allowWorker(context, SecureComponent.consentSnapshot())
        TaskFixture.rejectPin = true
        assertFalse(TaskFixture.workerReady(context))
        val r = runTask()
        assertTrue(SecureComponent.workerConsent(context))
        assertFalse(r, r.contains(marker))
        assertFalse(r, r.contains("B-LEAK"))
    }

    @Test fun t19RevokeWhileModelRunningInvalidatesOriginalTask() {
        SecureComponent.allowWorker(context, SecureComponent.consentSnapshot())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val lateLive = AtomicReference<Boolean?>(null)
        val output = StringBuffer()
        TaskFixture.backend = { object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                val pinned = requireNotNull(Grants.current)
                check(Grants.store.previewLive(pinned))
                entered.countDown()
                check(release.await(30, TimeUnit.SECONDS))
                lateLive.set(Grants.store.previewLive(pinned))
                return buildJsonObject { put("role", "assistant"); put("content", program()) }
            }
        } }
        try {
            instrumentation.runOnMainSync {
                assertTrue(app.runner.start("把下载文件夹里的测试文件整理一下，按类型分类", { output.append(it) }) {
                    output.append(it)
                    done.countDown()
                })
            }
            assertTrue(entered.await(30, TimeUnit.SECONDS))
            val original = requireNotNull(Grants.current)
            assertTrue(Grants.store.previewLive(original))
            instrumentation.runOnMainSync { SecureComponent.revokeWorker(context) }
            assertFalse(Grants.store.previewLive(original))
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertFalse(UpgradeGate.awaitIdle(0))
            SecureComponent.allowWorker(context, SecureComponent.consentSnapshot())
            assertFalse(Grants.store.previewLive(original))
        } finally {
            release.countDown()
            assertTrue(UpgradeGate.awaitIdle(30000))
        }
        assertEquals(false, lateLive.get())
        assertFalse(output.toString().contains(marker))
    }

    @Test fun t19StaleConsentCannotReopenAfterRevoke() {
        val stale = SecureComponent.consentSnapshot()
        SecureComponent.revokeWorker(context)
        assertTrue(runCatching { SecureComponent.allowWorker(context, stale) }.isFailure)
        assertFalse(SecureComponent.workerConsent(context))
    }

    @Test fun t19ConsentOffNeverDeliversData() {
        SecureComponent.revokeWorker(context)
        val r = runTask()
        assertFalse(r, r.contains("GOT:$marker"))
        assertFalse(r, r.contains("B-LEAK"))
    }

    @Test fun t19ConsentOnReadsOnlyAllowedFolder() {
        SecureComponent.allowWorker(context, SecureComponent.consentSnapshot())
        val r = runTask(expectPreview = true)
        assertTrue(r, delivered.contains("GOT:$marker"))
        assertTrue(r, delivered.contains("B-REFUSED"))
        assertFalse(r, r.contains("B-LEAK"))
    }

    @Test fun t19RevokeAppliesToNextTask() {
        SecureComponent.allowWorker(context, SecureComponent.consentSnapshot())
        SecureComponent.revokeWorker(context)
        val r = runTask()
        assertFalse(r, r.contains("GOT:$marker"))
    }
}
