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
                put("\u8bf4\u660e.txt", "1. \u6253\u5f00 kaggle.com \u65b0\u5efa Notebook\uff0c\u53f3\u4fa7\u8bbe\u7f6e\u6253\u5f00 GPU \u548c Internet\u3002\n2. \u4e0a\u4f20 data.jsonl\u3002\n3. \u628a train.py \u7684\u5185\u5bb9\u8d34\u8fdb\u4e00\u4e2a\u683c\u5b50\u8fd0\u884c\u3002\n4. \u4e0b\u8f7d my-small-model.gguf\uff0c\u56de FDS \u57f9\u517b\u5ba4\u5bfc\u5165\u3002\n\u811a\u672c\u548c\u53c2\u6570\u90fd\u53ef\u4ee5\u968f\u610f\u6539\u3002\n")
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
                            check(out.size() <= 20 shl 20) { "\u6587\u4ef6\u592a\u5927\uff08\u8d85\u8fc7 20MB\uff09" }
                        }
                        out.toString("UTF-8")
                    } ?: error("\u8bfb\u4e0d\u4e86\u8fd9\u4e2a\u6587\u4ef6")
                }
                val n = Breed.parse(text).size
                if (n == 0) "\u6ca1\u8bc6\u522b\u5230\u804a\u5929\u8bb0\u5f55\u3002\u8981\u6c42\u4e00\u884c\u4e00\u6761\uff0c\u683c\u5f0f\u50cf\u300c\u540d\u5b57\uff1a\u5185\u5bb9\u300d\u3002"
                else {
                    withContext(Dispatchers.IO) { Breed.corpusFile(c, id).appendText(text.trimEnd() + "\n") }
                    raw = Breed.corpusFile(c, id).readText()
                    "\u5df2\u653e\u8fdb $n \u6761\u6d88\u606f\u3002\u7528\u7fa4\u53cb\u7684\u8bdd\u8bad\u7ec3\u524d\uff0c\u6700\u597d\u5148\u95ee\u95ee\u4ed6\u4eec\u540c\u4e0d\u540c\u610f\u3002"
                }
            } catch (e: Exception) { e.message ?: "\u5bfc\u5165\u5931\u8d25" }
        }
    }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) scope.launch {
            busy = true; msg = "\u6b63\u5728\u5bfc\u5165\u6a21\u578b\u2026\u6587\u4ef6\u5f88\u5927\uff0c\u8bf7\u4e0d\u8981\u9000\u51fa"
            val before = LocalModels.list(c).map { it.name }.toSet()
            val err = withContext(Dispatchers.IO) { LocalModels.import(c, uri) { } }
            busy = false
            msg = if (err != null) err else {
                val added = LocalModels.list(c).firstOrNull { it.name !in before }
                if (added != null) {
                    Characters.setProvider(c, id, "local:" + added.name)
                    Breed.bump(c, id); ver = Breed.version(c, id)
                    "\u5df2\u6362\u4e0a\u7b2c $ver \u7248\uff1a" + added.name + "\u3002\u65e7\u7248\u672c\u8fd8\u5728\uff0c\u60f3\u9000\u56de\u53bb\u53ef\u4ee5\u5728 AI \u6a21\u578b\u91cc\u9009\u56de\u65e7\u7684\u3002"
                } else "\u5bfc\u5165\u5b8c\u6210"
            }
        }
    }

    AlertDialog(onDismissRequest = { if (!busy) onDone() }, title = { Text("\u57f9\u517b\u5ba4 \u00b7 $name") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("\u5e95\u5ea7\uff1a" + (AgentModel.fileName(prov) ?: "\u8fd8\u6ca1\u9009") + " \u00b7 \u7b2c $ver \u7248", style = MaterialTheme.typography.bodyMedium)
            Text("1. \u5582\u8bed\u6599", style = MaterialTheme.typography.titleSmall)
            Text(if (msgs.isEmpty()) "\u5bfc\u5165\u804a\u5929\u8bb0\u5f55\uff08.txt\uff0c\u4e00\u884c\u4e00\u6761\u300c\u540d\u5b57\uff1a\u5185\u5bb9\u300d\uff09\u3002\u53ea\u5b58\u5728\u8fd9\u53f0\u624b\u673a\u4e0a\u3002"
                else "\u5171 " + msgs.size + " \u6761\u6d88\u606f\uff0c" + people.size + " \u4e2a\u4eba\u8bf4\u8fc7\u8bdd", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickText.launch(arrayOf("text/*")) }) { Text("\u5bfc\u5165\u804a\u5929\u8bb0\u5f55") }
                if (raw.isNotEmpty()) TextButton(onClick = { Breed.corpusFile(c, id).delete(); raw = ""; learn.clear(); exclude.clear() }) { Text("\u6e05\u7a7a") }
            }
            if (people.isNotEmpty()) {
                Text("2. \u8ba9\u5b83\u5b66\u8c01\u8bf4\u8bdd", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((who, n) in people) FilterChip(who in learn, onClick = {
                        if (who in learn) learn.remove(who) else { learn.add(who); exclude.remove(who) }
                    }, label = { Text("$who \u00b7 $n") })
                }
                Text("\u4e0d\u8981\u7528\u8fd9\u4e9b\u4eba\u7684\u8bdd\uff08\u6ca1\u540c\u610f\u7684\u7fa4\u53cb\u53ef\u4ee5\u6392\u9664\uff09", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((who, _) in people) FilterChip(who in exclude, onClick = {
                        if (who in exclude) exclude.remove(who) else { exclude.add(who); learn.remove(who) }
                    }, label = { Text(who) })
                }
            }
            if (learn.isNotEmpty()) {
                Text("3. \u9884\u89c8\uff08\u5df2\u6253\u7801\uff09\uff1a" + pairs.size + " \u7ec4\u5bf9\u8bdd", style = MaterialTheme.typography.titleSmall)
                for ((u, a) in pairs.take(3)) Text("\u5bf9\u65b9\uff1a$u\n$name\uff1a$a", style = MaterialTheme.typography.bodySmall)
                if (pairs.size < 50) Text("\u5bf9\u8bdd\u592a\u5c11\uff0c\u8bad\u7ec3\u51fa\u6765\u53ef\u80fd\u4e0d\u50cf\u3002\u591a\u5582\u4e00\u4e9b\u8bb0\u5f55\u6548\u679c\u66f4\u597d\u3002", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                Text("4. \u8bad\u7ec3", style = MaterialTheme.typography.titleSmall)
                Text("\u5bfc\u51fa\u8bad\u7ec3\u5305\uff08\u6570\u636e + \u53ef\u968f\u610f\u4fee\u6539\u7684\u8bad\u7ec3\u811a\u672c\uff09\uff0c\u5728\u514d\u8d39\u7684 Kaggle \u663e\u5361\u4e0a\u8dd1\u3002\u8bad\u7ec3\u5305\u4f1a\u5b58\u5230\u516c\u5171\u7684\u300c\u4e0b\u8f7d/FDS\u300d\uff0c\u5176\u4ed6\u5e94\u7528\u4e5f\u53ef\u80fd\u770b\u5230\uff0c\u7528\u5b8c\u53ef\u4ee5\u5220\u6389\u3002\u4e00\u952e\u4e91\u7aef\u8bad\u7ec3\u4e0b\u4e00\u6b65\u63a5\u5165\u3002",
                    style = MaterialTheme.typography.bodySmall)
                Button(enabled = pairs.isNotEmpty() && !busy, onClick = {
                    msg = try {
                        val persona = Breed.redact(PersonaStore(Characters.personaPrefs(c, id)).style)
                        "\u5df2\u4fdd\u5b58\u5230 " + Breed.exportPack(c, name, Breed.jsonl(pairs, persona), Breed.trainScript(Breed.baseRepo(AgentModel.fileName(prov))))
                    } catch (e: Exception) { e.message ?: "\u4fdd\u5b58\u5931\u8d25" }
                }) { Text("\u5bfc\u51fa\u8bad\u7ec3\u5305") }
            }
            Text("5. \u6362\u4e0a\u8bad\u7ec3\u597d\u7684\u6a21\u578b", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(enabled = !busy, onClick = { pickModel.launch(arrayOf("*/*")) }) { Text("\u5bfc\u5165\u8bad\u7ec3\u597d\u7684\u6a21\u578b\uff08.gguf\uff09") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = onDone) { Text("\u5b8c\u6210") } })
}
