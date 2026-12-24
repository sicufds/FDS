package app.fds.relay.link

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/** 设备配对里要两端算出同一个值的部分。协议见 docs/DEVICE-LINK.md 第 4、5 节。改动任何一处都会让新旧版本无法配对。 */
internal object LinkCode {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val SIZE = 32

    private fun sha(label: String, vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        update((label + "\n").toByteArray(Charsets.US_ASCII)); parts.forEach { update(it) }; digest()
    }
    fun encode(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

    /** 32 个字符各占 5 位，取模没有偏差。 */
    fun newCode(random: (Int) -> ByteArray): String = random(8).map { ALPHABET[it.toInt() and 31] }.joinToString("")
    /** 容忍用户连空格、横线一起输，也容忍小写。不对就返回空。 */
    fun normal(input: String): String? = input.filterNot { it.isWhitespace() || it == '-' }.uppercase()
        .takeIf { it.length == 8 && it.all { c -> c in ALPHABET } }

    /** 中转站按它找到正在等待配对的手机，看不到配对码本身。 */
    fun slot(code: String): String = encode(sha("FDS-LINK-SLOT-v1", requireNotNull(normal(code)).toByteArray(Charsets.US_ASCII)))
    fun tagHash(tag: ByteArray): String = encode(sha("FDS-LINK-TAG-v1", tag.sized()))

    private fun ByteArray.sized() = also { require(it.size == SIZE) }
    /** 两端各自填入自己在 TLS 会话里看到的公钥摘要，不采用对方自报的。 */
    fun commit(nA: ByteArray, pinA: ByteArray, pinB: ByteArray): ByteArray =
        sha("FDS-LINK-COMMIT-v1", nA.sized(), pinA.sized(), pinB.sized())

    /** 两台手机上由本人核对的六位数。 */
    fun check(pinA: ByteArray, pinB: ByteArray, nA: ByteArray, nB: ByteArray): String {
        val h = sha("FDS-LINK-SAS-v1", pinA.sized(), pinB.sized(), nA.sized(), nB.sized())
        return java.lang.Long.remainderUnsigned(ByteBuffer.wrap(h).long, 1_000_000L).toString().padStart(6, '0')
    }
    fun pretty4(code: String) = code.take(4) + " " + code.drop(4)
    fun pretty(check: String) = check.take(3) + " " + check.drop(3)
}
