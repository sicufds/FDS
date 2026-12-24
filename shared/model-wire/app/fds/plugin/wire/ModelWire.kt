package app.fds.plugin.wire

/**
 * FDS 和模型运行模块之间的约定，两边编译同一份。都是同步的 Binder 调用。
 * 回复先写一个整数：0 = 成功，后面是结果；1 = 失败，后面是给人看的说明。
 *
 * OPEN  收：模型文件、字节数、用什么算、线程数          回：编号、输入输出说明（JSON）
 * RUN   收：编号、个数，每个是 名字、类型、形状、起点、长度，最后是一块共享内存
 *       回：输出说明（JSON，每个带起点和长度）、一块共享内存
 * STOP  正在算的那一次马上停
 * CLOSE 收：编号
 */
object ModelWire {
    const val PACKAGE = "app.fds.plugin.onnx"
    const val SERVICE = "app.fds.plugin.onnx.ModelService"
    const val OPEN = 1
    const val RUN = 2
    const val STOP = 3
    const val CLOSE = 4
    /** 一次最多送进去、拿出来多少字节。 */
    const val MAX_BYTES = 256L * 1024 * 1024
    /** 每种数字占几个字节。这里没有的类型不支持。 */
    val WIDTH = mapOf("float32" to 4, "float16" to 2, "float64" to 8, "int64" to 8, "int32" to 4, "int8" to 1, "uint8" to 1, "bool" to 1)
}
