package app.fds

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** 一个权限步骤：没做完时高亮、大按钮；做完了变淡、打 ✓。 */
@Composable
private fun PermStep(done: Boolean, title: String, why: String, action: String, onGo: () -> Unit) {
    androidx.compose.material3.Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(
        containerColor = if (done) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f) else MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text((if (done) "✓ " else "") + title, style = MaterialTheme.typography.titleMedium)
            Text(why, style = MaterialTheme.typography.bodySmall)
            if (!done) Button(onClick = onGo, modifier = Modifier.fillMaxWidth()) { Text(action) }
        }
    }
}

/** 第一次打开：先看使用须知，再一步步开好需要的权限。能让 AI 做的交给 AI，用户只需要点“允许”。 */
@Composable
fun OnboardingScreen(
    termsOk: Boolean,
    onTermsOk: () -> Unit,
    modelReady: Boolean,
    a11yOn: Boolean,
    overlayGranted: Boolean,
    screenOn: Boolean,
    onScreenSwitch: (Boolean) -> Unit,
    canAiHelp: Boolean,
    aiRunning: Boolean,
    onOpenModel: () -> Unit,
    onAiHelp: () -> Unit,
    onTry: (String) -> Unit,
    onFinish: () -> Unit,
    onUseWeb: (String) -> Unit = {}
) {
    val context = LocalContext.current
    var showKeys by remember { mutableStateOf(false) }
    Column(Modifier.systemBarsPadding().fillMaxSize()) {
    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!termsOk) {
            Text("欢迎使用 FDS", style = MaterialTheme.typography.headlineSmall)
            Text("使用须知", style = MaterialTheme.typography.titleMedium)
            Text(Legal.TERMS, style = MaterialTheme.typography.bodyMedium)
        } else {
        val doneN = listOf(modelReady, a11yOn, overlayGranted, screenOn).count { it }
        Text("开始前的准备", style = MaterialTheme.typography.headlineSmall)
        Text("已完成 $doneN / 4 步" + (if (doneN == 4) "，可以开始用了！" else "。每一步都会说明为什么需要，✓ 表示已经好了。"),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        ProgressLine(doneN / 4f)
        Text("最少只要做完 ①：写代码、做表格都不需要后面的权限。用网页版的话还要 ③，因为网页放在悬浮窗里。②④ 是让 AI 操作手机屏幕时才要的，可以以后再开。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text((if (modelReady) "✓ " else "① ") + "选一个 AI", style = MaterialTheme.typography.titleMedium)
        Text("没有它，FDS 就没有“大脑”。两条路任选一条：", style = MaterialTheme.typography.bodySmall)
        // 1.9.29：打开就能用——先给「网页版」，不用申请钥匙、不用充值
        if (!modelReady) {
            Text("最快：用网页版（推荐新手）", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text("用你自己在 DeepSeek、Kimi 等网站上的账号，登录一次就能开始，不用钥匙、不另外花钱。", style = MaterialTheme.typography.bodySmall)
            WebStartCard(onUseWeb)
            Text("更快更稳：申请一把钥匙", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            Text("选云端服务商并填 API Key（智谱 GLM-4.7-Flash 可以免费用；其他家按用量计费），或者导入本地模型。以后随时可以换。", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { showKeys = !showKeys }) { Text(if (showKeys) "收起各家的注册地址" else "看各家在哪注册、拿钥匙") }
            if (showKeys) KeyGuideStarter()
        }
        Button(onClick = onOpenModel) { Text(if (modelReady) "已设置（点这里修改）" else "去设置模型") }

        // 1.9.43：内测反馈说权限步骤不显眼——没做完的步骤放进高亮卡片，按钮占满一行
        PermStep(a11yOn, "② 开启无障碍服务",
            "让 AI 能看屏幕、点击、打字，这是 FDS 的核心权限。系统可能提示“受限制的设置”：先到 设置 → 应用 → FDS → 右上角⋮ → 允许受限制的设置，再回来开启。",
            "去开启无障碍") { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        PermStep(overlayGranted, "③ 允许悬浮窗", "用于悬浮球和弹出确认框，AI 要做动作前会在这里先问你。", "去授予悬浮窗") {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
        }
        androidx.compose.material3.Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = if (screenOn) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f) else MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(14.dp)) {
                Text((if (screenOn) "✓ " else "") + "④ 允许 AI 操作屏幕", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("读屏幕、打字、点击滑动、截图识别。智能体从 Z 级开始，每一步都先问你；银行支付类应用不碰", modifier = Modifier.weight(1f))
                    Switch(checked = screenOn, onCheckedChange = onScreenSwitch)
                }
            }
        }

        // 前面的没做完，后面的点了也没用：先不占地方
        if (!modelReady) Text("选好 AI 之后，这里会出现可以马上试的任务。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (canAiHelp) {
            Text("⑤ 剩下的让 AI 帮你", style = MaterialTheme.typography.titleMedium)
            Text(
                "通知、后台运行不受限制这些系统设置，每个手机的页面不一样。点下面的按钮，AI 会自己看屏幕一步步找；你只需要在系统弹出确认框时点“允许”。每一步它都会先问你，随时可以停止。",
                style = MaterialTheme.typography.bodySmall
            )
            Button(enabled = canAiHelp && !aiRunning, onClick = onAiHelp) {
                Text(if (aiRunning) "AI 正在处理…" else "让 AI 帮我补全授权")
            }
        }
        if (modelReady) {
            Text("⑥ 试一试", style = MaterialTheme.typography.titleMedium)
            Text("先聊一句，再让它真的动一下手机。做的时候可以在「记录」里的实时终端，看它每一步做了什么。",
                style = MaterialTheme.typography.bodySmall)
            Button(enabled = modelReady && !aiRunning, onClick = { onTry("你好，请用两三句话介绍一下你能帮我做什么。") }) { Text("让 AI 自我介绍一下") }
            Button(enabled = canAiHelp && !aiRunning, onClick = { onTry("打开浏览器，搜索明天的天气，看完告诉我要不要带伞。只看网页，不要登录，也不要下载东西。") }) { Text("让 AI 操作手机：查明天要不要带伞") }
            if (!canAiHelp) Text("操作手机要先完成 ①②③④。", style = MaterialTheme.typography.bodySmall)
            Text("⑦ 试试拿手好戏", style = MaterialTheme.typography.titleMedium)
            Text("FDS 最擅长的两件事：没有电脑也能写程序、处理文件。这两个只要做完 ① 就能试，都在 FDS 自己的工作区里做，不碰你的文件。" +
                "如果弹窗问你，勾上「本次任务不再询问」再点「允许」，后面就不会一直问。", style = MaterialTheme.typography.bodySmall)
            Button(enabled = modelReady && !aiRunning, onClick = {
                onTry("在编程工作区写一个 Python 小程序 files/demo/primes.py：找出 1 到 100 里的所有质数，再算它们的和。写完运行，把结果告诉我，并用一两句大白话讲讲代码是怎么算的。")
            }) { Text("让 AI 写个小程序并运行") }
            Button(enabled = modelReady && !aiRunning, onClick = {
                onTry("用 Python 在工作区做一个 Excel：files/demo/一周开支.xlsx。两列“日期”“花了多少”，编 7 天的合理数字，最后一行用公式算合计。做完告诉我合计是多少；只在工作区做，不用存到手机。")
            }) { Text("让 AI 做一张 Excel 表") }
        }
        Text("以后想再看这个引导：「我的」→ 右上角齿轮 →「帮助与关于」→「新手引导」。", style = MaterialTheme.typography.bodySmall)
        }
    }
    // 固定在页底，不用滑到最下面
    SkinLine()
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!termsOk) {
            SkinButton("不同意，退出", Modifier.weight(1f), filled = false) { (context as? Activity)?.finish() }
            SkinButton("同意并继续", Modifier.weight(1f), onClick = onTermsOk)
        } else SkinButton(if (modelReady) "进入主页" else "先进主页，以后再设置", Modifier.fillMaxWidth(), filled = modelReady, onClick = onFinish)
    }
    }
}
