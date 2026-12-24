package app.fds.tools.screen

/** A rectangle in screen pixels. */
data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
    val cx: Int get() = (l + r) / 2
    val cy: Int get() = (t + b) / 2
    fun contains(x: Int, y: Int): Boolean = x in l..r && y in t..b
    fun area(): Long = maxOf(0, r - l).toLong() * maxOf(0, b - t)
}

/** One thing on screen. source: node (accessibility tree), ocr (read from the picture), node+ocr (node box, label from the picture). */
data class Element(val box: Box, val label: String, val type: String, val source: String)

/** Merges accessibility nodes with text found by OCR into one list. Pure logic, no Android classes. */
object ElementMerge {
    const val NO_LABEL = "(无文字)"

    fun merge(nodes: List<Element>, ocr: List<Pair<Box, String>>, max: Int = 80): List<Element> {
        val out = ArrayList<Element>()
        val used = BooleanArray(ocr.size)
        for (n in nodes) {
            if (n.label != NO_LABEL) {
                out.add(n)
                // OCR text that sits inside a labelled node is the same thing, not a new one.
                for ((i, o) in ocr.withIndex()) if (n.box.contains(o.first.cx, o.first.cy)) used[i] = true
                continue
            }
            // Unlabelled node (an icon): take the text found inside it, smallest box first.
            val hit = ocr.withIndex().filter { (i, o) -> !used[i] && n.box.contains(o.first.cx, o.first.cy) }
            if (hit.isEmpty()) {
                out.add(n)
            } else {
                for (h in hit) used[h.index] = true
                out.add(n.copy(label = hit.joinToString(" ") { it.value.second }.take(40), source = "node+ocr"))
            }
        }
        for ((i, o) in ocr.withIndex()) {
            if (!used[i]) out.add(Element(o.first, o.second.take(40), "text", "ocr"))
        }
        // Top to bottom, then left to right (rows within 20 px count as one row).
        return out.sortedWith(compareBy({ it.box.cy / 20 }, { it.box.cx })).take(max)
    }
}
