package app.fds.plugin

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** 在手机上写代码的几件小事：换行保持缩进、点一下插入符号、把中文符号换成英文。 */
internal object CodeEdit {
    /** 按键条：显示的字 → 插入的文字，| 是插入后光标的位置。 */
    val KEYS = listOf("fds" to "await fds(\"|\")", "print" to "print(|)", "( )" to "(|)", "\" \"" to "\"|\"", "{ }" to "{\n  |\n}", "+" to " + |", "=" to " = |", "." to ".|", "," to ", |", "[ ]" to "[|]", "`" to "`|`", "\${ }" to "\${|}", ";" to ";|", "//" to "// |", "<" to "<|", ">" to ">|", "!" to "!|")

    fun insert(v: TextFieldValue, key: String): TextFieldValue {
        val at = key.indexOf('|').let { if (it < 0) key.length else it }; val a = v.selection.min; val b = v.selection.max
        val pad = indent(v.text, a); val head = key.take(at).replace("\n", "\n$pad"); val tail = key.drop(at + 1).replace("\n", "\n$pad")
        // 选中了一段再点成对的符号：把这段包起来
        val held = v.text.substring(a, b); val caret = a + head.length + held.length
        return TextFieldValue(v.text.take(a) + head + held + tail + v.text.drop(b), TextRange(caret))
    }

    private fun indent(text: String, at: Int) = text.take(at).substringAfterLast('\n').takeWhile { it == ' ' }

    /** 输入法刚打进一个换行：接着上一行的缩进，上一行以 { 结尾就再进两格。 */
    fun typed(old: TextFieldValue, new: TextFieldValue): TextFieldValue {
        val at = new.selection.start
        if (!new.selection.collapsed || new.text.length != old.text.length + 1 || at < 1 || new.text[at - 1] != '\n' || new.text.removeRange(at - 1, at) != old.text) return new
        val before = new.text.take(at - 1)
        val pad = indent(before, before.length) + if (before.trimEnd(' ').endsWith("{")) "  " else ""
        return if (pad.isEmpty()) new else TextFieldValue(new.text.take(at) + pad + new.text.drop(at), TextRange(at + pad.length))
    }
}
