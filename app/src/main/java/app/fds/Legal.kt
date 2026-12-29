package app.fds

/** 使用须知与开源说明（正式对外发布前建议请专业人士审阅）。 */
object Legal {
    const val TERMS = "FDS 是一个让 AI 在你的手机上帮你做事的工具。使用前请了解：\n\n" +
        "【数据去向】\n" +
        "• 你输入的指令、AI 读到的屏幕文字、工具返回的结果，会发送给你自己选择的云端 AI 服务商（如 DeepSeek、OpenAI、Claude 等）。FDS 不收集你的使用数据。\n" +
        "• 只有三种情况会经过 FDS 的服务器，默认都不会：用 Claude、ChatGPT 这类外部 AI 连接手机时，指令和结果由中转站转发，不保存内容；让一台手机指挥另一台时，内容加密后由中转站搬运，中转站看不到；注册 FDS 账号时，服务器保存账号编号、注册时间和恢复码的摘要。\n" +
        "• 你的 API Key 加密保存在这台手机里，只用于访问你选的服务商。\n" +
        "• 使用本地模型时，内容不出手机。\n" +
        "• 操作记录（日志）只保存在本机，你可以随时查看、清空。\n" +
        "• 完整的隐私说明：github.com/sicufds/FDS/blob/main/docs/PRIVACY.md\n\n" +
        "【权限】\n" +
        "• 无障碍服务：让 AI 读屏幕、点击、打字。这是很强的权限，只在你开启后使用。\n" +
        "• 悬浮窗：用于悬浮球和确认弹窗。\n" +
        "• 文件管理、联网查资料、高级权限（Root/Shizuku）都是可选功能，默认关闭，需要你自己在设置里打开。\n" +
        "• 每个智能体和插件的权限由你分别设置，从最严的级别开始，每一步都先问你。\n" +
        "• 银行、支付类应用不会被读取或点击。付款、转账、输入密码，任何级别都不会替你做。\n\n" +
        "【请你注意】\n" +
        "• AI 会出错，可能点错、理解错你的意思。重要的操作请自己把关，别让 AI 处理你不愿冒险的事。\n" +
        "• 不要让 AI 输入或记录你的密码、验证码；这类内容请自己输入。\n" +
        "• 高级权限（Root 等）可能影响手机稳定，FDS 设置了安全护栏并支持一键还原，但不能保证万无一失，请谨慎开启。\n" +
        "• 有些应用不允许 AI 或自动化操作，可能会限制你的账号。用之前请看一下它的规定。\n" +
        "• 请遵守你所用 App 的服务条款和当地法律，不要用 FDS 做违法或伤害他人的事。\n\n" +
        "点“同意并继续”，表示你已阅读并理解以上内容。"

    const val LICENSES = "FDS 使用了以下开源项目（具体许可以各项目主页为准）：\n\n" +
        "• AndroidX / Jetpack Compose — Apache License 2.0\n" +
        "• Kotlin、kotlinx.coroutines、kotlinx.serialization — Apache License 2.0\n" +
        "• Shizuku API（RikkaApps）— Apache License 2.0\n" +
        "• Apache Commons Compress — Apache License 2.0\n" +
        "• XZ for Java（tukaani）— 0BSD\n" +
        "• llama.cpp — MIT License；Android 封装 llamacpp-kotlin（ljcamargo）\n" +
        "• ONNX Runtime（Microsoft，只在「模型运行模块」里）— MIT License\n" +
        "• Python（CPython）— PSF License；手机上的两种版本：Chaquopy — MIT License，Pyodide — Mozilla Public License 2.0（源码 github.com/pyodide/pyodide）\n" +
        "• Pillow — MIT-CMU License；openpyxl、et_xmlfile — MIT License；pypdf — BSD 3-Clause License\n" +
        "• Google ML Kit 文字识别（中文）— 受 ML Kit 服务条款约束\n\n" +
        "各云端 AI 服务的名称和商标归其各自所有者所有；FDS 与这些服务商没有隶属或合作关系。"
}
