package app.fds

/** The "developer authorization" helper: the user agrees once, then the AI works out the steps on this phone by looking at the screen. */
object DevAuthWizard {
    const val EXPLAIN = "点击「开始」后，AI 将读取屏幕，逐步协助开启开发者选项和无线调试，并通过无线调试启动 Shizuku（用于授予 FDS 更高的操作权限）。\n\n" +
        "• 锁屏密码、指纹、验证码：仅由您本人输入，AI 不会代填。\n" +
        "• 系统弹出「允许无线调试」等确认窗口时，AI 将提示您手动确认。\n" +
        "• 使用后建议关闭无线调试。\n" +
        "• 每一步点击均需您确认，可随时点击「停止任务」。\n" +
        "• 设置页面因机型而异，AI 可能需要多次尝试，无法继续时将询问您。"

    const val GOAL = "【开发者授权向导】用户已同意，请帮用户在本机打开开发者选项和无线调试，并准备好启动 Shizuku。" +
        "自己观察屏幕、判断下一步怎么走：可以用 device.open_settings（page 可选 about、developer）直达页面；" +
        "开发者选项没出现时，在“关于手机”里连续点击“版本号”7 次；读不到文字就用 screen.read_image。" +
        "必须遵守：1) 遇到锁屏密码、指纹、验证码，停下来请用户自己输入，绝不代填、不记录；" +
        "2) 系统的“允许无线调试/允许 USB 调试/配对”确认框，提示用户自己点，不要代点；" +
        "3) 只做开启开发者选项、无线调试、配合 Shizuku 启动这件事，不要改其他设置；" +
        "4) 手机上没有 Shizuku 时，告诉用户去哪里下载安装，不要自己装来路不明的文件；" +
        "5) 卡住了就用 user.ask 问用户，最后用几句话说明做到了哪一步、还差用户做什么。"
}
