package app.fds

import android.content.Context
import android.content.pm.ApplicationInfo
import app.fds.assistant.AssistantEmotion
import java.util.Calendar

/** What Lumi says and shows when the user has been in a kind of app for a while. */
class AppReaction(val lines: List<String>, val emotion: AssistantEmotion, val scene: String = "")

/**
 * Knows which kind of app is in front (only the package name is used; no screen content is read or stored)
 * and decides when Lumi should say something. All lines are fixed text, so this costs nothing.
 */
object AppWatcher {
    private var curPkg: String? = null
    private var curCat: String? = null
    private var catStart = 0L
    private val lastFired = HashMap<String, Long>()
    private var lastAny = 0L

    private val VIDEO = listOf("bilibili", "aweme", "douyin", "kuaishou", "youtube", "xhs", "xiaohongshu", "tiktok", "ugc", "huoshan")
    private val WORK = listOf("dingtalk", "lark", "feishu", "wps", "office", "slack", "notion", "teams")
    private val FOOD = listOf("meituan", "me.ele", "eleme")

    private fun classify(context: Context, pkg: String): String? {
        val p = pkg.lowercase()
        if (p == context.packageName || "inputmethod" in p || "systemui" in p || p == "android") return null
        if ("launcher" in p || p.endsWith(".home")) return "home"
        if (FOOD.any { it in p }) return "food"
        if (VIDEO.any { it in p }) return "video"
        if (WORK.any { it in p }) return "work"
        try {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            if (info.category == ApplicationInfo.CATEGORY_GAME) return "game"
        } catch (e: Throwable) {
            // unknown app: no category
        }
        return "other"
    }

    /** Called from the accessibility service whenever a window comes to the front. */
    @Synchronized
    fun onWindow(context: Context, pkg: String, now: Long = System.currentTimeMillis()) {
        val cat = classify(context, pkg) ?: return
        curPkg = pkg
        if (cat != curCat) {
            curCat = cat
            catStart = now
        }
    }

    /** Called about once a minute. Returns something to say, or null. */
    @Synchronized
    fun tick(now: Long = System.currentTimeMillis()): AppReaction? {
        val cat = curCat ?: return null
        if (now - lastAny < 3 * MIN) return null
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val late = hour >= 23 || hour <= 4
        val stayed = now - catStart
        val reaction: AppReaction
        val key: String
        val cooldown: Long
        when {
            cat == "video" && stayed >= (if (late) 15 else 25) * MIN -> {
                key = "video"; cooldown = 40 * MIN
                reaction = AppReaction(
                    if (late) listOf("还在刷呀……都这么晚了，眼睛要抗议了哦。", "再刷下去就要天亮啦，放下手机好不好？")
                    else listOf("刷了好一会儿了呢，起来动一动、看看远处吧。", "视频好看是好看……不过该歇歇眼睛啦。"),
                    if (late) AssistantEmotion.WORRIED else AssistantEmotion.TSUNDERE,
                    "用户刷视频类应用已经连续约 " + (stayed / MIN) + " 分钟" + (if (late) "，而且已经很晚了" else "") + "，你想提醒他休息一下。"
                )
            }
            cat == "game" && stayed >= 40 * MIN -> {
                key = "game"; cooldown = 45 * MIN
                reaction = AppReaction(
                    listOf("玩了挺久了，喝口水、活动一下手指吧。", "加油～不过也别忘了休息，输赢都不急在这一会儿。"),
                    AssistantEmotion.PROUD,
                    "用户在玩游戏，已经约 " + (stayed / MIN) + " 分钟，你想给他加油并提醒别太累。"
                )
            }
            cat == "work" && stayed >= 1 * MIN -> {
                key = "work"; cooldown = 120 * MIN
                reaction = AppReaction(
                    listOf("开始工作啦？我给你倒杯咖啡～加油！", "专注模式开启。累了就叫我。"),
                    AssistantEmotion.HAPPY,
                    "用户刚打开工作类软件，你想鼓励他。"
                )
            }
            cat == "food" && late && stayed >= 3 * MIN -> {
                key = "food"; cooldown = 30 * MIN
                reaction = AppReaction(
                    listOf("这么晚还在看吃的呀？明天体重秤会抗议的哦……", "夜宵诱惑很大对不对？要不要忍一忍，明天再吃？"),
                    AssistantEmotion.SURPRISED,
                    "用户深夜在看外卖，你想俏皮地劝他别吃夜宵。"
                )
            }
            else -> return null
        }
        if (now - (lastFired[key] ?: 0L) < cooldown) return null
        lastFired[key] = now
        lastAny = now
        return reaction
    }

    private const val MIN = 60_000L
}

/** Closeness: grows with use. Only a number and a streak, stored on the phone. */
object Bond {
    fun xp(context: Context): Int = prefs(context).getInt("bond_xp", 0)
    fun level(xp: Int): Int = Math.sqrt(xp / 10.0).toInt() + 1
    fun streak(context: Context): Int = prefs(context).getInt("bond_streak", 0)
    fun gapDays(context: Context): Int = prefs(context).getInt("bond_gap", 0)

    /** Adds points. Returns the new level if it went up, otherwise null. */
    fun add(context: Context, points: Int): Int? {
        val p = prefs(context)
        val before = level(p.getInt("bond_xp", 0))
        val now = p.getInt("bond_xp", 0) + points
        p.edit().putInt("bond_xp", now).apply()
        val after = level(now)
        return if (after > before) after else null
    }

    /** Once per day: keeps the streak of days together and gives a few points. Returns the new level if it went up. */
    fun checkIn(context: Context): Int? {
        val p = prefs(context)
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        val last = p.getInt("bond_day", 0)
        if (last == today) return null
        // 记下离上次来过了几天（久未使用时问候会不一样）
        val epochToday = java.time.LocalDate.now().toEpochDay()
        val lastEpoch = p.getLong("bond_epoch", 0L)
        p.edit().putInt("bond_gap", if (lastEpoch > 0) (epochToday - lastEpoch).toInt() else 0)
            .putLong("bond_epoch", epochToday).apply()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val yesterday = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        val streak = if (last == yesterday) p.getInt("bond_streak", 0) + 1 else 1
        p.edit().putInt("bond_day", today).putInt("bond_streak", streak).apply()
        return add(context, 3 + minOf(streak, 5))
    }

    private fun prefs(context: Context) = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
}
