package app.fds

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * AI 的时间观念。模型自己不知道现在几点、过了多久、那件事是哪天的——这些都由 FDS 告诉它：
 * 每个任务开头写上“现在”（日期、星期、上午下午、时刻），聊天记录和往事带上是什么时候，
 * 做任务时隔一阵提醒它已经做了多久。纯文字，方便测试。
 */
object TimeSense {
    private val WEEK = arrayOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")

    /** 一天里的哪个时段。 */
    fun period(hour: Int): String = when (hour) {
        in 0..4 -> "深夜"
        in 5..7 -> "清晨"
        in 8..11 -> "上午"
        12 -> "中午"
        in 13..17 -> "下午"
        in 18..19 -> "傍晚"
        else -> "晚上"
    }

    private fun cal(t: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone, Locale.CHINA).apply { timeInMillis = t }

    private fun hm(c: Calendar) = String.format(Locale.US, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))

    /** “2026年11月28日 星期六 上午 11:01”。 */
    fun now(t: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): String {
        val c = cal(t, zone)
        return c.get(Calendar.YEAR).toString() + "年" + (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 " +
            WEEK[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + period(c.get(Calendar.HOUR_OF_DAY)) + " " + hm(c)
    }

    /** 聊天记录、往事旁边标的时间：“11月27日 星期五 22:10”。 */
    fun stamp(t: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = cal(t, zone)
        return (c.get(Calendar.MONTH) + 1).toString() + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 " + WEEK[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + hm(c)
    }

    /** 一段时长的人话：“40 秒”“4 分 10 秒”“2 小时 5 分”“3 天”。 */
    fun span(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> "$s 秒"
            s < 3600 -> (s / 60).toString() + " 分" + (if (s % 60 > 0) " " + (s % 60) + " 秒" else "")
            s < 86400 -> (s / 3600).toString() + " 小时" + (if ((s % 3600) / 60 > 0) " " + (s % 3600) / 60 + " 分" else "")
            else -> (s / 86400).toString() + " 天"
        }
    }

    /** 某件事离现在多久：“刚刚”“25 分钟前”“3 小时前”“昨天 22:10”“3 天前（11月25日）”。 */
    fun ago(t: Long, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): String {
        val d = now - t
        if (d < 60_000) return "刚刚"
        if (d < 3_600_000) return (d / 60_000).toString() + " 分钟前"
        val days = dayIndex(now, zone) - dayIndex(t, zone)
        return when {
            days == 0L -> (d / 3_600_000).toString() + " 小时前"
            days == 1L -> "昨天 " + hm(cal(t, zone))
            days == 2L -> "前天 " + hm(cal(t, zone))
            else -> days.toString() + " 天前（" + (cal(t, zone).get(Calendar.MONTH) + 1) + "月" + cal(t, zone).get(Calendar.DAY_OF_MONTH) + "日）"
        }
    }

    private fun dayIndex(t: Long, zone: TimeZone): Long = (t + zone.getOffset(t)) / 86_400_000L

    /**
     * 每个任务开头的一行：现在是什么时候；离上次和用户说话超过一小时，也说一声过了多久；
     * 用户允许的话，再加上接下来 12 小时的日程。
     */
    fun header(lastTalk: Long? = null, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault(), agenda: List<String> = emptyList()): String {
        val gap = if (lastTalk != null && lastTalk in 1 until now && now - lastTalk >= 3_600_000L)
            "；距离上次和用户说话过了 " + span(now - lastTalk) else ""
        val plan = if (agenda.isEmpty()) "" else "\n【接下来的日程】" + agenda.joinToString("；")
        return "【现在】" + now(now, zone) + gap + plan + "\n"
    }

    private fun cnNum(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        val d = mapOf('一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        if (s == "十") return 10
        if (s.length == 1) return d[s[0]]
        if (s.startsWith("十")) return d[s[1]]?.let { 10 + it }
        if (s.endsWith("十") && s.length == 2) return d[s[0]]?.let { it * 10 }
        if (s.length == 3 && s[1] == '十') return d[s[0]]?.let { a -> d[s[2]]?.let { a * 10 + it } }
        return null
    }

    /**
     * 1.9.8：用户说“再过 45 分钟 / 2 小时 38 分钟 / 10 天”，FDS 先算好准确时刻交给 AI（模型心算常常差一小时）。
     * 句子里写了具体时刻（如 17:47）就从那个时刻算。没有这类说法返回空串。
     */
    fun relHints(text: String, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): String {
        val out = ArrayList<String>()
        val unitRe = Regex("([\\d一二两三四五六七八九十]+|半)\\s*个?\\s*(小时|钟头|分钟|分|天)")
        val phraseRe = Regex("(?:再过|过|之后|以后)?\\s*((?:([\\d一二两三四五六七八九十]+|半)\\s*个?\\s*(?:小时|钟头|分钟|分|天)\\s*)+)(?:后|以后|之后)?")
        val base = Regex("(\\d{1,2})[:：](\\d{2})").find(text)?.let { m ->
            Calendar.getInstance(zone).apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt()); set(Calendar.MINUTE, m.groupValues[2].toInt()); set(Calendar.SECOND, 0) }.timeInMillis
        }
        for (m in phraseRe.findAll(text)) {
            if (!Regex("再过|过|后|以后|之后").containsMatchIn(text.substring(maxOf(0, m.range.first - 2), minOf(text.length, m.range.last + 3)))) continue
            var minutes = 0L; var days = 0
            for (u in unitRe.findAll(m.groupValues[1])) {
                val n = if (u.groupValues[1] == "半") -1 else cnNum(u.groupValues[1]) ?: continue
                when (u.groupValues[2]) {
                    "小时", "钟头" -> minutes += if (n < 0) 30 else n * 60L
                    "分钟", "分" -> minutes += if (n < 0) 0 else n.toLong()
                    "天" -> days += if (n < 0) 0 else n
                }
            }
            if (minutes == 0L && days == 0) continue
            val from = base ?: now
            val c = cal(from, zone).apply { add(Calendar.MINUTE, minutes.toInt()); add(Calendar.DAY_OF_MONTH, days) }
            val week = "日一二三四五六"[c.get(Calendar.DAY_OF_WEEK) - 1]
            val dayDiff = (c.timeInMillis + zone.getOffset(c.timeInMillis)) / 86_400_000L - (from + zone.getOffset(from)) / 86_400_000L
            val what = m.groupValues[1].trim()
            val res = if (days > 0 && minutes == 0L) (c.get(Calendar.MONTH) + 1).toString() + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 星期" + week
                else (if (dayDiff == 1L) "明天 " else if (dayDiff > 1) (c.get(Calendar.MONTH) + 1).toString() + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 " else "") + hm(c)
            out.add((if (base != null) "从 " + hm(cal(base, zone)) else "现在") + " 过 " + what + " 是 " + res)
        }
        return if (out.isEmpty()) "" else "【FDS 已算好，直接用】" + out.distinct().take(3).joinToString("；") + "\n"
    }

    /** “15:00 开会（还有 2 小时 10 分）”。 */
    fun agendaLine(title: String, begin: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = cal(begin, zone)
        val day = if ((begin + zone.getOffset(begin)) / 86_400_000L != (now + zone.getOffset(now)) / 86_400_000L) "明天 " else ""
        return day + hm(c) + " " + title.take(40) + (if (begin > now) "（还有 " + span(begin - now) + "）" else "（正在进行）")
    }

    const val KEY_AGENDA = "time_agenda"

    /**
     * 用户在“隐私”里打开了“让 AI 知道接下来的日程”、也给了日历权限时：未来 12 小时最多 3 条（只有时间和标题）。
     */
    fun agenda(c: android.content.Context, now: Long = System.currentTimeMillis()): List<String> {
        if (!c.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE).getBoolean(KEY_AGENDA, false)) return emptyList()
        if (!app.fds.tools.device.PersonalPerms.calendar(c)) return emptyList()
        val out = ArrayList<String>()
        try {
            val b = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon()
            android.content.ContentUris.appendId(b, now - 30 * 60_000L)
            android.content.ContentUris.appendId(b, now + 12 * 3_600_000L)
            c.contentResolver.query(b.build(),
                arrayOf(android.provider.CalendarContract.Instances.TITLE, android.provider.CalendarContract.Instances.BEGIN,
                    android.provider.CalendarContract.Instances.END, android.provider.CalendarContract.Instances.ALL_DAY),
                null, null, android.provider.CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
                while (cur.moveToNext() && out.size < 3) {
                    if (cur.getInt(3) == 1) continue
                    if (cur.getLong(2) < now) continue
                    out.add(agendaLine(cur.getString(0) ?: "（无标题）", cur.getLong(1), now))
                }
            }
        } catch (e: Exception) { }
        return out
    }
}
