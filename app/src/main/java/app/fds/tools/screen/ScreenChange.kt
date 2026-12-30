package app.fds.tools.screen

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 动作做完，屏幕变成了什么样。FDS 跑在真手机上，这是 AI 最值钱的反馈：
 * 每次点击、滑动、长按、返回之后，FDS 自己等界面反应并稳定下来，把“新出现的字、消失的字、换到了哪个应用、
 * 一闪而过的提示（toast）”直接放进结果，AI 不用再专门读一遍屏幕，也不会把“没反应”当成成功。
 * 只比较看得见的文字：游戏和自绘界面可能变了但文字没变，所以“没变化”是提示，不是定论。
 */
object ScreenChange {
    /**
     * 某一刻屏幕上的应用和看得见的文字（不含密码框）。thumb 是整屏的灰度缩略图（宽 TW 格），
     * 用来发现“文字没变、画面变了”的情况——计算器显示屏、游戏、自绘界面的字读屏读不到。
     */
    class Snap(val pkg: String, val texts: List<String>, val thumb: IntArray? = null, /** 开关、勾选、选中的样子：文字不变，这些也算变化。 */ val states: String = "") {
        val sig: Int = (pkg + "|" + texts.joinToString("\n") + "|" + states).hashCode()
        val at: Long = System.currentTimeMillis()
    }

    const val TW = 72

    /** image=true 时顺便截一张缩略图（多花一两百毫秒），点击、滑动这类动作用。 */
    fun snap(service: FdsAccessibilityService, image: Boolean = false): Snap? {
        val root = try { service.rootInActiveWindow } catch (e: Exception) { null } ?: return null
        val out = ArrayList<String>(); val states = StringBuilder()
        fun rec(n: AccessibilityNodeInfo, d: Int, at: String) {
            if (d > 40 || out.size > 600) return
            if (n.isVisibleToUser && (n.isCheckable || n.isSelected)) states.append(if (n.isChecked) 'c' else '-').append(if (n.isSelected) 's' else '-').append(at).append(';')   // 记下是哪一个：选中的从甲换到乙，样子加起来是一样的
            if (n.isVisibleToUser && !n.isPassword) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) out.add(t.take(60))
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { rec(it, d + 1, "$at.$i") }
        }
        rec(root, 0, "")
        return Snap(root.packageName?.toString() ?: "", out, if (image) thumb(service) else null, states.toString())
    }

    /** 截屏缩成 TW 格宽的灰度图，只在本机比较，不保存、不发出去。截不了（旧系统、受保护的画面）返回 null。 */
    fun thumb(service: FdsAccessibilityService): IntArray? {
        val bmp = try { ScreenOcr.capture(service) } catch (e: Throwable) { null } ?: return null
        return try {
            val h = (TW * bmp.height / bmp.width).coerceAtLeast(1)
            val small = android.graphics.Bitmap.createScaledBitmap(bmp, TW, h, true)
            val px = IntArray(TW * h)
            small.getPixels(px, 0, TW, 0, 0, TW, h)
            if (small !== bmp) small.recycle()
            IntArray(px.size) { PHash.luma(px[it]).toInt() }
        } catch (e: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    /**
     * 两张同样大小的缩略图有没有明显不同：去掉最上面的状态栏（时间、电量会变）和最下面的导航条，
     * 亮度差超过 28 的格子有 minCells 个以上才算变了（光标闪一下、细微动画不算）。纯逻辑，方便测试。
     */
    fun visualChanged(a: IntArray, b: IntArray, w: Int = TW, minCells: Int = 6): Boolean {
        if (a.size != b.size) return true
        val h = a.size / w
        val top = (h * 0.05).toInt()
        val bottom = h - (h * 0.04).toInt()
        var n = 0
        for (y in top until bottom) {
            for (x in 0 until w) {
                if (kotlin.math.abs(a[y * w + x] - b[y * w + x]) > 28) {
                    n++
                    if (n >= minCells) return true
                }
            }
        }
        return false
    }

    /** 点一下之后完全没有反应：文字、勾选状态、画面都和之前一样。拿不准就算有反应，免得再点一次把开关拨回去。 */
    fun untouched(service: FdsAccessibilityService, before: Snap): Boolean {
        val now = snap(service) ?: return false
        if (now.sig != before.sig) return false
        // 截不到画面就没法证明「没反应」：不补点
        return !visualChanged(before.thumb ?: return false, thumb(service) ?: return false)
    }

    fun signature(service: FdsAccessibilityService): Int? = snap(service)?.sig

    /** 纯文字比较：after 里新出现的（按屏幕顺序）、before 里不见了的。去重、截短。 */
    fun diff(before: List<String>, after: List<String>, maxNew: Int = 10, maxGone: Int = 6): Pair<List<String>, List<String>> {
        val b = before.toHashSet()
        val a = after.toHashSet()
        fun pick(src: List<String>, other: Set<String>, max: Int) = src.asSequence()
            .filter { it.isNotBlank() && it !in other }
            .map { it.replace('\n', ' ').take(40) }
            .distinct().take(max).toList()
        return pick(after, b, maxNew) to pick(before, a, maxGone)
    }

    /** 新出现的和消失的只差在数字上（“26 分钟后”→“25 分钟后”、计时器在走）：不算这一步造成的变化。纯逻辑，方便测试。 */
    fun numbersOnly(new: List<String>, gone: List<String>): Boolean {
        if (new.isEmpty() || new.size != gone.size) return false
        fun shape(l: List<String>) = l.map { it.replace(Regex("\\d+"), "#") }.sorted()
        return shape(new) == shape(gone)
    }

    private fun nap(ms: Long): Boolean = try { Thread.sleep(ms); true } catch (e: InterruptedException) { false }

    /**
     * 等界面反应（最多约 1.2 秒），有反应就再等它稳定（连续两次一样，最多约 1.5 秒），然后把变化写进结果。
     * noChange：没变化时给 AI 的话（比如滚动时“滚不动了”），不给就用默认的。
     */
    fun report(service: FdsAccessibilityService, before: Snap?, out: JsonObjectBuilder, noChange: String? = null) {
        if (before == null) return
        var after: Snap? = null
        var changed = false
        for (i in 0 until 4) {
            if (!nap(300)) return
            val now = snap(service) ?: continue
            after = now
            if (now.sig != before.sig) { changed = true; break }
        }
        if (changed) {
            var last = after?.sig
            for (i in 0 until 5) {
                if (!nap(300)) break
                val now = snap(service) ?: break
                after = now
                if (now.sig == last) break
                last = now.sig
            }
        }
        // 文字没变：再看画面变没变（计算器显示屏、游戏、自绘界面）
        var visualOnly = false
        if (!changed && before.thumb != null) {
            val now = thumb(service)
            if (now != null && visualChanged(before.thumb, now)) { changed = true; visualOnly = true }
        }
        out.put("screen_changed", changed)
        if (HandWatch.touchedSince(before.at)) out.put("user_touched", "这几秒用户也碰了屏幕，变化不一定是这一步造成的")
        if (visualOnly) {
            out.put("visual_only", true)
            out.put("note", "读屏的文字没变，但画面变了（多半是自绘的地方，比如计算器显示屏、游戏）。看不出具体变成了什么；关键结果用 screen.read_image 看一眼，别重复点。")
            return
        }
        val toasts = FdsAccessibilityService.toastsSince(before.at - 300)
        if (toasts.isNotEmpty()) out.putJsonArray("toast") { for (t in toasts) add(t) }
        val a = after
        if (changed && a != null) {
            if (a.pkg != before.pkg) out.put("app_now", a.pkg)
            if (ScreenPrivacy.isReadProtected(a.pkg)) {
                out.put("note", "现在是不让 FDS 读的应用（付款类，或用户设了不让 AI 用的），里面的文字不读。")
                return
            }
            val (new, gone) = diff(before.texts, a.texts)
            // 滑动、返回之后只有数字变了（时间、倒计时在自己跳）：其实没动
            if (noChange != null && a.pkg == before.pkg && numbersOnly(new, gone)) {
                out.put("screen_changed", false)
                out.put("note", noChange + "（仅时间、计数等数字自动变化）")
                return
            }
            if (new.isNotEmpty()) out.putJsonArray("appeared") { for (t in new) add(t) }
            if (gone.isNotEmpty()) out.putJsonArray("gone") { for (t in gone) add(t) }
            if (new.isEmpty() && gone.isEmpty()) out.put("note", "界面有变化（顺序或数量变化），没有新文字。")
        }
        if (!changed) out.put("note", when {
            toasts.isNotEmpty() -> "界面未变化，但弹出了提示（见 toast），请据此判断为未成功。"
            noChange != null -> noChange
            else -> "做完后界面文字没有变化：可能没点中、还在加载，或这个控件本来没反应（游戏/自绘界面看不出文字变化）。别当成已成功，也别原样重复：换个元素或位置、先滚动找，或 screen.wait_for 等一下。"
        })
    }

    /** 打开应用后看一眼：是不是真的到了这个应用、首屏上有哪些字。 */
    fun glance(service: FdsAccessibilityService, expectPkg: String, out: JsonObjectBuilder) {
        var s: Snap? = null
        var last: Int? = null
        // 应用刚启动常常先是白屏或启动图，等文字出来并稳定
        for (i in 0 until 8) {
            if (!nap(300)) break
            val now = snap(service) ?: continue
            s = now
            if (now.pkg == expectPkg && now.texts.size >= 3 && now.sig == last) break
            last = now.sig
        }
        val now = s
        val ok = now != null && now.pkg == expectPkg
        out.put("verified", ok)
        if (now == null) return
        if (!ok) {
            out.put("app_now", now.pkg)
            out.put("note", "打开后屏幕上不是这个应用（可能被系统拦了、弹了权限框，或者打开得慢）。先 screen.read 看看现在是什么。")
            return
        }
        if (ScreenPrivacy.isReadProtected(now.pkg)) return
        val first = now.texts.asSequence().map { it.replace('\n', ' ').take(30) }.distinct().take(12).toList()
        if (first.isNotEmpty()) out.putJsonArray("first_screen") { for (t in first) add(t) }
    }
}
