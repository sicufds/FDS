package app.fds

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** A normal page that shows an approval or a question while floating windows are hidden by the system. */
class PromptActivity : Activity() {
    private var req: PromptBridge.Req? = null
    private var done = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val r = PromptBridge.pending
        if (r == null) {
            finish()
            return
        }
        app.fds.tools.screen.TouchShield.releaseForUser(this)
        req = r
        // 等的时间到了，页面跟着关掉：留在屏幕上的「允许」点了也不会生效，会让人以为同意了
        r.close = { runOnUiThread { if (!isFinishing) finish() } }
        val approval = r.approval; val card = r.card
        if (approval != null && card != null) {
            // 设置等页面会隐藏悬浮窗，改用这个整页确认；内容和悬浮窗是同一份
            place(ApprovalCard.view(this, card, (resources.displayMetrics.heightPixels * 0.45).toInt()) { c -> finishWith { approval.complete(c) } })
            return
        }
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(24), dp(24), dp(16))
        box.background = GradientDrawable().apply {
            setColor(ViewLook.panel()); setStroke(2, ViewLook.stroke())
            cornerRadius = dp(16).toFloat()
        }
        val title = TextView(this)
        title.text = r.title
        title.setTextColor(ViewLook.text())
        title.textSize = 18f
        val body = TextView(this)
        body.text = r.body
        body.setTextColor(ViewLook.text())
        body.textSize = 16f
        body.setPadding(0, dp(10), 0, dp(10))
        box.addView(title)
        box.addView(body)

        val answer = r.answer
        if (answer != null) {
            if (r.options.isNotEmpty()) {
                for (o in r.options) box.addView(button(o) { finishWith { answer.complete(o) } })
            } else {
                val edit = EditText(this)
                edit.setTextColor(ViewLook.text())
                edit.setHintTextColor(ViewLook.hint())
                edit.hint = "输入你的回答"
                edit.setBackgroundColor(ViewLook.field())
                edit.setPadding(dp(12), dp(8), dp(12), dp(8))
                box.addView(edit)
                box.addView(button("确定", true) {
                    val t = edit.text.toString().trim()
                    finishWith { answer.complete(if (t.isEmpty()) null else t) }
                })
            }
            box.addView(button("取消") { finishWith { answer.complete(null) } })
        }
        place(box)
    }

    private fun place(box: android.view.View) = setContentView(ApprovalCard.page(this, box))

    private fun button(text: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val b = ViewLook.button(this, primary)
        b.text = text
        b.setOnClickListener { onClick() }
        return b
    }

    private fun finishWith(complete: () -> Unit) {
        done = true
        complete()
        finish()
    }

    override fun onDestroy() {
        // Closed without answering (back button, swipe away): treat as "no".
        // 转屏等原因重建时页面会马上回来，请求仍在等待，不算拒绝
        if (!done && !isChangingConfigurations) {
            req?.approval?.complete(0)
            req?.answer?.complete(null)
        }
        super.onDestroy()
    }
}
