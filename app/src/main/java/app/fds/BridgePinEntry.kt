package app.fds

/**
 * 本机配对码输入缓冲。六位数字只放在 CharArray 里，不经过 String、输入法或保存状态；
 * 取走时交出所有权，清空时逐位抹掉。只在主线程使用。
 */
internal class BridgePinEntry {
    private val digits = CharArray(LENGTH)
    var size = 0; private set
    val complete get() = size == LENGTH

    fun push(c: Char): Boolean {
        if (c !in '0'..'9' || complete) return false
        digits[size++] = c
        return true
    }

    fun pop() { if (size > 0) digits[--size] = '\u0000' }
    fun clear() { digits.fill('\u0000'); size = 0 }

    /** 没填满返回 null。返回的数组归接收方负责抹掉；本地副本立即清空。 */
    fun take(): CharArray? {
        if (!complete) return null
        return digits.copyOf().also { clear() }
    }

    companion object {
        const val LENGTH = 6
        /** 配对端口（不是后续连接端口）。范围与 BridgeLocalControl 一致。 */
        fun port(text: String): Int? =
            text.takeIf { it.length in 4..5 && it.all { c -> c in '0'..'9' } && it[0] != '0' }?.toInt()?.takeIf { it in 1024..65535 }
    }
}
