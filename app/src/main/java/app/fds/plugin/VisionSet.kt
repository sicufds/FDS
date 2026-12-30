package app.fds.plugin

import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 攒训练用的图：一个文件夹，images 里是画面，labels 里是同名的框（YOLO 格式），classes.txt 是有哪几类。
 * 打成的训练包里有数据、说明和可以随便改的训练脚本，拿到有显卡的地方就能跑；手机上不训练。
 */
internal class VisionSet private constructor(val dir: File, val classes: List<String>) {
    private val images = File(dir, "images"); private val labels = File(dir, "labels")
    /** 最近存进去的是第几张。 */
    val last get() = next - 1
    private var next = 1
    var count = 0; private set

    private fun lines(f: Frame, boxes: JsonArray): String {
        if (boxes.size > BOXES) throw VisionError("LIMIT", "一张图最多 $BOXES 个框"); val w = f.width.toDouble(); val h = f.height.toDouble(); val lines = ArrayList<String>()
        for ((i, x) in boxes.withIndex()) { val who = "第 ${i + 1} 个框"; val o = x as? JsonObject ?: VisionBatch.arg("$who 要写成 { box, name }"); val b = VisionTracks.box(o, who); val c = kind(o, who)
            val l = max(0.0, b[0] - f.ox); val t = max(0.0, b[1] - f.oy); val r = min(w, b[2] - f.ox); val d = min(h, b[3] - f.oy); if (r - l < 1 || d - t < 1) continue
            lines.add(String.format(Locale.US, "%d %.6f %.6f %.6f %.6f", c, (l + r) / 2 / w, (t + d) / 2 / h, (r - l) / w, (d - t) / h)) }
        return lines.joinToString("") { it + "\n" }
    }
    private fun image(n: Int) = File(images, String.format(Locale.US, "%06d.jpg", n)).takeIf { n > 0 && it.isFile } ?: throw VisionError("ARG", "没有第 $n 张")
    private fun label(n: Int) = File(labels, String.format(Locale.US, "%06d.txt", n))
    fun numbers(): List<Pair<Int, Int>> = images.list().orEmpty().mapNotNull { if (it.endsWith(".jpg")) it.removeSuffix(".jpg").toIntOrNull() else null }.sorted().map { n -> n to (label(n).takeIf { it.isFile }?.readLines()?.count { it.isNotBlank() } ?: 0) }
    class Seen(val l: Double, val t: Double, val r: Double, val b: Double, val kind: Int)
    fun raw(n: Int): ByteArray = image(n).readBytes()
    /** 框换算成这张图自己的像素。 */
    fun boxes(n: Int, w: Int, h: Int): List<Seen> = label(n).takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { line -> val p = line.trim().split(' ').mapNotNull { it.toDoubleOrNull() }; if (p.size != 5) null else Seen((p[1] - p[3] / 2) * w, (p[2] - p[4] / 2) * h, (p[1] + p[3] / 2) * w, (p[2] + p[4] / 2) * h, p[0].toInt()) }
    /** 换掉一张图的框。f 是 [raw] 解出来的那张。 */
    fun fix(n: Int, f: Frame, boxes: JsonArray): Int { image(n); val t = lines(f, boxes); val part = File(labels, "$n.part"); part.writeText(t); check(part.renameTo(label(n))) { "没有存下来" }; return t.count { it == '\n' } }
    /** 不真的删：挪到 removed 里，打包时不算，后悔了能自己挪回来。 */
    fun remove(n: Int) { val i = image(n); val to = File(dir, "removed").also { check(it.isDirectory || it.mkdirs()) { "文件夹建不了" } }; val l = label(n); if (l.isFile) l.renameTo(File(to, l.name)); check(i.renameTo(File(to, i.name))) { "这张去不掉" }; count-- }

    /** boxes 为空也算一张：告诉模型这里什么都没有。返回写进去几个框。 */
    fun add(f: Frame, boxes: JsonArray, encode: (Frame) -> ByteArray): Int {
        if (count >= IMAGES) throw VisionError("LIMIT", "一个文件夹最多 $IMAGES 张")
        if (dir.usableSpace < SPARE) throw VisionError("LIMIT", "手机剩下的空间不多了，先不存")
        val text = lines(f, boxes); val raw = encode(f)
        // 同一个文件夹可能打开了两次：编号在写之前当场再看一眼，两边轮着写也不会盖掉对方的
        synchronized(locks.getOrPut(dir.canonicalPath) { Any() }) {
        while (listOf(File(images, "%06d.jpg".format(Locale.US, next)), label(next), File(dir, "removed/%06d.jpg".format(Locale.US, next))).any { it.exists() }) { next++; count = minOf(count + 1, IMAGES) }
        if (next > 999_999) throw VisionError("LIMIT", "这个文件夹的编号用完了，请换一个新的文件夹")
        val name = String.format(Locale.US, "%06d", next)
        // 先写框再写图：打包时只认有图的，写到一半断了也不会留下没有框的图
        File(labels, "$name.txt").writeText(text); val part = File(images, "$name.part"); part.writeBytes(raw); check(part.renameTo(File(images, "$name.jpg"))) { "图存不进去" }
        next++; count++ }; return text.count { it == '\n' }
    }
    private fun kind(o: JsonObject, who: String): Int {
        val n = o["name"]; if (n != null && n !is JsonNull) { val t = (n as? JsonPrimitive)?.contentOrNull; return classes.indexOf(t).takeIf { it >= 0 } ?: VisionBatch.arg("$who 的 name「$t」不在 classes 里") }
        val c = o["classId"]; if ((c == null || c is JsonNull) && classes.size > 1) VisionBatch.arg("$who 少了 name，是哪一类？")
        return VisionTracks.number(c, "$who 的 classId", 0.0, classes.size - 1.0, 0.0).let { if (it != Math.rint(it)) VisionBatch.arg("$who 的 classId 要写整数"); it.toInt() }
    }

    /** 第 i 张是不是留着检查用的，不拿去练。 */
    private fun check(i: Int, all: Int) = i / (if (all >= 50) 10 else 2) % 5 == 4
    /** 留着检查的是哪几张。拿去练的里面不能一个框都没有：都被留去检查时，把有框的换一半回来。 */
    internal fun held(all: List<Pair<Int, Int>>): List<Int> {
        val (train, test) = all.withIndex().partition { !check(it.index, all.size) }.let { (a, b) -> a.map { it.value } to b.map { it.value } }
        if (train.any { it.second > 0 }) return test.map { it.first }
        val back = test.filter { it.second > 0 }.let { it.take((it.size + 1) / 2) }
        return (test - back.toSet() + train.take(back.size)).map { it.first }.sorted()
    }
    /** 拿去练的，和留着检查的。 */
    fun split(): kotlin.Pair<List<Int>, List<Int>> { val all = numbers(); if (all.size < 10) throw VisionError("ARG", "才 ${all.size} 张图，至少要 10 张。想要好用，每一类最好有几百张")
        if (all.none { it.second > 0 }) throw VisionError("ARG", "图里一个框都没有，不知道要认什么。先用 f.mark 或 f.find 标出来")
        val kept = held(all).toSet(); return all.map { it.first }.partition { it !in kept } }
    /** 练好的模型存在哪：每次一个新的，不盖掉以前的。 */
    fun model(): File = generateSequence(1) { it + 1 }.map { File(dir, "model-$it.onnx") }.first { !it.exists() }

    class Pack(val file: File, val train: Int, val check: Int)
    /** 每 50 张里拿连着的 10 张做检查：连着的画面长得几乎一样，隔一张抽一张等于拿原题考试。 */
    fun pack(stopped: () -> Boolean = { false }): Pack {
        val all = images.listFiles { f -> f.name.endsWith(".jpg") }.orEmpty().sortedBy { it.name }; if (all.size < 10) throw VisionError("ARG", "才 ${all.size} 张图，至少要 10 张。想要好用，每一类最好有几百张")
        val kept = held(numbers()).toSet(); fun test(i: Int) = all[i].name.removeSuffix(".jpg").toIntOrNull() in kept
        val out = File(dir, PACK); val part = File(dir, "$PACK.part"); var a = 0; var b = 0
        try { ZipOutputStream(part.outputStream().buffered()).use { z ->
            fun put(n: String, d: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(d); z.closeEntry() }
            for ((i, f) in all.withIndex()) { if (stopped()) throw VisionError("CANCELLED", "已停止"); val side = if (test(i)) { b++; "val" } else { a++; "train" }; put("images/$side/${f.name}", f.readBytes()); val l = File(labels, f.nameWithoutExtension + ".txt"); put("labels/$side/${l.name}", if (l.isFile) l.readBytes() else ByteArray(0)) }
            put("data.yaml", ("train: images/train\nval: images/val\nnames:\n" + classes.withIndex().joinToString("") { (i, n) -> "  $i: ${JsonPrimitive(n)}\n" }).toByteArray())
            put("train.py", TRAIN.toByteArray()); put("说明.txt", NOTE.toByteArray()) }
            check(part.renameTo(out)) { "训练包存不进去" } } finally { part.delete() }
        return Pack(out, a, b)
    }

    companion object {
        const val IMAGES = 5000; const val BOXES = 200; const val KINDS = 80; const val PACK = "fds-yolo.zip"; private const val SPARE = 300L * 1024 * 1024
        private const val LIST = "classes.txt"
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

        fun names(l: List<String?>): List<String> { if (l.isEmpty() || l.size > KINDS) VisionBatch.arg("classes 写 1 到 $KINDS 个名字")
            val n = l.map { it?.trim()?.takeIf { s -> s.length in 1..40 && s.none(Char::isISOControl) } ?: VisionBatch.arg("每一类的名字写 1 到 40 个字") }; if (n.toSet().size != n.size) VisionBatch.arg("classes 里有重复的名字"); return n }

        /** 没有就新建；已经攒过的接着攒，后面可以加新的类，前面的不能换。别的文件夹不碰。 */
        fun open(dir: File, classes: List<String>): VisionSet {
            val list = File(dir, LIST); val old = if (list.isFile) names(list.readLines().filter { it.isNotBlank() }) else null
            if (old == null && dir.exists() && (!dir.isDirectory || dir.list().orEmpty().isNotEmpty())) VisionBatch.arg("这个位置已经有别的东西，换一个新的文件夹")
            if (old != null && classes.take(old.size) != old) VisionBatch.arg("这个文件夹里原来的 classes 是 ${old.joinToString("、")}。顺序要一样，新的加在后面")
            for (d in listOf("images", "labels")) File(dir, d).let { check(it.isDirectory || it.mkdirs()) { "文件夹建不了" } }
            if (old != classes) list.writeText(classes.joinToString("") { it + "\n" })
            return VisionSet(dir, classes).also { s -> val have = s.images.list().orEmpty().filter { it.endsWith(".jpg") }; s.count = have.size; s.next = ((have + File(dir, "removed").list().orEmpty()).mapNotNull { it.removeSuffix(".jpg").toIntOrNull() }.maxOrNull() ?: 0) + 1 }
        }

        val TRAIN = """
# FDS 目标检测训练脚本 —— 可以随意修改。
# 用法：kaggle.com 新建 Notebook，右侧设置里打开 GPU 和 Internet，上传 fds-yolo.zip，把这个文件的内容贴进格子里运行。
# 跑完下载 my-yolo.onnx 放进手机，插件里：const m = await model("/sdcard/Download/my-yolo.onnx")，再 m.detect(画面)。
# 注意：这个脚本能读到你在这个笔记本里配置的任何钥匙，只跑你看得懂或信任的脚本。
import glob, json, os, shutil, subprocess, sys, zipfile
subprocess.run([sys.executable, "-m", "pip", "install", "-q", "ultralytics", "onnx", "onnxslim"], check=True)

BASE = "yolo11n.pt"   # 底座。n 最小最快，换成 yolo11s.pt 更准也更慢
SIZE = 640            # 模型看图的大小，32 的倍数。小目标多就加大，嫌慢就改 416 或 320
EPOCHS = 100          # 最多练多少轮，20 轮没有进步会自己停
BATCH = 16            # 显存不够就改小

import torch
from ultralytics import YOLO

work = os.path.abspath("fds-yolo")
shutil.rmtree(work, ignore_errors=True)
zips = glob.glob("/kaggle/input/**/fds-yolo*.zip", recursive=True) + glob.glob("fds-yolo*.zip")
if zips:
    zipfile.ZipFile(zips[0]).extractall(work)
else:  # Kaggle 会把上传的压缩包自动解开
    found = glob.glob("/kaggle/input/**/data.yaml", recursive=True) + glob.glob("data.yaml")
    if not found: sys.exit("没找到 fds-yolo.zip。先在右侧点 Add Input 上传它")
    shutil.copytree(os.path.dirname(os.path.abspath(found[0])), work)
cfg = os.path.join(work, "data.yaml")
text = open(cfg, encoding="utf-8").read()
open(cfg, "w", encoding="utf-8").write("path: " + json.dumps(work) + "\n" + text)

# 屏幕上的东西不会左右颠倒，所以不做镜像
YOLO(BASE).train(data=cfg, imgsz=SIZE, epochs=EPOCHS, batch=BATCH, patience=20, fliplr=0.0, plots=False,
                 device=0 if torch.cuda.is_available() else "cpu", project=os.path.abspath("runs"), name="fds", exist_ok=True)
best = YOLO(os.path.join(os.path.abspath("runs"), "fds", "weights", "best.pt"))
score = best.val(data=cfg, imgsz=SIZE, plots=False).box
shutil.copy(best.export(format="onnx", imgsz=SIZE, opset=17, simplify=True, dynamic=False, half=False, nms=False), "my-yolo.onnx")
print("完成：下载 my-yolo.onnx。检查用的图上，准确程度（mAP50）是 %.2f，1 是满分" % score.map50)
""".trimStart()

        private val NOTE = """
1. 打开 kaggle.com，新建 Notebook，右侧设置打开 GPU 和 Internet（要先验证手机号）。
2. 点 Add Input，上传 fds-yolo.zip。
3. 把 train.py 的内容贴进一个格子里运行，等它说「完成」。
4. 下载 my-yolo.onnx，放进手机的下载文件夹。
5. 插件里：const m = await model("/sdcard/Download/my-yolo.onnx")，再 const d = await m.detect(画面)。

图是从你的屏幕上存下来的，上传前看一眼 images 里有没有不想给别人看的。
训练用的 Ultralytics YOLO 是 AGPL-3.0 许可。自己用没关系，要把模型公开发布或商用，先看它的许可要求。
""".trimStart()
    }
}
