package app.fds.tools.game

/** 官方 libktx 的入口。组件在正式安装包里（见 experiments/ktx-codec），测试包里没有，用之前先看 [missing]。 */
internal object TextureCodec {
    private external fun decode0(vk: Int, w: Int, h: Int, data: ByteArray): ByteArray
    private external fun encode0(vk: Int, w: Int, h: Int, rgba: ByteArray, quality: Int, threads: Int): ByteArray
    private external fun ktx20(vk: Int, w: Int, h: Int, levels: Array<ByteArray>): ByteArray
    private external fun basis0(file: ByteArray, level: Int, layer: Int, face: Int): ByteArray
    private external fun check0(file: ByteArray): ByteArray?
    private external fun zstd0(data: ByteArray, max: Int, pack: Boolean): ByteArray

    private val loaded: Boolean by lazy {
        // 电脑上跑测试时由参数给出位置
        try { System.getProperty("fds.ktx")?.let { System.load(it) } ?: System.loadLibrary("fds_ktx"); true } catch (_: LinkageError) { false }
    }
    val ready: Boolean get() = loaded
    const val MISSING = "当前安装包未包含贴图编解码组件（libktx），仅正式版提供。目录、信息和未压缩的贴图可正常使用。"
    private fun <T> need(block: () -> T): T { if (!loaded) throw Unsupported(MISSING); return block() }

    fun decode(vk: Int, w: Int, h: Int, data: ByteArray) = need { decode0(vk, w, h, data) }
    fun encode(vk: Int, w: Int, h: Int, rgba: ByteArray, quality: Int) = need { encode0(vk, w, h, rgba, quality, Runtime.getRuntime().availableProcessors().coerceIn(1, 8)) }
    fun ktx2(vk: Int, w: Int, h: Int, levels: List<ByteArray>) = need { ktx20(vk, w, h, levels.toTypedArray()) }
    fun basis(file: ByteArray, level: Int, layer: Int, face: Int) = need { basis0(file, level, layer, face) }
    /** 用 libktx 完整读一遍。返回空 = 读得通，否则是原因。 */
    fun check(file: ByteArray): String? = need { try { check0(file); null } catch (e: IllegalStateException) { e.message ?: "读不通" } }
    fun unzstd(data: ByteArray, max: Int) = need { zstd0(data, max, false) }
    fun zstd(data: ByteArray) = need { zstd0(data, 0, true) }
}

/** 认得出、但这里处理不了。[message] 直接给用户和智能体看，要写清楚是什么、为什么。 */
internal class Unsupported(message: String) : Exception(message)
/** 文件本身不完整或不合规。 */
internal class Broken(message: String) : Exception(message)
