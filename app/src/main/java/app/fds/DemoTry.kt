package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * 1.9.76「试一下」：新用户 30 秒内亲眼看到 FDS 的核心——把事办成，办完还能一键撤回。
 * 1.9.102：不用 AI、不用钥匙、不花钱也能看——FDS 自己按固定步骤整理，再让你一键撤回。
 * 先让人看到效果，再谈接 AI；接了 AI 可以让 AI 再做一遍。
 */
object DemoTry {
    const val DIR = "files/示例_下载"

    const val TASK = "【试一下】把工作区 $DIR 里的文件整理好：按类型分进「图片」「文档」「表格」「其他」四个子文件夹；" +
        "名字里带 (1) 的重复文件放进「重复」文件夹。不要删除任何文件，只在这个文件夹里动。做完用一两句话说每类放了几个。"

    val FILES = listOf(
        "IMG_20261101_102311.jpg", "IMG_20261102_081145.jpg", "Screenshot_2026-11-03-21-04.png", "微信图片_20261105.jpg",
        "合同_最终版.pdf", "合同_最终版(1).pdf", "发票_11月.pdf", "会议记录.txt", "新建文本文档.txt", "课程表.docx",
        "账单.csv", "成绩单.xlsx", "成绩单(1).xlsx",
        "录音_0412.m4a", "安装包.apk", "压缩包.zip"
    )

    /** 重新放一遍示例文件（之前试过的会被清空重来）。 */
    fun prepare(ctx: Context) {
        val root = app.fds.tools.device.CodeWorkspace.resolve(ctx, DIR)
        root.deleteRecursively()
        root.mkdirs()
        for (n in FILES) {
            val f = File(root, n)
            val body = when {
                n.endsWith(".txt") -> "这是示例文件：$n\n"
                n.endsWith(".csv") -> "日期,金额\n2026-11-01,28\n2026-11-02,15\n"
                else -> "FDS 示例文件（不是真的 $n）\n"
            }
            f.writeText(body)
        }
    }

    /** 每个文件该进哪个文件夹（纯逻辑，方便测试）。 */
    fun category(name: String): String {
        if (name.contains("(1)")) return "重复"
        return when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg", "png", "gif", "webp" -> "图片"
            "pdf", "txt", "doc", "docx", "md" -> "文档"
            "csv", "xls", "xlsx" -> "表格"
            else -> "其他"
        }
    }

    /** 不用 AI 的整理：先拍快照（给撤回用），再按类型移动。返回 文件夹 → 个数。 */
    fun organizeOffline(ctx: Context): Map<String, Int> {
        val root = app.fds.tools.device.CodeWorkspace.resolve(ctx, DIR)
        UndoLog.markTask(ctx, "demo")
        val count = LinkedHashMap<String, Int>()
        for (f in root.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }) {
            val cat = category(f.name)
            val d = File(root, cat).also { it.mkdirs() }
            // 按文件备份（不拍整个工作区：工作区大了会跳过快照）：源文件记下内容，目标记下「原来没有」
            val src = "$DIR/" + f.name
            val dst = "$DIR/$cat/" + f.name
            Doer.run("demo") {
            UndoLog.capture(ctx, "code.write", kotlinx.serialization.json.buildJsonObject { put("path", kotlinx.serialization.json.JsonPrimitive(dst)) })
            UndoLog.capture(ctx, "code.rm", kotlinx.serialization.json.buildJsonObject {
                put("paths", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(src))))
            })
            }
            if (f.renameTo(File(d, f.name))) count[cat] = (count[cat] ?: 0) + 1
        }
        return count
    }

    fun looksOrganized(ctx: Context): Boolean = try {
        app.fds.tools.device.CodeWorkspace.resolve(ctx, DIR).listFiles().orEmpty().none { it.isFile }
    } catch (e: Exception) { false }
}

/** 体验演示弹窗：① 看乱文件 → ② 整理（不用 AI）→ ③ 一键撤回；接了 AI 的可以让 AI 再做一遍。 */
@Composable
fun DemoPanel(onRunAi: () -> Unit) {
    val c = LocalContext.current
    var stage by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("体验演示", style = MaterialTheme.typography.titleMedium)
        Text("不用配置 AI、不花钱。只在示例文件夹里动，不碰你自己的文件。", style = MaterialTheme.typography.bodySmall)
        when (stage) {
            0 -> {
                Text("① 一个乱糟糟的「下载」文件夹，有 " + DemoTry.FILES.size + " 个文件：", style = MaterialTheme.typography.bodyMedium)
                Text(DemoTry.FILES.joinToString("、"), style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    result = try {
                        DemoTry.prepare(c)
                        DemoTry.organizeOffline(c).entries.joinToString("\n") { "「" + it.key + "」" + it.value + " 个" }
                    } catch (e: Throwable) { "整理失败：" + (e.message ?: "") }
                    stage = 1
                }) { Text("② 让 FDS 整理") }
            }
            1 -> {
                Text("✓ 整理好了，分进了这些文件夹：", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Text(result, style = MaterialTheme.typography.bodySmall)
                Text("整理前 FDS 先备份了一份。觉得不对，点下面就能恢复原样：", style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    result = try { UndoLog.undoTask(c) } catch (e: Throwable) { "撤回失败：" + (e.message ?: "") }
                    // 整理时建的空文件夹也收掉，恢复成一模一样
                    try { app.fds.tools.device.CodeWorkspace.resolve(c, DemoTry.DIR).listFiles().orEmpty().filter { it.isDirectory && it.listFiles().isNullOrEmpty() }.forEach { it.delete() } } catch (e: Throwable) { }
                    stage = 2
                }) { Text("③ 一键撤回") }
            }
            else -> {
                val back = !DemoTry.looksOrganized(c)
                Text(if (back) "✓ 已撤回：" + DemoTry.FILES.size + " 个文件都回到了原来的位置。" else "撤回结果：" + result,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Text("这就是 FDS 的核心：AI 替你办事，办错了能一键撤回。刚才是 FDS 按固定步骤做的；接上 AI 之后，你用一句话就能让它办各种事。", style = MaterialTheme.typography.bodySmall)
                Text("免费接 AI：「我的」→ 钥匙钱包 → 添加一把钥匙 → 选智谱（GLM-4.7-Flash 可以免费调用，手机号注册，不用绑卡）。", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onRunAi) { Text("已接好 AI：让 AI 再做一遍") }
                TextButton(onClick = { stage = 0; result = "" }) { Text("重新演示") }
            }
        }
    }
}
