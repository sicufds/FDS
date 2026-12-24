package app.fds

import app.fds.core.isolation.BridgeLocalControl
import app.fds.core.isolation.EmbeddedShellStartup
import java.util.concurrent.Executors

/**
 * 界面到 BridgeLocalControl 的唯一入口。只给本机界面用，不注册成工具，不接 Relay。
 * 单线程依次执行：密钥操作可能要几秒，不能放主线程；开始、取消、清除的先后也不能乱。
 */
internal object BridgeControls {
    /** GPT 的无线配对适配器完成并通过验证后才改成 true。 */
    const val WIRED = BridgePairingBackend.enabled

    /**
     * 配对适配器在这里接收提交，由它调用 BridgeLocalControl.exchange()。必须立即返回，不能在这里做 IO。
     * 界面不调用 exchange，也不判断成功；没有适配器就不提交。
     */
    private val worker = BridgePairingBackend.worker
    val wired: Boolean get() = WIRED && worker != null

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "fds-bridge-ui").also { it.isDaemon = true } }
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private fun <T> run(work: () -> T, done: (Result<T>) -> Unit) = io.execute {
        val r = runCatching(work)
        main.post { done(r) }
    }

    fun snapshot(done: (EmbeddedShellStartup.Snapshot?) -> Unit) =
        run({ BridgeLocalControl.snapshot() }) { done(it.getOrNull()) }

    fun begin(done: (Boolean) -> Unit) = run({ wired && BridgeLocalControl.beginFromUser() }) { done(it.getOrDefault(false)) }

    fun cancel(done: (Boolean) -> Unit = {}) = run({ BridgeLocalControl.cancelFromUser() }) { done(it.isSuccess) }

    /** 接管 code；无论结果如何调用方都不能再用它。 */
    fun submit(port: Int, code: CharArray, done: (Boolean) -> Unit) = run({
        val target = if (wired) worker else null
        if (target == null) { code.fill('\u0000'); false } else {
            val item = BridgeLocalControl.submitFromUser(port, code)
            if (item == null) false else try { target(item); true } catch (e: Throwable) {
                BridgeLocalControl.cancelFromUser()
                throw e
            }
        }
    }) { done(it.getOrDefault(false)) }

    /** 阻塞调用，只能在后台线程用。排在同一队列里，避免和开始、提交交错。 */
    fun forgetBlocking(): String = try {
        io.submit { BridgeLocalControl.forgetFromUser() }.get()
        "本机凭据已删除。系统无线调试中的配对记录不会随之移除，请在系统设置中自行删除。"
    } catch (_: Exception) { "未能确认本机凭据已删除，启动器已停用，请重试。" }
}
