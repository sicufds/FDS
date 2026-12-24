package app.fds.core.isolation

/** 允许运行内嵌隔离计算的包名：独立测试包，以及 1.9.268 起的正式包（由设置里的实验开关控制是否注册工具）。 */
internal object ComputeHosts {
    val ALLOWED = setOf("app.fds.android.securitytest", "app.fds.android")
    const val PREF = "exp_isolated_compute"
    fun userEnabled(c: android.content.Context) =
        c.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE).getBoolean(PREF, false)
}
