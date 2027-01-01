package app.fds.qqarchive

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.fds.update.SensitiveConfirm
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun PersonalEntry() {
    var inbox by remember { mutableStateOf(false) }
    var forward by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick = { inbox = true }) { Text("个人 QQ · 后台收发与记录") }
        TextButton(onClick = { forward = true }) { Text("转发到 QQ · 文件与附言") }
    }
    if (inbox) PersonalPanel { inbox = false }
    if (forward) PersonalShare { forward = false }
}

@Composable
private fun Info(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Option(label: String, on: Boolean, change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        Switch(checked = on, onCheckedChange = change)
    }
}

private val protectedDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
private fun PersonalPanel(close: () -> Unit) {
    val c = LocalContext.current
    val current by PersonalInbox.view.collectAsState()
    val linked = current.binding
    val state = current.state
    val version = remember(c) {
        runCatching { c.packageManager.getPackageInfo("com.tencent.mobileqq",0).let {
            "QQ ${it.versionName} · ${it.longVersionCode}"
        } }.getOrDefault("未查到 QQ 版本")
    }
    var account by remember { mutableStateOf(linked?.account.orEmpty()) }
    var peer by remember { mutableStateOf(linked?.peer.orEmpty()) }
    var group by remember { mutableStateOf(linked?.group == true) }
    var address by remember { mutableStateOf(linked?.url.orEmpty()) }
    var secret by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(linked?.history == true) }
    var allowSend by remember { mutableStateOf(false) }
    var composing by remember(linked) { mutableStateOf("") }
    var waiting by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf<PersonalBinding?>(null) }
    val alive = remember { AtomicBoolean(true) }
    DisposableEffect(Unit) { onDispose { alive.set(false) } }
    val offline = remember(account,peer,group) {
        runCatching { PersonalBinding(account,peer,group,"ws://127.0.0.1:1024/",false,false) }.getOrNull()
    }
    val reader = reading
    if (reader != null) {
        PersonalRecords(reader) { reading=null }
        return
    }

    fun confirm(title:String, info:String, work:()->String) {
        if (waiting) return
        waiting = true
        val ticket = UUID.randomUUID().toString()
        SensitiveConfirm.request(c,title,info,action = { ticket },onResult = { result ->
            if (alive.get()) {
                waiting = false
                notice = if (result != ticket) result else try { work() } catch (_: Exception) { "未能完成，请核对服务状态" }
                if (notice == "已提交核对，请查看回执") composing = ""
            }
        })
    }
    val target = linked ?: offline
    val valid = offline != null && PersonalBinding.endpoint(address) && PersonalBinding.token(secret)
    fun start() {
        if (!valid) return
        val b = PersonalBinding(account,peer,group,address,history,allowSend)
        val token = secret
        secret = ""
        val description = buildString {
            append(b.title).append("\n").append(b.url)
            append("\n仅使用已授权的本人账号服务。服务令牌将交给此地址。")
            append("\n接收该会话的双方消息并加密保存，锁屏时也可能收到消息。")
            if (history) append("\n读取最近 20 条，并允许继续向前翻页。")
            append(if (allowSend) "\n每次提交文字仍需本人核准。" else "\n本次不允许发送。")
            append("\n点击常驻通知可以停止，停止后不主动重连。")
        }
        confirm("确认后台收件",description) { PersonalInbox.begin(c,b,token) }
    }
    fun openArchive(b:PersonalBinding) {
        confirm("查看本机记录",b.title + "\n只显示已保存的记录，不访问网络。") {
            reading = b
            "已核对本机记录范围"
        }
    }

    AlertDialog(properties = protectedDialog, onDismissRequest = { if (!waiting) close() },
        title = { Text("个人 QQ · 收发与记录") },
        text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Info(version)
            Text(state.phase, color=MaterialTheme.colorScheme.primary)
            if (state.added>0 || linked!=null || state.skipped>0)
                Info("本轮入库 ${state.added} 条，含本人 ${state.mine} 条。去重或跳过 ${state.skipped} 条")
            if (state.history.isNotBlank()) Info(state.history)
            if (state.delivery.isNotBlank()) Text(state.delivery)
            if (notice.isNotBlank()) Info(notice)
            if (linked == null) {
                Text("选择一个会话", style = MaterialTheme.typography.titleMedium)
                Info("需另有你信任并授权的本机 OneBot 11 服务。安装 QQ 本身不提供此连接。仅查看本机记录时，只填双方号码即可。")
                OutlinedTextField(account, { account = it.filter { ch -> ch in '0'..'9' }.take(18) },
                    label = { Text("本人 QQ 号") }, singleLine = true,modifier=Modifier.fillMaxWidth(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                Option("群聊",group) { group=it; peer="" }
                OutlinedTextField(peer, { peer = it.filter { ch -> ch in '0'..'9' }.take(18) },
                    label = { Text(if (group) "群号" else "对方 QQ 号") }, singleLine = true,modifier=Modifier.fillMaxWidth(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            } else Text(linked.title)
            if (target!=null) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(enabled=!waiting,onClick={openArchive(target)}) { Text("本机记录") }
                if (linked==null) TextButton(enabled=!waiting,onClick={
                    confirm("清除本机记录",target.title + "\n永久清除此会话在 FDS 的本机记录，保留 QQ 内原消息。") {
                        PersonalInbox.records(c,target,false,0,true) {
                            if (alive.get()) notice=if (it==null) "清除失败，请先停止连接" else "已清除此会话的本机记录"
                        }
                        "正在清除"
                    }
                }) { Text("清除此会话",color=MaterialTheme.colorScheme.error) }
            }
            HorizontalDivider()
            if (linked == null) {
                Text("连接已授权的本机服务",style=MaterialTheme.typography.titleSmall)
                OutlinedTextField(address,{address=it.trim().take(160)},modifier=Modifier.fillMaxWidth(),
                    label={ Text("本机 WebSocket 地址") },singleLine=true,
                    placeholder={ Text("ws://127.0.0.1:端口/路径") })
                if (address.isNotBlank() && !PersonalBinding.endpoint(address)) Info("限本机 127.0.0.1，端口 1024 至 65535，不含查询参数。")
                OutlinedTextField(secret,{secret=it.take(256)},modifier=Modifier.fillMaxWidth(),
                    label={ Text("本机服务令牌") },singleLine=true,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                    visualTransformation=PasswordVisualTransformation())
                Info("令牌限 12 至 256 位可见 ASCII 字符，仅本次使用。请勿填写 QQ 密码或验证码。仅连接已确认归属的本机服务，普通 WS 不加密。")
                Option("读取历史消息",history) { history=it }
                Option("允许逐条确认后发送文字",allowSend) { allowSend=it }
                Info("仅保存服务能提供并核对的文字和附件类型，过滤敏感消息。不会自动回复或把记录交给模型。断开后请手动重连。")
            } else {
                Info("服务断开时停止。本人消息是否可见取决于消息源。")
                if (linked.history) OutlinedButton(onClick={ PersonalInbox.more(linked) },
                    enabled=state.ready && state.older && !state.busy&&!waiting) { Text("再取更早的 20 条") }
                if (linked.send) {
                    OutlinedTextField(composing,{composing=it.take(2000)},enabled=!waiting,modifier=Modifier.fillMaxWidth(),
                        label={ Text("文字消息") },maxLines=5)
                    if (composing.isNotBlank() && !Outgoing.safe(composing)) Info("请检查文字或敏感信息")
                    Button(enabled=state.ready && !state.busy && !waiting && Outgoing.safe(composing),onClick={
                        val exact = composing
                        val id = UUID.randomUUID()
                        confirm("确认这一次发送",linked.title+"\n通过已连接的本机服务发送以下文字\n\n"+exact) {
                            PersonalInbox.approved(linked,id,exact)
                        }
                    }) { Text("核对并提交文字") }
                }
            }
        }},
        confirmButton = {
            if (linked==null) TextButton(onClick={start()},enabled=valid && !waiting) { Text("验证并连接") }
            else TextButton(onClick={PersonalInbox.stop(linked);notice=""}) { Text("停止收件") }
        },
        dismissButton={TextButton(enabled=!waiting,onClick=close){ Text(if(linked==null) "关闭" else "保持连接") }})
}

@Composable
private fun PersonalRecords(b:PersonalBinding,close:()->Unit) {
    val c = LocalContext.current
    var mine by remember { mutableStateOf(false) }
    var offset by remember { mutableStateOf(0) }
    var version by remember { mutableStateOf(0) }
    var rows by remember { mutableStateOf<PersonalInbox.Records?>(null) }
    var busy by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()
    // Opening a different screen or locking the device ends the review grant.
    DisposableEffect(c) {
        val activity = generateSequence(c) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
        val observer = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {}
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) {}
            override fun onActivityPaused(a:Activity) { if (a === activity) { rows=null; close() } }
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {}
        }
        activity?.application?.registerActivityLifecycleCallbacks(observer)
        onDispose { activity?.application?.unregisterActivityLifecycleCallbacks(observer) }
    }
    DisposableEffect(mine,offset,version) {
        val active = AtomicBoolean(true)
        busy = true
        rows = null
        PersonalInbox.records(c,b,mine,offset,false) { page ->
            if (active.get()) { rows=page; busy=false }
        }
        onDispose { active.set(false) }
    }
    LaunchedEffect(mine,offset,version) { scroll.scrollTo(0) }
    val page = rows
    AlertDialog(properties=protectedDialog, onDismissRequest=close,
        title={Column {
            Text("本机记录")
            Info(b.title)
            Option("只看我发的",mine) { mine=it; offset=0 }
            if (page!=null) Info("共 ${page.total} 条 · 按发言时间从新到旧")
        }},
        text={Column(Modifier.fillMaxWidth().verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(8.dp)){
            when {
                busy -> Text("正在读取")
                page==null -> Text("暂时无法读取，请核对账号和会话")
                page.rows.isEmpty() -> Text("暂无匹配的记录")
                else -> page.rows.forEach { Text(it,style=MaterialTheme.typography.bodyMedium); HorizontalDivider() }
            }
        }},
        confirmButton={ TextButton(onClick=close) { Text("返回") } },
        dismissButton={Row {
            TextButton(enabled=!busy&&offset>0,onClick={offset-=40}) { Text("上一页") }
            TextButton(enabled=!busy,onClick={version++}) { Text("刷新") }
            TextButton(enabled=!busy&&offset+40<(page?.total ?: 0),onClick={offset+=40}) { Text("下一页") }
        }})
}
