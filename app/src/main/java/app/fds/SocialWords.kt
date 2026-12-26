package app.fds

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 1.9.205：陪伴/出门功能删掉后，留下仍在用的三样东西。
 * SocialWords：哪些按钮算「社交互动」（发送、点赞、关注……），审批和 AI 自己账号的次数上限都靠它。
 */
/** 哪些按钮算社交互动。纯逻辑，有测试。 */
object SocialWords {
    private val WORDS = listOf(
        "发送", "发布", "发表", "回复", "发弹幕", "点赞", "关注", "收藏", "投币", "三连", "转发", "分享",
        "私信", "加好友", "举报", "充电", "打赏", "送礼", "赞赏", "订阅", "加入书架", "拉黑",
        "send", "post", "reply", "like", "follow", "subscribe", "share", "repost", "retweet"
    )

    /**
     * summary 是“在 包名 里点击「文字」”或“点击「名字」（按钮）”这样的说明。只看被点的那段文字：
     * 短的（20 字以内，多半是按钮）带上面的词就算互动；长的是帖子、视频标题这类内容，标题里有“分享”“关注”也照样能点开看。
     * 没有文字的控件也不点（可能是点赞的小红心），出门时看不清的东西宁可不碰。
     */
    fun social(summary: String): Boolean {
        val after = summary.substringAfter("点击", summary)
        val label = (Regex("「(.*?)」").find(after)?.groupValues?.get(1) ?: after).trim().lowercase()
        if (label.isEmpty() || label == "无文字的控件") return true
        if (label.length > 20) return false
        return WORDS.any { label.contains(it) }
    }
}


/** 最近在前台的应用（无障碍服务更新）。 */
object ForegroundApp {
    @Volatile var last = ""
    @Volatile var at = 0L
    fun seen(pkg: String) { last = pkg; at = System.currentTimeMillis() }
}

/** 「回来接着做」的闹钟。以前借用出门功能的接收器。 */
class LaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Later.ACTION) try {
            // 接上了：做完之前别让手机睡过去
            if (Later.fire(context, intent.getIntExtra("id", -1))) (context.applicationContext as? FdsApp)?.let { app ->
                AwakeHold.go(context, 30 * 60_000L) { val end = android.os.SystemClock.elapsedRealtime() + 30 * 60_000L; while (app.runner.taskBusy && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(1000) } }
        } catch (e: Exception) { }
    }
}
