package app.fds

/** The "developer authorization" helper: the user agrees once, then the AI works out the steps on this phone by looking at the screen. */
object DevAuthWizard {
    const val EXPLAIN = "点“开始”后，AI 会自己看屏幕，一步步帮你打开开发者选项、无线调试，并打开 Shizuku 用“无线调试”启动它（这是给 FDS 更高操作权限用的）。\n\n" +
        "• 锁屏密码、指纹、验证码：只能你自己输，AI 不会代填。\n" +
        "• 系统弹出“允许无线调试吗”之类的确认框：AI 会提醒你，由你自己点。\n" +
        "• 用完建议把无线调试关掉。\n" +
        "• 每一步的点击都会先问你；随时可以点“停止任务”。\n" +
        "• 不同手机的设置页面不一样，AI 可能要多试几次，卡住时会问你。"

    const val GOAL = "【开发者授权向导】用户已经同意，请帮用户在这台手机上打开开发者选项和无线调试，并准备好启动 Shizuku。" +
        "自己观察屏幕、判断下一步怎么走：可以用 device.open_settings（page 可选 about、developer）直达页面；" +
        "开发者选项没出现时，在“关于手机”里连续点“版本号”7 次；读不到文字就用 screen.read_image。" +
        "必须遵守：1) 遇到锁屏密码、指纹、验证码，停下来请用户自己输入，绝不代填、不记录；" +
        "2) 系统的“允许无线调试/允许 USB 调试/配对”确认框，提示用户自己点，不要代点；" +
        "3) 只做开启开发者选项、无线调试、配合 Shizuku 启动这件事，不要改别的设置；" +
        "4) 手机上没有 Shizuku 时，告诉用户去哪里下载安装，不要自己装来路不明的文件；" +
        "5) 卡住了就用 user.ask 问用户，最后用几句话说明做到了哪一步、还差用户做什么。"
}
