package app.fds.tools.device

private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

/** True only for well-formed Android package names such as "com.android.deskclock". */
fun isValidPackageName(name: String): Boolean =
    name.length <= 255 && PACKAGE_NAME.matches(name)
