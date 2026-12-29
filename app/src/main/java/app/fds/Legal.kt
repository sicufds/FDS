package app.fds

/** 使用须知与开源说明（正式对外发布前建议请专业人士审阅）。 */
object Legal {
    const val TERMS = "FDS 是由 AI 在手机上协助执行任务的工具。使用前请阅读以下说明：\n\n" +
        "【数据去向】\n" +
        "• 您输入的指令、AI 读取的屏幕文字和工具返回的结果，将发送至您选择的云端 AI 服务商（如 DeepSeek、OpenAI、Claude 等）。FDS 不收集您的使用数据。\n" +
        "• 只有三种情况会经过 FDS 的服务器，默认都不会：用 Claude、ChatGPT 这类外部 AI 连接手机时，指令和结果由中转站转发，不保存内容；让一台手机指挥另一台时，内容加密后由中转站搬运，中转站看不到；注册 FDS 账号时，服务器保存账号编号、注册时间和恢复码的摘要。\n" +
        "• 您的 API Key 加密保存在本机里，只用于访问您选的服务商。\n" +
        "• 使用本地模型时，内容不离开本机。\n" +
        "• 操作记录（日志）仅保存在本机，可随时查看或清空。\n" +
        "• 完整的隐私说明：github.com/sicufds/FDS/blob/main/docs/PRIVACY.md\n\n" +
        "【权限】\n" +
        "• 无障碍服务：允许 AI 读取屏幕、点击和输入。该权限级别较高，仅在您开启后使用。\n" +
        "• 悬浮窗：用于悬浮球和确认窗口。\n" +
        "• 文件管理、联网查询、高级权限（Root/Shizuku）均为可选功能，默认关闭，需在设置中手动开启。\n" +
        "• 各智能体和插件的权限由您分别设置，默认使用最严格的级别，每一步均需确认。\n" +
        "• 不读取或点击银行、支付类应用。任何级别均不代为付款、转账或输入密码。\n\n" +
        "【注意事项】\n" +
        "• AI 可能出现误操作或理解偏差。重要操作请自行核对，请勿将无法承担风险的事项交由 AI 处理。\n" +
        "• 请勿让 AI 输入或记录您的密码、验证码，此类内容请自行输入。\n" +
        "• 高级权限（Root 等）可能影响系统稳定性。FDS 设有安全限制并支持一键还原，但无法保证绝对安全，请谨慎开启。\n" +
        "• 部分应用禁止 AI 或自动化操作，可能限制您的账号，使用前请查阅其规定。\n" +
        "• 请遵守所用应用的服务条款和当地法律，不得使用 FDS 从事违法或损害他人的活动。\n\n" +
        "点击「同意并继续」，即表示您已阅读并理解以上内容。"

    const val LICENSES = "FDS 使用了以下开源项目（具体许可以各项目主页为准）：\n\n" +
        "• AndroidX / Jetpack Compose — Apache License 2.0\n" +
        "• Kotlin、kotlinx.coroutines、kotlinx.serialization — Apache License 2.0\n" +
        "• Shizuku API（RikkaApps）— Apache License 2.0\n" +
        "• Apache Commons Compress — Apache License 2.0\n" +
        "• XZ for Java（tukaani）— 0BSD\n" +
        "• llama.cpp — MIT License；Android 封装 llamacpp-kotlin（ljcamargo）\n" +
        "• ONNX Runtime（Microsoft，只在「模型运行模块」里）— MIT License\n" +
        "• Python（CPython）— PSF License；Pyodide — Mozilla Public License 2.0（源码 github.com/pyodide/pyodide）\n" +
        "• Pillow — MIT-CMU License；openpyxl、et_xmlfile — MIT License；pypdf — BSD 3-Clause License\n" +
        "• NumPy、lz4、Protocol Buffers — BSD 3-Clause License；msgpack — Apache License 2.0；construct — MIT License\n" +
        "• Google ML Kit 文字识别（中文）— 受 ML Kit 服务条款约束\n\n" +
        "各云端 AI 服务的名称和商标归其各自所有者所有；FDS 与这些服务商没有隶属或合作关系。"
}
