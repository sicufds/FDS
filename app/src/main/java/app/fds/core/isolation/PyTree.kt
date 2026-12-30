package app.fds.core.isolation

import java.io.File
import org.json.JSONObject

/**
 * 把工作区拿给隔离环境里的 Python：先给全部文件的清单，内容只给用得上的；跑完按清单收回改动。
 * 收回来的东西一律当成不可信的：路径重新检查，改动由这里写，写之前先备份。
 */
internal object PyTree {
    const val MAX_FILES = 20_000
    /** 一次最多给进去、最多收回来这么多内容。 */
    const val BUDGET = 64L * 1024 * 1024
    private const val EXTRA = 2L * 1024 * 1024
    private const val CODE = 300_000L

    /** path 是相对工作区的路径。 */
    class Entry(val path: String, val size: Long, val time: Long)
    class Tree(val root: File, val files: Map<String, Entry>, val dirs: List<String>, /** 文件太多，没有全列。 */ val cut: Boolean)

    /** 一次从一个文件夹里最多拿这么多，拿完让别处先列。 */
    private const val FAIR = 200

    /** 还没列的：一个文件夹，或一个大文件夹剩下的部分。 */
    private class Heap(val order: Int) { val todo = ArrayDeque<Pair<List<File>?, String>>(); var taken = 0 }

    /**
     * 列出工作区。文件太多列不全时，按「files/某某」「repos/某某」这样分堆，每次都让列得最少的那一堆先列：
     * 一堆里有上万个文件，不管是一个大文件夹还是很多小文件夹，都挤不掉别处的。
     */
    fun scan(root: File, max: Int = MAX_FILES, fair: Int = FAIR): Tree {
        val base = root.canonicalFile; val files = LinkedHashMap<String, Entry>(); val dirs = ArrayList<String>(); var cut = false
        val heaps = HashMap<String, Heap>(); val next = java.util.PriorityQueue<Heap>(compareBy<Heap> { it.taken }.thenBy { it.order })
        fun put(at: String, list: List<File>?) { val k = at.split('/', limit = 3).take(2).joinToString("/"); val h = heaps.getOrPut(k) { Heap(heaps.size) }; h.todo.add(list to at); if (h.todo.size == 1) next.add(h) }
        put("", null)
        while (true) {
            val h = next.poll() ?: break; if (files.size + dirs.size >= max) { cut = true; break }
            // 一层一层来：同一堆里先保住离根近的
            val (some, at) = h.todo.first(); val all = some ?: (if (at.isEmpty()) base else File(base, at)).listFiles().orEmpty().sortedBy { it.name }
            for (f in all.take(fair)) {
                if (files.size + dirs.size >= max) { cut = true; break }
                val p = if (at.isEmpty()) f.name else at + "/" + f.name; h.taken++
                // 链接可能指到工作区外面；.git 里的东西脚本用不上，数量又多
                if (f.name == ".git" || java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                if (f.isDirectory) { dirs.add(p); put(p, null) } else if (f.isFile) files[p] = Entry(p, f.length(), f.lastModified())
            }
            if (cut) break
            h.todo.removeFirst(); if (all.size > fair) h.todo.add(all.subList(fair, all.size) to at)
            if (h.todo.isNotEmpty()) next.add(h)
        }
        return Tree(base, files, dirs, cut)
    }

    private val LITERAL = Regex(""""([^"\n]{1,300})"|'([^'\n]{1,300})'""")

    /** 猜这段代码要读哪些文件。猜漏了不要紧：它一打开没给的文件，就补上重跑。 */
    fun choose(tree: Tree, main: String, source: String, budget: Long = BUDGET): Set<String> {
        val out = LinkedHashSet<String>(); var left = budget
        fun add(e: Entry): Boolean { if (e.path in out) return true; if (e.size > left) return false; out.add(e.path); left -= e.size; return true }
        tree.files[main]?.let { add(it) }
        val home = if (main.startsWith("repos/")) main.split('/').take(2).joinToString("/") + "/" else ""
        for (e in tree.files.values) if (e.path.endsWith(".py") && e.size <= CODE && (if (home.isEmpty()) !e.path.startsWith("repos/") && !e.path.startsWith("files/") else e.path.startsWith(home))) add(e)
        val names = HashSet<String>(); val dirs = HashSet<String>()
        for (m in LITERAL.findAll(source)) {
            val t = m.groupValues[1].ifEmpty { m.groupValues[2] }.removePrefix("./").trimEnd('/')
            if (t.isEmpty()) continue
            names.add(t.substringAfterLast('/')); dirs.add(t); val fixed = t.substringBefore('{').substringBefore('*').substringBefore('?').substringBefore('%')
            // 写全了名字的只要那一个；名字里有空缺的，才把整个文件夹带上
            if (fixed != t && '/' in fixed) dirs.add(fixed.substringBeforeLast('/'))
        }
        for (e in tree.files.values) if (e.path.substringAfterLast('/') in names) add(e)
        // 文件夹是猜的：小的先带，最多用掉一半，给后面要补的留地方
        var guess = left / 2
        for (e in tree.files.values.filter { it.path !in out && it.path.substringBeforeLast('/', "") in dirs }.sortedBy { it.size }) { if (e.size > guess) break; if (add(e)) guess -= e.size }
        var spare = minOf(EXTRA, left)
        for (e in tree.files.values.sortedBy { it.size }) { if (e.path.startsWith("repos/") || e.path in out) continue; if (e.size > spare) break; if (add(e)) spare -= e.size }
        return out
    }

    /**
     * 补上刚才没给的，再带上同一个文件夹里同类的，免得一个一个来回。放不下就返回 null。
     * need：到现在为止代码真的打开过的，一个也不能少；have 里其余的是猜的，放不下就让位。
     * wide：已经补过一次还不够，说明代码在翻很多文件：把整个文件夹（仓库就是整个仓库）能带的都带上。
     */
    fun more(tree: Tree, have: Set<String>, need: Collection<String>, wide: Boolean = false, budget: Long = BUDGET): Set<String>? {
        val out = LinkedHashSet<String>(); var left = budget
        for (p in need) { val e = tree.files[p] ?: continue; if (p in out) continue; if (e.size > left) return null; out.add(p); left -= e.size }
        for (p in need) { val dir = p.substringBeforeLast('/', ""); val ext = p.substringAfterLast('.', "")
            for (e in tree.files.values) if (e.path !in out && e.size <= left && e.path.substringBeforeLast('/', "") == dir && e.path.substringAfterLast('.', "") == ext) { out.add(e.path); left -= e.size } }
        if (wide) { val tops = need.map { if (it.startsWith("repos/")) it.split('/').take(2).joinToString("/") + "/" else it.substringBefore('/', "") }.toSet()
            for (e in tree.files.values.sortedBy { it.size }) if (e.path !in out && tops.any { if (it.isEmpty()) !e.path.startsWith("repos/") else e.path.startsWith(it) }) { if (e.size > left) break; out.add(e.path); left -= e.size } }
        for (e in have.mapNotNull { tree.files[it] }.sortedBy { it.size }) if (e.path !in out && e.size <= left) { out.add(e.path); left -= e.size }
        return out
    }

    enum class Kind { DIR, MOVE, WRITE, GONE, NODIR }
    /** at / size：内容在收回来的那一长串里的位置。 */
    class Change(val kind: Kind, val path: String, val from: String = "", val at: Int = 0, val size: Int = 0)
    class Refused(message: String) : Exception(message)

    fun safe(p: String): Boolean = p.isNotEmpty() && p.length <= 1000 && p.none { it < ' ' || it == '\u007f' || it == '\\' } && p.split('/').all { it.isNotEmpty() && it != "." && it != ".." && it != ".git" && it.toByteArray().size <= 255 }

    /** 返回 (改动, 内容总长)。 */
    fun parse(json: String): Pair<List<Change>, Int> {
        val o = JSONObject(json); val total = o.getLong("size"); val a = o.getJSONArray("list")
        if (total !in 0..BUDGET) throw Refused("写入内容超过 ${BUDGET shr 20} MB，未写入。请分次处理")
        if (a.length() > MAX_FILES) throw Refused("改动的文件过多，未写入")
        return (0 until a.length()).map { i ->
            val c = a.getJSONObject(i); val p = c.getString("p"); val from = c.optString("from")
            if (!safe(p) || (from.isNotEmpty() && !safe(from))) throw Refused("文件名无效，未写入：" + p.take(80))
            val kind = when (c.getString("k")) { "dir" -> Kind.DIR; "move" -> Kind.MOVE; "write" -> Kind.WRITE; "gone" -> Kind.GONE; "nodir" -> Kind.NODIR; else -> throw Refused("改动清单无法解析，未写入") }
            val at = c.optLong("at"); val n = c.optLong("n")
            if (at < 0 || n < 0 || at + n > total) throw Refused("改动清单不一致，未写入")
            Change(kind, p, from, at.toInt(), n.toInt())
        } to total.toInt()
    }

    /**
     * 写回工作区。先全部检查、全部备份，都成了才动文件。
     * before：写之前备份这个文件，不能备份就返回原因。
     */
    fun apply(tree: Tree, changes: List<Change>, data: ByteArray, before: (String) -> String?) {
        val root = tree.root
        fun at(p: String): File = File(root, p).also { f ->
            if (!safe(p) || f.canonicalFile != f) throw Refused("路径经过链接或不在工作区内，未写入：$p")
        }
        /** 运行这段时间里，别的智能体或用户可能也在改。 */
        fun untouched(p: String) {
            val f = at(p); val was = tree.files[p]
            if (was == null) { if (f.isDirectory) throw Refused("$p 是文件夹，不能写成文件") else if (f.exists()) throw Refused(if (tree.cut) "$p 已存在，但工作区文件过多，运行前未能核对它，未覆盖。请换一个文件名，或先整理工作区" else "运行期间 $p 已被其他操作创建，未覆盖。请查看后重新运行") }
            else if (!f.isFile || f.length() != was.size || f.lastModified() != was.time) throw Refused("运行期间 $p 已被其他操作修改，未覆盖。请查看后重新运行")
        }
        val moves = changes.filter { it.kind == Kind.MOVE }; val dead = changes.filter { it.kind == Kind.GONE && it.path in tree.files }
        val writes = changes.filter { c -> c.kind == Kind.WRITE && !same(at(c.path), data, c.at, c.size) }
        for (m in moves) if (m.from !in tree.files) throw Refused("改动清单不一致，未写入")
        val touched = (writes.map { it.path } + moves.flatMap { listOf(it.from, it.path) } + dead.map { it.path }).distinct()
        for (p in touched) untouched(p)
        for (c in changes) if (c.kind == Kind.DIR || c.kind == Kind.NODIR) at(c.path)
        for (p in touched) before(p)?.let { throw Refused("撤回备份未完成，已阻止修改：$p。$it") }

        fun made(f: File) { val d = f.parentFile!!; if (!d.isDirectory && !d.mkdirs() && !d.isDirectory) throw Refused("无法新建文件夹：" + d.relativeTo(root).path) }
        // 移动：几个文件可能互相换名字，先都挪到临时名字
        val parked = moves.groupBy { it.from }.map { (from, to) -> val t = temp(File(root, from)); if (!File(root, from).renameTo(t)) throw Refused("无法移动：$from"); t to to }
        for ((t, to) in parked) { for ((i, m) in to.withIndex()) { val f = File(root, m.path); made(f); if (i == to.size - 1) { if (!t.renameTo(f)) throw Refused("无法移动：" + m.from) } else t.copyTo(f, overwrite = true) } }
        val moved = moves.map { it.from }.toSet() - moves.map { it.path }.toSet()
        for (c in dead) if (c.path !in moved) File(root, c.path).let { if (it.exists() && moves.none { m -> m.path == c.path } && !it.delete()) throw Refused("无法删除：" + c.path) }
        for (c in writes) { val f = File(root, c.path); made(f); val t = temp(f)
            try { t.outputStream().use { it.write(data, c.at, c.size) }; if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) throw Refused("写不进去：" + c.path) } }
            catch (e: java.io.IOException) { throw Refused("写不进去：${c.path}（${(e.message ?: "存储空间可能不够").take(80)}）") } finally { t.delete() } }
        for (c in changes) if (c.kind == Kind.DIR) File(root, c.path).mkdirs()
        // 只删空的；里面还有东西（比如 .git）就留着
        for (c in changes.filter { it.kind == Kind.NODIR }.sortedByDescending { it.path.length }) File(root, c.path).let { if (it.isDirectory && it.list().orEmpty().isEmpty()) it.delete() }
    }

    private fun temp(f: File) = File(f.parentFile, ".fds_" + java.util.UUID.randomUUID().toString().take(8))

    private fun same(f: File, data: ByteArray, at: Int, n: Int): Boolean {
        if (!f.isFile || f.length() != n.toLong()) return false
        val now = f.readBytes(); if (now.size != n) return false
        for (i in 0 until n) if (now[i] != data[at + i]) return false
        return true
    }
}
