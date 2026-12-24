package app.fds

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * 1.9.102 改设置要有交互感：先问一句「确定吗」，改完再告诉你「已改为…」。
 * 以前点一下就直接改了，不知道改没改、改成了什么。
 */
class ConfirmState {
    var pending by mutableStateOf<Triple<String, String, () -> Unit>?>(null)
    fun ask(title: String, message: String, onOk: () -> Unit) { pending = Triple(title, message, onOk) }
}

@Composable
fun rememberConfirm(): ConfirmState {
    val s = remember { ConfirmState() }
    s.pending?.let { (title, message, ok) ->
        AlertDialog(
            onDismissRequest = { s.pending = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { s.pending = null; ok() }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { s.pending = null }) { Text("取消") } }
        )
    }
    return s
}

fun done(c: Context, msg: String) {
    try { android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show() } catch (e: Throwable) { }
}

/** 开关的名字去掉括号里的说明，用在确认框里。 */
fun shortName(label: String) = label.substringBefore("（").substringBefore("(").trim().take(24)
