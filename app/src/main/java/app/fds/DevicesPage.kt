package app.fds

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fds.relay.link.Devices
import app.fds.relay.link.LinkClient
import app.fds.relay.link.LinkCode
import app.fds.relay.link.LinkHost
import app.fds.relay.pair.PairingHost
import app.fds.update.SensitiveConfirm
import app.fds.update.SensitivePolicy
import kotlinx.coroutines.delay

/** 入口上的一句话。 */
internal fun devicesSummary(c: android.content.Context, none: String = "通过一台手机控制另一台手机"): String { val a = Devices.targets(c).size; val b = if (PairingHost.devices(c)) Devices.controllers(c).size else 0
    return listOfNotNull(if (a > 0) "可控制 $a 台" else null, if (b > 0) "被 $b 台控制" else null).joinToString(" · ").ifEmpty { none } }

/** 我的设备：配对两台都装了 FDS 的手机。整页受保护，AI 看不到也点不了。 */
@Composable
internal fun DevicesPage(onClose: () -> Unit) = SkinPage("我的设备", onClose) { DevicesContent() }

@Composable
internal fun DevicesContent() {
    ProtectSelf()
    val c = LocalContext.current; val skin = LocalSkin.current; val confirm = rememberConfirm()
    var tick by remember { mutableIntStateOf(0) }; var on by remember { mutableStateOf(PairingHost.devices(c)) }
    var offer by remember { mutableStateOf<LinkHost.Offer?>(null) }; var join by remember { mutableStateOf<LinkClient.Joining?>(null) }
    var reverse by remember { mutableStateOf<LinkHost.Offer?>(null) }
    var invite by remember { mutableStateOf<String?>(null) }
    var returning by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }; var code by remember { mutableStateOf("") }; var said by remember { mutableStateOf("") }; var note by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Principals.Principal?>(null) }
    LaunchedEffect(Unit) { while (true) { offer?.tick(); reverse?.tick(); join?.tick(); tick++; delay(500) } }
    DisposableEffect(Unit) { onDispose { Devices.current?.cancelOffer(); join?.takeIf { it.phase != LinkClient.Phase.DONE }?.end("已取消") } }
    val muted = Color(skin.muted)
    @Composable fun Say(t: String, bad: Boolean = false) { if (t.isNotEmpty()) Text(t, Modifier.padding(top = 8.dp), style = Type.small, color = if (bad) Color(skin.blocked) else muted) }
    @Composable fun Big(t: String) = Text(t, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = Type.title, fontSize = 34.sp, fontFamily = FontFamily.Monospace)

    // 正在配对：只显示这一件事
    val o = offer; val j = join
    remember(tick) { tick }
    if (o != null && o.phase != LinkHost.Phase.FAILED && o.phase != LinkHost.Phase.DONE) {
        SkinBlock {
            if (o.phase == LinkHost.Phase.WAIT) {
                if (o.listed) { Text("请在另一台手机上输入", style = Type.body); Big(LinkCode.pretty4(o.code)) }
                Text("在另一台手机的 FDS 中打开「智能体 → 我的设备 → 添加受控设备」。\n" + (if (o.listed) "剩余有效时间 ${((o.until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)} 秒。" else "正在向中转站登记配对码，倒计时出现后再输入。"), style = Type.small, color = Color(Skin.ON_BLOCK_MUTED))
            } else {
                Text("核对码（不是配对码）", style = Type.body); Big(LinkCode.pretty(o.check))
                Text("请核对另一台手机上的数字是否完全一致。\n对方名称：${o.who}", style = Type.small, color = Color(Skin.ON_BLOCK_MUTED))
            }
        }
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (o.phase == LinkHost.Phase.CHECK) SkinButton("一致", Modifier.fillMaxWidth()) {
                SensitiveConfirm.request(SensitivePolicy.REQUIRED, c, "允许「${o.who}」控制本机", "核对码：${LinkCode.pretty(o.check)}\n\n· 名称由对方设置，未经核实，请以核对码为准\n· 对方手机上的智能体及其 AI 服务商可接收在本机执行的结果\n· 配对仅确认身份，不授予权限。默认每一步均在本机请求确认，可在权限管理中调整",
                    { o.approve().ifEmpty { "本机已确认" } }) { said = it }
            }
            SkinButton(if (o.phase == LinkHost.Phase.CHECK) "不一致，取消" else "取消", Modifier.fillMaxWidth(), filled = false) { Devices.current?.cancelOffer(); offer = null; said = "" }
        }
        Say(said); return
    }
    if (j != null && j.phase != LinkClient.Phase.FAILED && j.phase != LinkClient.Phase.DONE) {
        SkinBlock { when (j.phase) {
            LinkClient.Phase.DIALING -> Text("${j.progress.label}…（剩余 ${j.secondsLeft()} 秒）", style = Type.body)
            LinkClient.Phase.CHECK -> { Text("核对码（不是配对码）", style = Type.body); Big(LinkCode.pretty(j.check)); Text("请核对「${j.who}」屏幕上的数字是否完全一致。", style = Type.small, color = Color(Skin.ON_BLOCK_MUTED)) }
            else -> Text("本机已确认，请在「${j.who}」上点击「一致」。", style = Type.body)
        } }
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (j.phase == LinkClient.Phase.CHECK) {
                val r = reverse
                if (r == null) {
                    SkinButton("一致", Modifier.fillMaxWidth()) { Thread { j.confirm() }.start() }
                    if (!returning && on) {
                        SkinButton("一致，并邀请对方反向连接", Modifier.fillMaxWidth(), filled = false) {
                            said = ""
                            reverse = runCatching { Devices.current?.offer() }.getOrNull()
                            if (reverse == null) said = "本机无法登记反向配对码，请检查中转连接或稍后重试"
                        }
                        Say("双向连接需两端均更新，稍后请再次核对数字。两个方向分别授权。")
                    } else if (!returning) Say("如需双向控制，请先在本机开启「允许其他手机控制本机」，再重新配对。")
                    Say(said)
                } else {
                    Say("正在登记反向邀请…")
                    LaunchedEffect(r, r.listed, r.phase) {
                        if (r.phase == LinkHost.Phase.FAILED) { said = r.problem; reverse = null }
                        else if (r.listed && reverse === r) Thread { j.confirm(r.code) }.start()
                    }
                }
            }
            SkinButton(if (j.phase == LinkClient.Phase.CHECK) "不一致，取消" else "取消", Modifier.fillMaxWidth(), filled = false) { reverse?.end("已取消"); reverse = null; Thread { j.end("已取消") }.start() }
        }
        return
    }
    if (o != null && o.phase == LinkHost.Phase.DONE) { invite = o.reverseCode; note = "已与「${o.who}」完成核对，首次连接后即可使用。默认每一步均需确认，点击可调整权限。"; offer = null; said = "" }
    if (o != null && o.phase == LinkHost.Phase.FAILED) { note = o.problem; offer = null; said = "" }
    if (j != null) LaunchedEffect(j) {
        if (j.phase == LinkClient.Phase.DONE) { offer = reverse; reverse = null; val who = j.who; said = "已核对，正在首次连接「$who」…"
            // 先连一次，两边的配对才算真正生效
            val id = Devices.targets(c).lastOrNull { it.name == j.who }?.id
            if (id != null) Thread { val why = try { Devices.client(c).check(id) } catch (e: Exception) { e.message ?: "连接失败" } finally { Devices.restLater() }
                said = if (why.isEmpty()) "已连接「$who」。向本机智能体下达任务时，说明「在${who}上执行」即可。" else "已核对「$who」，但首次连接失败：$why。下次使用时将重新连接。" }.start() }
        else { reverse?.end("已取消"); reverse = null; said = j.problem; Thread { Devices.discard(c) }.start() }
        returning = false; join = null }

    invite?.let { token ->
        SkinBlock { Text("第一方向已核对。对方邀请您反向连接，请再次核对两台手机上的数字。跳过会保留第一方向。", style = Type.body) }
        SkinButton("继续反向配对", Modifier.fillMaxWidth()) {
            try {
                val x = Devices.join(c); returning = true; join = x; invite = null; said = ""
                Thread { x.dial(token) }.start()
            } catch (_: Exception) { said = "反向连接启动失败，可跳过后单独配对" }
        }
        SkinButton("跳过", Modifier.fillMaxWidth(), filled = false) { invite = null }
        Say(said); return
    }
    val targets = remember(tick) { Devices.targets(c) }; val controllers = remember(tick) { Devices.controllers(c) }
    SkinSection("网络共享 · VPN", "两台设备配对后，可通过另一台手机的 Wi-Fi 访问互联网。") {
        SkinCard {
            SkinText("管理 VPN 和公网出口") {
                c.startActivity(android.content.Intent(c, app.fds.relay.link.GatewayActivity::class.java))
            }
        }
    }
    SkinSection("本机可控制的手机", "本机智能体可在另一台手机上执行任务。权限由对方手机判断，需要确认时在对方手机上弹窗。") {
        SkinCard {
            targets.forEachIndexed { n, r -> SkinItem(r.name, if (Devices.isConnected(r.id)) "已连接" else if (r.state.name == "COMMITTING") "已核对，等待首次连接" else "", "移除", n == 0) {
                confirm.ask("移除「${r.name}」？", "本机将无法再控制该设备。对方手机上的记录需在其「我的设备」中撤销。") { Thread { Devices.remove(c, r.id) }.start() } } }
            if (targets.isNotEmpty()) SkinLine()
            if (!typing) SkinText("添加受控设备") { typing = true; said = ""; code = "" }
            else Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("双向连接请先在两台手机上开启「允许其他手机控制本机」。请在另一台手机上打开「我的设备」，开启该选项后点击「显示配对码」。", style = Type.small, color = muted)
                OutlinedTextField(code, { code = it.take(12) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("另一台手机上的 8 位配对码") })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SkinButton("连接", Modifier.weight(1f), enabled = LinkCode.normal(code) != null) {
                        val clean = LinkCode.normal(code)!!; said = ""
                        try { val x = Devices.join(c); join = x; typing = false; Thread { x.dial(clean) }.start() } catch (e: Exception) { said = "无法开始：" + (e.message ?: e.javaClass.simpleName).take(80) }
                    }
                    SkinButton("取消", Modifier.weight(1f), filled = false) { typing = false }
                }
            }
        }
        Say(said)
        if (remember(tick) { Devices.targetsBroken(c) }) { Say("设备记录损坏，无法读取。", true); SkinText("清空并重新配对") { Devices.forgetTargets(c) } }
    }
    SkinSection("可控制本机的手机", "仅供您本人的手机使用。") {
        SkinCard {
            SkinSwitch("允许其他手机控制本机", if (on) PairingHost.shown else "关闭时任何设备均无法连接", on, true) { v -> on = v; note = ""; Thread { Devices.allow(c, v) }.start() }
            if (on) {
                controllers.forEach { r -> SkinItem(r.name, if (Devices.current?.connected(r.id) == true) "已连接" else if (r.state.name == "COMMITTING") "已核对，等待首次连接" else CageAccess.summary(c, Principals.deviceId(r.id)), "权限") { open = Principals.Principal(Principals.deviceId(r.id), r.name, true) } }
                SkinLine(); SkinText("显示配对码") { note = ""; said = ""; val x = try { Devices.current?.offer() } catch (_: Exception) { null }; if (x == null) note = if (PairingHost.state != "已连接") "尚未连接中转站，请稍候再试" else "操作过于频繁，请在一分钟后重试" else offer = x }
            }
        }
        if (on) app.fds.relay.KeepRow()
        Say(note)
        if (Devices.broken) { Say("配对记录损坏，本机暂不接受控制。", true); SkinText("清空并重新配对") { Thread { Devices.startOver(c) }.start() } }
        if (on) Say("需先开启无障碍（读屏和点击）和悬浮窗（确认窗口）。付款、密码、银行类应用始终无法访问。")
    }
    open?.let { p -> PrincipalPage(p) { open = null; tick++ } }
}
