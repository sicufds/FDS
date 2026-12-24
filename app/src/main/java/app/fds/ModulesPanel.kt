package app.fds

/** 模块页的展示数据。真正的目录来自签名的 catalog.json（GPT 安全内核），接上前只列计划中的模块，不能下载。 */
object ModuleCatalogView {
    data class Item(val id: String, val name: String, val desc: String, val kind: String, val state: State)
    enum class State { PLANNED, AVAILABLE, INSTALLED }

    /** 安装器是否已启用。签名校验、撤销、防降级全部就绪前永远是 false。 */
    const val INSTALLER_ENABLED = false

    val PLANNED = listOf(
        Item("tex", "贴图处理", "游戏贴图的批量变体与编辑工具", "script", State.PLANNED),
        Item("companion", "陪伴", "角色的生活、日记、出门、主动找你（现在在「可选功能」里开关）", "resource", State.PLANNED),
    )

    fun kindLabel(k: String) = if (k == "script") "脚本模块（在隔离环境里运行）" else "资源模块（图片、声音、模型）"
    fun stateLabel(s: State) = when (s) {
        State.PLANNED -> "开发中"
        State.AVAILABLE -> "可下载"
        State.INSTALLED -> "已安装"
    }
    fun canDownload(s: State) = INSTALLER_ENABLED && s == State.AVAILABLE
}
