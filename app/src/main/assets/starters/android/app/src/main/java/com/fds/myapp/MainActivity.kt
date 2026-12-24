package com.fds.myapp

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 你的第一个应用。整个界面都在这里用代码画出来。
 * 想加功能，直接在 FDS 的开发模式里说，比如“加一个记事本”“把背景改成蓝色”。
 */
class MainActivity : Activity() {
    private var count = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        count = savedInstanceState?.getInt("count") ?: 0

        val title = TextView(this).apply {
            text = "你好！这是我的第一个应用"
            textSize = 24f
            setTextColor(Color.parseColor("#222222"))
            gravity = Gravity.CENTER
        }
        val counter = TextView(this).apply {
            textSize = 48f
            setTextColor(Color.parseColor("#5B4FE0"))
            gravity = Gravity.CENTER
        }
        fun show() { counter.text = count.toString() }
        show()
        val button = Button(this).apply {
            text = "点我 +1"
            setOnClickListener { count++; show() }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.WHITE)
            addView(title)
            addView(counter)
            addView(button)
        }
        setContentView(root)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("count", count)
    }
}
