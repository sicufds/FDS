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
        Text("使用准备", style = MaterialTheme.typography.headlineSmall)
        Text("已完成 $doneN / 4 步" + (if (doneN == 4) "，可以开始使用" else "。每一步均说明用途，✓ 表示已完成。"),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        ProgressLine(doneN / 4f)
        Text("至少完成 ①：编写代码、制作表格无需其他权限。使用网页版还需完成 ③（网页显示在悬浮窗中）。②④ 用于 AI 操作手机屏幕，可稍后开启。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text((if (modelReady) "✓ " else "① ") + "选择 AI", style = MaterialTheme.typography.titleMedium)
        Text("使用 FDS 需先接入 AI，可任选一种方式：", style = MaterialTheme.typography.bodySmall)
        // 1.9.29：打开就能用——先给「网页版」，不用申请钥匙、不用充值
        if (!modelReady) {
            Text("网页版（推荐新用户）", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text("使用您在 DeepSeek、Kimi 等网站的账号，登录后即可使用，无需密钥，不另行收费。", style = MaterialTheme.typography.bodySmall)
            WebStartCard(onUseWeb)
            Text("API 密钥（速度更快、更稳定）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            Text("选择云端服务商并填写 API Key（智谱 GLM-4.7-Flash 可免费使用，其他服务按用量计费），或导入本地模型。可随时更换。", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { showKeys = !showKeys }) { Text(if (showKeys) "收起注册地址" else "查看各服务商的注册地址") }
            if (showKeys) KeyGuideStarter()
        }
        Button(onClick = onOpenModel) { Text(if (modelReady) "已设置（点击修改）" else "前往设置模型") }

        // 1.9.43：内测反馈说权限步骤不显眼——没做完的步骤放进高亮卡片，按钮占满一行
        PermStep(a11yOn, "② 开启无障碍服务",
            "允许 AI 读取屏幕、点击和输入，为 FDS 的核心权限。如系统提示「受限制的设置」，请依次打开 设置 → 应用 → FDS → 右上角⋮ → 允许受限制的设置，再返回开启。",
            "前往开启无障碍") { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        PermStep(overlayGranted, "③ 允许悬浮窗", "用于显示悬浮球和确认窗口，AI 执行操作前在此请求确认。", "前往授予悬浮窗") {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
        }
        androidx.compose.material3.Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = if (screenOn) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f) else MaterialTheme.colorScheme.primaryContainer)) {
            Column(Modifier.padding(14.dp)) {
                Text((if (screenOn) "✓ " else "") + "④ 允许 AI 操作屏幕", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("包括读取屏幕、输入、点击滑动和截图识别。智能体默认为 Z 级，每一步均需确认；不访问银行和支付类应用", modifier = Modifier.weight(1f))
                    Switch(checked = screenOn, onCheckedChange = onScreenSwitch)
                }
            }
        }

        // 前面的没做完，后面的点了也没用：先不占地方
        if (!modelReady) Text("选择 AI 后，此处将显示可体验的任务。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (canAiHelp) {
            Text("⑤ 由 AI 协助完成其余设置", style = MaterialTheme.typography.titleMedium)
            Text(
                "通知、后台运行等系统设置的位置因机型而异。点击下方按钮后，AI 将读取屏幕并逐步查找，您只需在系统确认窗口中选择「允许」。每一步均需您确认，可随时停止。",
                style = MaterialTheme.typography.bodySmall
            )
            Button(enabled = canAiHelp && !aiRunning, onClick = onAiHelp) {
                Text(if (aiRunning) "AI 正在处理…" else "由 AI 协助完成授权")
            }
        }
        if (modelReady) {
            Text("⑥ 体验任务", style = MaterialTheme.typography.titleMedium)
            Text("先进行一次对话，再执行一次手机操作。执行过程可在「行动 → 记录 → 实时终端」中查看。",
                style = MaterialTheme.typography.bodySmall)
            Button(enabled = modelReady && !aiRunning, onClick = { onTry("你好，请用两三句话介绍一下你能帮我做什么。") }) { Text("体验：AI 自我介绍") }
            Button(enabled = canAiHelp && !aiRunning, onClick = { onTry("打开浏览器，搜索明天的天气，看完告诉我要不要带伞。只看网页，不要登录，也不要下载东西。") }) { Text("体验：查询明天是否需要带伞") }
            if (!canAiHelp) Text("操作手机需先完成 ①②③④。", style = MaterialTheme.typography.bodySmall)
            Text("⑦ 体验核心功能", style = MaterialTheme.typography.titleMedium)
            Text("以下任务仅需完成 ①，分别用于体验编写程序和处理文件。全部在 FDS 工作区内执行，不涉及您的文件。" +
                "出现授权窗口时，勾选「本次任务不再询问」并点击「允许」，可减少重复确认。", style = MaterialTheme.typography.bodySmall)
            Button(enabled = modelReady && !aiRunning, onClick = {
                onTry("在编程工作区写一个 Python 小程序 files/demo/primes.py：找出 1 到 100 中的所有质数，再算它们的和。写完运行，把结果告诉我，并用一两句大白话讲讲代码是怎么算的。")
            }) { Text("体验：编写并运行程序") }
            Button(enabled = modelReady && !aiRunning, onClick = {
                onTry("用 Python 在工作区做一个 Excel：files/demo/一周开支.xlsx。两列“日期”“花了多少”，编 7 天的合理数字，最后一行用公式算合计。做完告诉我合计是多少；只在工作区做，不用存到手机。")
            }) { Text("体验：制作 Excel 表格") }
        }
        Text("如需再次查看引导，请前往「本机 → 帮助与关于 → 新手引导」。", style = MaterialTheme.typography.bodySmall)
        }
    }
    // 固定在页底，不用滑到最下面
    SkinLine()
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!termsOk) {
            SkinButton("不同意，退出", Modifier.weight(1f), filled = false) { (context as? Activity)?.finish() }
            SkinButton("同意并继续", Modifier.weight(1f), onClick = onTermsOk)
        } else SkinButton(if (modelReady) "进入主页" else "进入主页，稍后设置", Modifier.fillMaxWidth(), filled = modelReady, onClick = onFinish)
    }
    }
}
