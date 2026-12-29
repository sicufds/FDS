package app.fds

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.local.LocalModels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 「养一个小模型」：对话页里一个独立的人，用自己的本地 GGUF 聊天。
 * 培养室：导入语料（如群聊记录）→ 选让它学谁说话、排除谁 → 本地打码 → 导出训练包（数据 + 可自由修改的脚本）
 * → 在自己的云端显卡上训练 → 把训练好的 .gguf 导回来，版本号 +1。语料只存在这台手机上。
 */
object Breed {
    fun isSmall(c: Context, id: String) = Characters.personaPrefs(c, id).getString("kind", "") == "small"
    fun markSmall(c: Context, id: String) { Characters.personaPrefs(c, id).edit().putString("kind", "small").apply() }
    fun version(c: Context, id: String) = Characters.personaPrefs(c, id).getInt("breed_ver", 0)
    fun bump(c: Context, id: String) { Characters.personaPrefs(c, id).edit().putInt("breed_ver", version(c, id) + 1).apply() }

    private fun dir(c: Context, id: String) = File(c.filesDir, "breed/" + Characters.safeId(id)).apply { mkdirs() }
    fun corpusFile(c: Context, id: String) = File(dir(c, id), "corpus.txt")

    data class Msg(val who: String, val text: String)

    // 「名字: 内容」或「[时间] 名字：内容」一行一条；识别不了的行跳过
    private val LINE = Regex("^\\s*(?:[\\[(]?[0-9]{1,4}[-/.:\u5e74\u6708\u65e5 0-9]{3,20}[\\])]?\\s+)?([^:\uff1a\\s][^:\uff1a]{0,23})[:\uff1a]\\s*(.+)$")

    fun parse(raw: String): List<Msg> = raw.lineSequence().mapNotNull { line ->
        LINE.matchEntire(line)?.let { m -> Msg(m.groupValues[1].trim(), m.groupValues[2].trim()) }
    }.filter { it.text.isNotBlank() && it.who.isNotBlank() }.toList()

    /** 本地打码：手机号、邮箱、证件号、长数字（QQ 号等）、链接。 */
    fun redact(s: String): String = s
        .replace(Regex("https?://\\S+"), "[\u94fe\u63a5]")
        .replace(Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+"), "[\u90ae\u7bb1]")
        .replace(Regex("(?<!\\d)\\d{17}[0-9Xx](?!\\d)"), "[\u8bc1\u4ef6\u53f7]")
        .replace(Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)"), "[\u624b\u673a\u53f7]")
        .replace(Regex("(?<!\\d)\\d{6,16}(?!\\d)"), "[\u53f7\u7801]")

    fun speakers(msgs: List<Msg>): List<Pair<String, Int>> =
        msgs.groupingBy { it.who }.eachCount().toList().sortedByDescending { it.second }

    /** 训练对：别人说的上一句 → 要学的人的回答。被排除的人的话完全不用。 */
    fun pairs(msgs: List<Msg>, learn: Set<String>, exclude: Set<String>): List<Pair<String, String>> {
        val kept = msgs.filter { it.who !in exclude }
        val out = ArrayList<Pair<String, String>>()
        for (i in 1 until kept.size) {
            val a = kept[i - 1]; val b = kept[i]
            if (b.who in learn && a.who !in learn) out.add(redact(a.text).take(500) to redact(b.text).take(500))
        }
        return out
    }

    fun jsonl(pairs: List<Pair<String, String>>, persona: String): String = pairs.joinToString("\n") { (u, a) ->
        buildJsonObject {
            putJsonArray("messages") {
                if (persona.isNotBlank()) addJsonObject { put("role", "system"); put("content", persona) }
                addJsonObject { put("role", "user"); put("content", u) }
                addJsonObject { put("role", "assistant"); put("content", a) }
            }
        }.toString()
    }

    fun baseRepo(localFile: String?): String =
        if (localFile?.contains("1.5b", ignoreCase = true) == true) "Qwen/Qwen2.5-1.5B-Instruct" else "Qwen/Qwen2.5-0.5B-Instruct"

    fun trainScript(base: String) = """
# FDS 小模型训练模板 —— 可以随意修改（底座、轮数、学习率……），炼丹自由。
# 用法：在 Kaggle Notebook（右侧设置里打开 GPU 和 Internet）上传本包里的 data.jsonl，把这个文件的内容贴进一个格子里运行。
# 跑完下载 my-small-model.gguf，回到 FDS 培养室点「导入训练好的模型」。
# 注意：这个脚本能读到你在这个笔记本里配置的任何钥匙，只跑你看得懂或信任的脚本。
import glob, subprocess, sys
subprocess.run([sys.executable, "-m", "pip", "install", "-q", "-U", "transformers", "peft", "trl", "datasets", "accelerate", "sentencepiece"], check=True)

BASE = "$base"   # 底座模型，可换成别的千问小模型
DATA = (glob.glob("/kaggle/input/**/data.jsonl", recursive=True) + ["data.jsonl"])[0]
EPOCHS, LR, RANK = 3, 2e-4, 16

from datasets import load_dataset
from transformers import AutoTokenizer, AutoModelForCausalLM
from peft import LoraConfig
from trl import SFTTrainer, SFTConfig

tok = AutoTokenizer.from_pretrained(BASE)
model = AutoModelForCausalLM.from_pretrained(BASE, torch_dtype="auto", device_map="auto")
ds = load_dataset("json", data_files=DATA, split="train")
cfg = SFTConfig(output_dir="out", num_train_epochs=EPOCHS, learning_rate=LR, per_device_train_batch_size=4,
                gradient_accumulation_steps=4, logging_steps=10, save_strategy="no", report_to=[])
trainer = SFTTrainer(model=model, args=cfg, train_dataset=ds, processing_class=tok,
                     peft_config=LoraConfig(r=RANK, lora_alpha=RANK * 2, target_modules="all-linear", task_type="CAUSAL_LM"))
trainer.train()
trainer.model.save_pretrained("lora")          # 适配器单独留一份，方便以后接着炼
merged = trainer.model.merge_and_unload()
merged.save_pretrained("merged"); tok.save_pretrained("merged")

subprocess.run(["git", "clone", "--depth", "1", "https://github.com/ggml-org/llama.cpp"], check=True)
subprocess.run([sys.executable, "-m", "pip", "install", "-q", "-r", "llama.cpp/requirements/requirements-convert_hf_to_gguf.txt"], check=True)
subprocess.run([sys.executable, "llama.cpp/convert_hf_to_gguf.py", "merged", "--outfile", "my-small-model.gguf", "--outtype", "q8_0"], check=True)
print("完成：下载 my-small-model.gguf，回到 FDS 培养室导入")
""".trimStart()

    /** 把训练包存到手机「下载/FDS」。返回显示用的路径。 */
    fun exportPack(c: Context, name: String, jsonl: String, script: String): String {
        val fileName = "FDS-" + name.replace(Regex("[^\\p{L}\\p{N}_-]"), "_").take(20) + "-\u8bad\u7ec3\u5305.zip"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/FDS")
        }
        val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("\u4fdd\u5b58\u5931\u8d25")
        c.contentResolver.openOutputStream(uri)?.use { out ->
            ZipOutputStream(out).use { z ->
                fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
                put("data.jsonl", jsonl)
                put("train.py", script)
                put("\u8bf4\u660e.txt", "1. 打开 kaggle.com 新建 Notebook，在右侧设置中开启 GPU 和 Internet。\n2. 上传 data.jsonl。\n3. 将 train.py 的内容粘贴到代码单元并运行。\n4. 下载 my-small-model.gguf，返回 FDS 训练中心导入。\n脚本和参数均可修改。\n")
            }
        } ?: error("\u4fdd\u5b58\u5931\u8d25")
        return "\u4e0b\u8f7d/FDS/" + fileName
    }
}

/** 培养室。 */
@Composable
fun SmallModelRoom(id: String, onDone: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = remember(id) { Characters.nameOf(c, id) }
    val prov = remember(id) { Characters.providerOf(c, id) }
    var ver by remember(id) { mutableStateOf(Breed.version(c, id)) }
    var raw by remember(id) { mutableStateOf(Breed.corpusFile(c, id).takeIf { it.isFile }?.readText() ?: "") }
    val msgs = remember(raw) { Breed.parse(raw) }
    val people = remember(msgs) { Breed.speakers(msgs) }
    val learn = remember(id) { mutableStateListOf<String>() }
    val exclude = remember(id) { mutableStateListOf<String>() }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pairs = remember(msgs, learn.toList(), exclude.toList()) { Breed.pairs(msgs, learn.toSet(), exclude.toSet()) }

    val pickText = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            msg = try {
                val text = withContext(Dispatchers.IO) {
                    // 边读边数，超过 20MB 立即停，不会先把大文件整个读进内存
                    c.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n)
                            check(out.size() <= 20 shl 20) { "文件过大（超过 20MB）" }
                        }
                        out.toString("UTF-8")
                    } ?: error("无法读取这个文件")
                }
                val n = Breed.parse(text).size
                if (n == 0) "未识别到聊天记录。每行一条，格式为「名字：内容」。"
                else {
                    withContext(Dispatchers.IO) { Breed.corpusFile(c, id).appendText(text.trimEnd() + "\n") }
                    raw = Breed.corpusFile(c, id).readText()
                    "已添加 $n 条消息。使用他人的消息进行训练前，请先征得对方同意。"
                }
            } catch (e: Exception) { e.message ?: "\u5bfc\u5165\u5931\u8d25" }
        }
    }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) scope.launch {
            busy = true; msg = "正在导入模型…文件较大，请勿退出"
            val before = LocalModels.list(c).map { it.name }.toSet()
            val err = withContext(Dispatchers.IO) { LocalModels.import(c, uri) { } }
            busy = false
            msg = if (err != null) err else {
                val added = LocalModels.list(c).firstOrNull { it.name !in before }
                if (added != null) {
                    Characters.setProvider(c, id, "local:" + added.name)
                    Breed.bump(c, id); ver = Breed.version(c, id)
                    "已更换为第 $ver 版：" + added.name + "。旧版本已保留，可在 AI 模型中切换。"
                } else "\u5bfc\u5165\u5b8c\u6210"
            }
        }
    }

    AlertDialog(onDismissRequest = { if (!busy) onDone() }, title = { Text("训练中心 \u00b7 $name") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("\u5e95\u5ea7\uff1a" + (AgentModel.fileName(prov) ?: "未选择") + " \u00b7 \u7b2c $ver \u7248", style = MaterialTheme.typography.bodyMedium)
            Text("\u5582\u8bed\u6599", style = MaterialTheme.typography.titleSmall)
            Text(if (msgs.isEmpty()) "导入聊天记录（.txt，每行一条「名字：内容」）。仅保存在本机。"
                else "\u5171 " + msgs.size + " \u6761\u6d88\u606f\uff0c" + people.size + " 位发言人", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickText.launch(arrayOf("text/*")) }) { Text("\u5bfc\u5165\u804a\u5929\u8bb0\u5f55") }
                if (raw.isNotEmpty()) TextButton(onClick = { Breed.corpusFile(c, id).delete(); raw = ""; learn.clear(); exclude.clear() }) { Text("\u6e05\u7a7a") }
            }
            if (people.isNotEmpty()) {
                Text("选择学习对象", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((who, n) in people) FilterChip(who in learn, onClick = {
                        if (who in learn) learn.remove(who) else { learn.add(who); exclude.remove(who) }
                    }, label = { Text("$who \u00b7 $n") })
                }
                Text("排除的发言人（未征得同意的成员）", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((who, _) in people) FilterChip(who in exclude, onClick = {
                        if (who in exclude) exclude.remove(who) else { exclude.add(who); learn.remove(who) }
                    }, label = { Text(who) })
                }
            }
            if (learn.isNotEmpty()) {
                Text("预览（已脱敏）：" + pairs.size + " \u7ec4\u5bf9\u8bdd", style = MaterialTheme.typography.titleSmall)
                for ((u, a) in pairs.take(3)) Text("\u5bf9\u65b9\uff1a$u\n$name\uff1a$a", style = MaterialTheme.typography.bodySmall)
                if (pairs.size < 50) Text("对话数量较少，训练效果可能不佳，建议补充语料。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                Text("\u8bad\u7ec3", style = MaterialTheme.typography.titleSmall)
                Text("导出训练包（数据和可修改的训练脚本），可在免费的 Kaggle GPU 上运行。训练包保存在公共目录「下载/FDS」，其他应用可能可以读取，使用后可删除。",
                    style = MaterialTheme.typography.bodySmall)
                Button(enabled = pairs.isNotEmpty() && !busy, onClick = {
                    msg = try {
                        val persona = Breed.redact(PersonaStore(Characters.personaPrefs(c, id)).style)
                        "\u5df2\u4fdd\u5b58\u5230 " + Breed.exportPack(c, name, Breed.jsonl(pairs, persona), Breed.trainScript(Breed.baseRepo(AgentModel.fileName(prov))))
                    } catch (e: Exception) { e.message ?: "\u4fdd\u5b58\u5931\u8d25" }
                }) { Text("\u5bfc\u51fa\u8bad\u7ec3\u5305") }
            }
            Text("导入训练结果", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(enabled = !busy, onClick = { pickModel.launch(arrayOf("*/*")) }) { Text("\u5bfc\u5165\u8bad\u7ec3\u597d\u7684\u6a21\u578b\uff08.gguf\uff09") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = onDone) { Text("\u5b8c\u6210") } })
}
