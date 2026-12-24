package app.fds.privacy

import android.content.SharedPreferences

/** 判断一句话是「聊天」还是「要操作手机的任务」，以及是否含敏感词。词表在「模型」页可编辑。 */
object Router {
    val DEFAULT_WORDS = listOf(
        "身份证", "银行卡", "密码", "验证码", "支付密码", "住址", "家庭住址", "护照",
        "病历", "诊断", "吃药", "抑郁", "焦虑", "借钱", "欠款", "贷款", "转账", "工资", "存款"
    )

    private val OPERATION = Regex(
        "打开|关闭|开启|点击|点一下|点开|滑动|下滑|上滑|搜索|搜一下|查一下|查询|比价|订票|抢票|下单|购买|发送|发给|转发|" +
            "下载|安装|卸载|截图|截屏|复制|粘贴|播放|暂停|导航|设置|调高|调低|音量|亮度|闹钟|定时|倒计时|提醒我|拨打|打电话|" +
            "发短信|手电筒|WLAN|蓝牙|飞行模式|勿扰|帮我.*(做|弄|找|订|买)|做个.*(工具|计算器|清单)"
    )

    fun isOperation(task: String): Boolean = OPERATION.containsMatchIn(task)

    fun words(prefs: SharedPreferences): List<String> {
        val raw = prefs.getString("sens_words", null) ?: return DEFAULT_WORDS
        return raw.split('\n', ',', '，', '、').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun saveWords(prefs: SharedPreferences, list: List<String>) {
        prefs.edit().putString("sens_words", list.joinToString("\n")).apply()
    }

    /** 返回命中的第一个敏感词，没有则 null。 */
    fun sensitiveHit(prefs: SharedPreferences, text: String): String? =
        words(prefs).firstOrNull { text.contains(it, ignoreCase = true) }
}
