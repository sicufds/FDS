package app.fds

import android.content.Context
import app.fds.update.PairRelease
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 停在这个页面时，隔这么久自动再查一次。 */
private const val RECHECK_MS = 30 * 60_000L

/**
 * 「本机」页里的更新卡片：进来时自动查，停着不动也会定期再查；任何状态下都能重新检查和取消。
 * 点下载前先核对一次有没有更新的，避免装上早先查到的旧版本。
 */
@Suppress("DEPRECATION")
@Composable
fun UpdateCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val current = "当前版本 " + Updater.localVersion(context)
    var info by remember { mutableStateOf<Updater.Info?>(null) }
    var status by remember { mutableStateOf(current) }
    /** 已经在下载或下好时，检查结果写在这里。 */
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var lastTry by remember { mutableStateOf(prefs.getLong("update_checked", 0L)) }
    var dl by remember { mutableStateOf<Updater.Progress?>(null) }
    var waitingPerm by remember { mutableStateOf<Updater.Info?>(null) }

    fun check(manual: Boolean) {
        if (busy) return
        busy = true
        lastTry = System.currentTimeMillis()
        if (manual) { status = "正在检查…"; note = "正在检查…" }
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Updater.check(context) }
                prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply()
                info = r
                status = if (r == null) "已是最新版（" + Updater.localVersion(context) + "）" else "发现新版本 " + r.version
                val have = dl?.version
                note = if (have != null && manual && (r == null || !Updater.isNewer(r.version, have))) "没有高于 $have 的版本。" else ""
            } catch (e: Exception) {
                if (manual) { status = e.message ?: "检查失败，请稍后重试。"; note = status }
            } finally { busy = false }
        }
    }

    /** 下载前先看一眼有没有更新的；六秒内查不到就按已知的下。 */
    fun download(known: Updater.Info) {
        if (busy) return
        busy = true
        status = "正在核对最新版本…"
        note = status
        scope.launch {
            try {
                val job = scope.async(Dispatchers.IO) { try { Updater.check(context) } catch (_: Exception) { null } }
                val pick = Updater.newest(known, withTimeoutOrNull(6_000) { job.await() })
                info = pick
                status = "发现新版本 " + pick.version
                val old = dl?.version
                withContext(Dispatchers.IO) {
                    if (old != null && old != pick.version) Updater.discard(context)
                    Updater.startDownload(context, pick)
                    dl = Updater.progress(context)
                }
                note = if (pick.version != known.version) "已有更新的 " + pick.version + "，直接下载该版本。" else ""
            } finally { busy = false }
        }
    }

    fun start(known: Updater.Info) {
        if (context.packageManager.canRequestPackageInstalls()) download(known)
        else {
            // 先去开“允许安装”，开好回来自动开始下载，免得下完再发现没权限。
            waitingPerm = known
            Updater.requestInstallPermission(context)
        }
    }

    fun cancel() {
        waitingPerm = null
        info = null
        note = ""
        status = current
        scope.launch {
            withContext(Dispatchers.IO) { Updater.discard(context) }
            dl = null
        }
    }

    // 每秒看一眼下载进度；下载本身交给系统，在后台进行，这里离开再回来也能接上。
    LaunchedEffect(Unit) {
        while (true) {
            dl = withContext(Dispatchers.IO) { Updater.progress(context) }
            val w = waitingPerm
            if (w != null && !busy && context.packageManager.canRequestPackageInstalls()) {
                waitingPerm = null
                download(w)
            }
            if (!busy && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                System.currentTimeMillis() - lastTry > RECHECK_MS) check(false)
            delay(1000)
        }
    }

    val confirm = rememberConfirm()
    @Composable fun Links(cancelText: String, got: Long = 0) = Row {
        TextButton(enabled = !busy, onClick = { check(true) }) { Text("重新检查") }
        TextButton(onClick = { if (got <= 0) cancel() else confirm.ask("$cancelText？", "已下载的 " + StorageUsage.human(got) + " 将一并删除，更新时需重新下载。") { cancel() } }) { Text(cancelText) }
    }
    fun later(go: Boolean) { scope.launch { withContext(Dispatchers.IO) { if (go) Updater.proceed(context) else Updater.pause(context); dl = Updater.progress(context) } } }

    // 没有新版本、也没在下载：只占一行，点一下就检查
    if (!BuildConfig.FDS_WORKER_PRODUCTION && dl == null && info == null && waitingPerm == null) {
        val short = status == current || status.length <= 12
        SkinLink("检查更新", note = if (short) "" else status, value = if (!short) "" else if (status == current) "当前 " + Updater.localVersion(context) else status, icon = Glyph.up, first = true) { check(true) }
        return
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("检查更新", style = MaterialTheme.typography.titleMedium)
        SecureComponentSection()
        if (BuildConfig.FDS_WORKER_PRODUCTION) return@Column   // 签名版：FDS 自身只走配对更新，旧更新入口不显示
        val d = dl
        val i = info
        val w = waitingPerm
        if (w != null) {
            Text("请在已打开的设置页中允许 FDS 安装应用，返回后将自动开始下载。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { cancel() }) { Text("取消") }
        } else if (d != null) {
            val newer = i?.takeIf { Updater.isNewer(it.version, d.version) }
            @Composable fun Switch() {
                if (newer == null) return
                Text("已有更新的版本 " + newer.version + "。", style = MaterialTheme.typography.bodyMedium)
                Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { start(newer) }) { Text("改为下载 " + newer.version) }
            }
            when (d.state) {
                1 -> {
                    Text("正在后台下载 " + d.version + "：" + d.percent + "%", style = MaterialTheme.typography.bodyMedium)
                    Text("可离开本页，下载进度在通知栏显示。", style = MaterialTheme.typography.bodySmall)
                    if (d.message.isNotBlank()) Text("网络不稳定，正在自动重试（" + d.message + "）", style = MaterialTheme.typography.bodySmall)
                    Switch()
                    if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { later(false) }) { Text("暂停下载") }
                    Links("删除下载", maxOf(1L, d.done))
                }
                2 -> {
                    Text(d.version + " 已下载，可随时安装。", style = MaterialTheme.typography.bodyMedium)
                    Switch()
                    if (newer == null) Button(modifier = Modifier.fillMaxWidth(), onClick = {
                        Updater.confirmUpdate(context, d.version) { note = it }
                    }) { Text("安装 " + d.version) }
                    else OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                        Updater.confirmUpdate(context, d.version) { note = it }
                    }) { Text("仍安装 " + d.version) }
                    if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall)
                    Links("删除安装包", d.done)
                }
                4 -> {
                    Text(d.version + " 已暂停，已下载 " + StorageUsage.human(d.done) + (if (d.total > 0) "（" + d.percent + "%）" else ""), style = MaterialTheme.typography.bodyMedium)
                    Button(modifier = Modifier.fillMaxWidth(), onClick = { later(true) }) { Text("继续下载") }
                    Switch()
                    Links("删除下载", d.done)
                }
                else -> {
                    Text("下载失败" + (if (d.message.isNotBlank()) "：" + d.message else "，可能是网络中断。"), style = MaterialTheme.typography.bodyMedium)
                    Button(modifier = Modifier.fillMaxWidth(), onClick = { later(true) }) { Text(if (d.done > 0) "继续下载 " + d.version + "（已下载 " + StorageUsage.human(d.done) + "）" else "重新下载 " + d.version) }
                    Switch()
                    if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall)
                    Links("删除下载", d.done)
                }
            }
        } else {
            Text(status, style = MaterialTheme.typography.bodyMedium)
            if (i != null) {
                if (i.notes.isNotBlank()) Text(i.notes.take(500), style = MaterialTheme.typography.bodySmall)
                Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { start(i) }) { Text("下载并安装 " + i.version) }
                Links("暂不更新")
            } else {
                Button(enabled = !busy, onClick = { check(true) }) { Text("检查更新") }
            }
        }
    }
}

/**
 * 签名版（桥接/正式）唯一的更新入口：组件状态、检查签名配对更新、展示两包版本与大小、明确确认后安装；
 * 安装未核实时显示等待/放弃/解除，记录损坏时可重建。取消/失败不恢复旧执行方式。
 */
@Composable
private fun SecureComponentSection() {
    // 公测单包不分发独立安全组件：不显示组件状态和配对更新
    if (!BuildConfig.FDS_WORKER_PRODUCTION || BuildConfig.FDS_PUBLIC_BETA) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(app.fds.update.SecureComponent.State.NOT_REQUIRED) }
    var record by remember { mutableStateOf<java.util.Properties?>(null) }
    var damage by remember { mutableStateOf<ByteArray?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<app.fds.update.PairUpdater.Plan?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) {
                state = app.fds.update.SecureComponent.state(context)
                try {
                    record = app.fds.update.PairUpdater.pending(context)
                    damage = null
                    unreadable = false
                } catch (e: app.fds.update.PairUpdater.StateCorrupt) {
                    record = null
                    damage = e.original
                    unreadable = false
                } catch (_: Exception) {
                    unreadable = true
                    record = null
                    damage = null
                }
            }
            delay(3000)
        }
    }
    fun run(block: () -> String) {
        busy = true
        scope.launch { msg = try { withContext(Dispatchers.IO) { block() } } catch (e: Exception) { e.message ?: "操作失败" }; busy = false }
    }
    Text(app.fds.update.SecureComponent.label(state), style = MaterialTheme.typography.bodyMedium)
    var consent by remember { mutableStateOf(app.fds.update.SecureComponent.workerConsent(context)) }
    if (state == app.fds.update.SecureComponent.State.READY) {
        Text(if (consent) "本次运行已允许（重启 FDS 后需重新允许）：「文件管理」中已授权的文件夹可由安全执行组件处理（组件不联网，仅生成变更清单，实际改动仍需您批准）。"
             else "未允许：AI 整理文件等功能需由安全执行组件处理「文件管理」中已授权的文件夹。组件不联网，实际改动仍需您批准。",
             style = MaterialTheme.typography.bodySmall)
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            if (consent) {   // 撤销是收紧权限，不需要验证
                msg = try { app.fds.update.SecureComponent.revokeWorker(context); "" } catch (e: Exception) { e.message ?: "操作失败" }
                consent = app.fds.update.SecureComponent.workerConsent(context)
            } else {
                val expected = app.fds.update.SecureComponent.consentSnapshot()
                app.fds.update.SensitiveConfirm.request(context, "允许安全执行组件处理", "本次运行期间，安全执行组件可读取「文件管理」中已授权的文件夹。组件不联网，实际改动仍需您批准。",
                { app.fds.update.SecureComponent.allowWorker(context, expected); "已允许（仅对此后开始的任务生效）" }) {
                msg = it; consent = app.fds.update.SecureComponent.workerConsent(context) }
            }
        }) { Text(if (consent) "撤销允许" else "本次运行允许安全执行组件处理") }
    }
    if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall)
    val observed = record
    val ps = observed?.getProperty("pending.status")
    val tx = observed?.getProperty("pending.tx")
    val original = damage
    val p = plan
    when {
        unreadable -> Text("无法读取更新记录，更新已停止，请稍后重试")
        original != null -> {
            Text("更新记录损坏，任务已暂停。重建将以当前已安装版本作为防降级下限，此前记录的下限将丢失。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { app.fds.update.SensitiveConfirm.request(context, "重建更新记录", "将以当前已安装版本作为防降级下限，此前记录的下限将丢失。",
                { app.fds.update.PairUpdater.rebuildState(context, original) }) { msg = it } }) { Text("确认重建更新记录") }
        }
        ps == "unknown" -> {
            Text("上次安装结果与预期不一致，任务已暂停。请在系统「应用管理」中核对 FDS 和安全执行组件的版本。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { app.fds.update.SensitiveConfirm.request(context, "解除「结果不明」", "本次安装结果不会记为成功，仅解除暂停。请确认已核对两个程序的版本。",
                { app.fds.update.PairUpdater.acknowledgeUnknown(context, tx); "已解除，本次结果未记为成功" }) { msg = it } }) { Text("已核对，解除") }
            // 系统里还有没结束的安装时，上面的「解除」不会成功，先在这里放弃它
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { run { app.fds.update.PairUpdater.abandon(context, tx).ifEmpty { "已放弃未结束的安装" } } }) { Text("放弃未结束的安装") }
        }
        ps != null -> {
            Text("正在安装更新，任务已暂停。如未出现系统弹窗，可放弃本次安装。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { run { app.fds.update.PairUpdater.reconcile(context).ifEmpty { "已核实" } } }) { Text("重新核实") }
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { run { app.fds.update.PairUpdater.abandon(context, tx) } }) { Text("放弃本次安装") }
        }
        p != null -> {
            Text(p.summary(), style = MaterialTheme.typography.bodySmall)
            Text("安装时将先停止正在运行的任务，安装核对完成前无法开始新任务。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                plan = null
                app.fds.update.SensitiveConfirm.request(app.fds.update.SensitivePolicy.OPTIONAL, context, "确认安装更新", p.summary() + "\n安装时将先停止正在运行的任务。",
                    { app.fds.update.PairUpdater.install(context, p); "已提交系统安装，请在系统弹窗中确认。" }) {
                    msg = it
                    scope.launch(Dispatchers.IO) { app.fds.update.PairUpdater.discard(p) }
                }
            }) { Text("确认安装") }
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                plan = null
                scope.launch(Dispatchers.IO) { app.fds.update.PairUpdater.discard(p) }
                msg = "已取消"
            }) { Text("取消") }
        }
        else -> {
            for (channel in listOf(PairRelease.Channel.STABLE, PairRelease.Channel.PREVIEW)) {
                val preview = channel == PairRelease.Channel.PREVIEW
                Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                    if (busy) return@Button
                    msg = "正在查找并核对…"
                    busy = true
                    scope.launch {
                        msg = try {
                            val m = withContext(Dispatchers.IO) { app.fds.update.PairUpdater.check(context, channel) }
                            if (m == null) {
                                if (preview) "没有可用的已签名预览版。" else "没有可用的已签名稳定版。"
                            } else {
                                plan = withContext(Dispatchers.IO) { app.fds.update.PairUpdater.prepare(context, m) }
                                "已下载并核对签名和身份，请确认以下内容。"
                            }
                        } catch (e: Exception) { e.message ?: "操作失败，请稍后重试" }
                        busy = false
                    }
                }) { Text(if (preview) "单次检查预览版（测试用）" else when (state) {
                    app.fds.update.SecureComponent.State.MISSING -> "安装安全执行组件"
                    app.fds.update.SecureComponent.State.INVALID -> "修复安全执行组件"
                    else -> "检查 FDS 和组件更新"
                }) }
            }
        }
    }
}

/**
 * 「核实未完成的文件操作」：只在本机界面由用户确认（AI 和远程都调不到）。
 * 展示原计划和现在源/目标是否存在；确认只追加一条核对记录，不重试、不删除、不补偿。
 */
@Composable
internal fun UnresolvedFileOpsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<app.fds.update.JournalScan.Item>>(emptyList()) }
    var msg by remember { mutableStateOf("") }
    fun reload() { scope.launch { items = withContext(Dispatchers.IO) {
        try { app.fds.update.JournalScan.unresolved(app.fds.core.kernel.fs.FsProgram.txDir(context)) } catch (e: Exception) { msg = "无法读取操作记录，文件执行和安装继续暂停"; emptyList() } } } }
    LaunchedEffect(Unit) { while (true) { reload(); delay(5000) } }
    if (items.isEmpty()) { if (msg.isNotBlank()) Text(msg); return }
    // 要你处理的事放在「本机」最上面，用醒目的底色
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("待处理事项", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
    val journals = items.count { it.i < 0 }
    val summary = if (journals == 0) "有 ${items.size} 条文件操作结果不明。涉及的文件夹和安装更新已暂停。"
        else if (journals == items.size) "有 ${journals} 份记录无法核实。文件变更和安装更新已暂停。"
        else "有 ${journals} 份记录无法核实，另有 ${items.size - journals} 条待核对操作。文件变更和安装更新已暂停。"
    Text(summary,
        style = MaterialTheme.typography.bodyMedium)
    if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall)
    val root = try { app.fds.tools.files.FsGuard.root() } catch (e: Exception) { null }
    fun state(p: String) = if (p.isEmpty() || root == null) "" else if (java.io.File(root, p).exists()) "（现在存在）" else "（现在不存在）"
    for (it in items.take(10)) {
        val desc = if (it.i < 0) "记录需要核对：" + (it.journal?.name ?: "")
            else "原计划：" + it.op + " " + it.path + state(it.path) + (if (it.to.isNotEmpty()) " → " + it.to + state(it.to) else "")
        Text(desc, style = MaterialTheme.typography.bodySmall)
        if (it.state == "unreadable") {
            Text("该记录当前无法读取（" + it.path + "），继续暂停。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), onClick = { msg = ""; reload() }) { Text("重新读取") }
            continue
        }
        if (it.state == "corrupt") {
            Text(it.to + " 字节 · 摘要 " + it.snapshot.take(12) + " · " + it.path +
                " · 时间 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(it.journal?.lastModified() ?: 0L)),
                style = MaterialTheme.typography.bodySmall)
            RepairCorruptRow(it) { m -> msg = m; reload() }
            continue
        }
        Text("清单 " + it.fingerprint.take(12) + " · 第 " + (it.i + 1) + " 条")
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            app.fds.update.SensitiveConfirm.request(context, "确认已核对该条记录", desc + "\n仅记录您的核对结果，不代表操作成功，不会重试或补救。", {
                try { val fdsApp = context.applicationContext as app.fds.FdsApp
                    fdsApp.runner.stopAll()
                    check(app.fds.update.UpgradeGate.awaitIdle(30_000L)) { "当前任务仍未结束" }
                    app.fds.update.UpgradeGate.review(it); "已记录核对结果（不代表操作成功）" }
                catch (e: Exception) { "记录失败，结果仍不明：" + (e.message ?: "") }
            }) { m -> msg = m; reload() }
        }) { Text("已核对该条记录") }
    }
    }
    }
}

/**
 * 损坏记录的专用入口（只在本机界面，没有工具/远程入口）：预览拿一次性票据 → 默认取消的二次确认 →
 * 停任务并等真实退出 → 独占写入归档和接管凭证。不重放、不补偿、不恢复授权，不算成功。
 */
@Composable
private fun RepairCorruptRow(item: app.fds.update.JournalScan.Item, done: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ticket by remember(item.journal?.name, item.snapshot) { mutableStateOf<app.fds.update.JournalScan.RepairTicket?>(null) }
    var busy by remember { mutableStateOf(false) }
    val t = ticket
    androidx.compose.runtime.DisposableEffect(t) {
        onDispose { if (t != null) app.fds.update.JournalScan.cancelPreview(t) }
    }
    if (t == null) {
        Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
            ticket = try { app.fds.update.JournalScan.preview(app.fds.core.kernel.fs.FsProgram.txDir(context), item) }
                catch (e: Exception) { done(e.message ?: "无法预览"); null }
        }) { Text("查看并处理损坏的记录") }
        return
    }
    Text(if (t.review != null) "该记录缺少开头和逐项撤回凭据。可在下一页查看清单，取消后核对文件。仅查看不会解除暂停。"
        else "无法可靠列出完整清单。请先核对文件，无法确认时请取消并保持暂停。",
        style = MaterialTheme.typography.bodyMedium)
    Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
        app.fds.update.JournalScan.cancelPreview(t); ticket = null; done("已取消")
    }) { Text("取消") }
    app.fds.OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
        busy = true
        app.fds.update.SensitiveConfirm.request(context, "保留原件并接管未核实结果", t.confirmationBody(), {
            try {
                val fa = context.applicationContext as app.fds.FdsApp
                fa.runner.stopAll()
                check(app.fds.update.UpgradeGate.awaitIdle(30_000L)) { "当前任务仍未结束" }
                app.fds.update.UpgradeGate.repair(t)
                "已保留原件并记录接管：该记录的结果仍不明确，且不能据此撤回"
            } catch (e: Exception) { "操作失败，继续暂停：" + (e.message ?: "") }
        }) { m -> app.fds.update.JournalScan.cancelPreview(t); ticket = null; busy = false; done(m) }
    }) { Text(if (t.review != null) "查看清单并决定是否接管" else "保留原件并接管未核实结果") }
}
