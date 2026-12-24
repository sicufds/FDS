package app.fds

import android.content.Context
import android.view.View
import android.widget.ScrollView

/** 高度最多 [maxHeightPx] 的滚动区：内容短就贴合内容，内容长就在区域里滑动，下面的按钮永远露在屏幕上。 */
class MaxHeightScrollView(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
    init {
        isVerticalScrollBarEnabled = true
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST))
    }
}
