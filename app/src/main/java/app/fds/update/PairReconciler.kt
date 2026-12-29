package app.fds.update

import java.util.Properties

/** 升级闸门的窄接口（生产固定为 UpgradeGate，测试用独立实例）。 */
internal interface GatePort { val closed: Boolean; fun open() }

/**
 * 配对更新恢复决策：生产 PairUpdater.reconcile 与 T14 重启断点测试共用同一份逻辑（不另写模拟恢复器）。
 * 只看已落盘状态、系统会话表和已装包；写入失败就抛出，待定保留、闸门不开。
 */
internal class PairReconciler(private val installer: InstallerPort, private val state: UpdateStateStore,
                              private val installed: InstalledPackages, private val identityOk: () -> Boolean,
                              private val gate: GatePort, private val onCleared: () -> Unit = {}) {
    private fun high(p: Properties, k: String) = p.getProperty("high.$k")?.toLong() ?: 0L

    private fun clearPending(p: Properties) {
        p.stringPropertyNames().filter { it.startsWith("pending.") }.forEach { p.remove(it) }
        state.replace(p)
        onCleared()
        gate.open()
    }

    fun run(): String {
        val p = state.read()
        if (p.getProperty("pending.tx") == null) {
            val own = installer.ownSessions()
            if (own.isNotEmpty() && !PairTransaction.cleanup(installer, own.toList())) return "有遗留的安装会话清理不掉，任务保持暂停"
            if (gate.closed) gate.open()
            return ""
        }
        val status = p.getProperty("pending.status")
        val ids = p.getProperty("pending.sessions").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
        if (status == "preparing") {
            // 从未提交：清掉记录的和未记录的全部自有会话，复查无残留才清待定
            if (!PairTransaction.cleanup(installer, ids)) return "上次未完成的安装会话无法清理，任务保持暂停"
            clearPending(p)
            return "上次安装未提交，已清理"
        }
        val sid = p.getProperty("pending.session")?.toIntOrNull() ?: return "更新记录不完整，任务保持暂停"
        // committing / unknown：会话还在就等，不重提、不推断
        val own = installer.ownSessions()
        if (sid in own) return "正在安装，等系统完成或在系统弹窗里确认"
        if (own.isNotEmpty()) return "仍有安装会话未结束，任务保持暂停"
        val now = installed.snapshot()
        val target = Recovery.Pair2(Recovery.Snap.parse(p.getProperty("pending.target.host")), Recovery.Snap.parse(p.getProperty("pending.target.worker")))
        val base = Recovery.Pair2(Recovery.Snap.parse(p.getProperty("pending.base.host")), Recovery.Snap.parse(p.getProperty("pending.base.worker")))
        val ch = p.getProperty("pending.channel"); val seq = p.getProperty("pending.sequence").toLong()
        val k = "floor.$ch."
        val oldSeq = p.getProperty(k + "sequence")?.toLong() ?: 0L
        val floorConflict = seq < oldSeq || (seq == oldSeq && p.getProperty(k + "digest") != null && p.getProperty(k + "digest") != p.getProperty("pending.digest"))
        return when (Recovery.classify(target, base, now, identityOk(), floorConflict)) {
            Recovery.Result.SUCCESS -> {
                p.setProperty(k + "sequence", seq.toString()); p.setProperty(k + "digest", p.getProperty("pending.digest"))
                p.setProperty(k + "host", maxOf(target.host.version, p.getProperty(k + "host")?.toLong() ?: 0L).toString())
                p.setProperty(k + "worker", maxOf(target.worker.version, p.getProperty(k + "worker")?.toLong() ?: 0L).toString())
                p.setProperty("high.host", maxOf(high(p, "host"), now.host.version).toString())
                p.setProperty("high.worker", maxOf(high(p, "worker"), now.worker.version).toString())
                clearPending(p)
                "更新已安装并核对完成"
            }
            Recovery.Result.CANCELLED -> { clearPending(p); "这次安装未完成（取消或失败），两个程序都和安装前一样" }
            Recovery.Result.UNKNOWN -> {
                p.setProperty("pending.status", "unknown"); state.replace(p)
                "安装结果和预期不一致，任务已暂停。请核对后点击「我已核对，解除」"
            }
        }
    }
}
