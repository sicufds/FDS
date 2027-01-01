package app.fds.launcher

/** 由 shell 运行，打印系统无线调试接口各方法的编号。只在测试里用。 */
object AdbCodes {
    @JvmStatic fun main(args: Array<String>) {
        for (f in Class.forName("android.debug.IAdbManager\$Stub").declaredFields) if (f.name.startsWith("TRANSACTION_")) { f.isAccessible = true; println(f.name.substring(12) + " " + f.getInt(null)) }
    }
}
