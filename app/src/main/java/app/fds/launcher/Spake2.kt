package app.fds.launcher

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 系统无线调试配对用的 SPAKE2（Edwards25519），和 BoringSSL 的 spake25519 逐字节一致。
 * 只做一次性的配对：六位码加上 TLS 导出的密钥当口令，每次都不同。运算时间会随数值变化，所以只连本机回环，不拿来做别的。
 */
internal class Spake2(private val client: Boolean, private val myName: ByteArray, private val theirName: ByteArray, password: ByteArray, random: SecureRandom = SecureRandom()) {
    private val secret = le(ByteArray(64).also(random::nextBytes)).mod(L).shiftLeft(3)
    private val hash = sha(password)
    // 沿用 BoringSSL 的做法：加上几倍的阶，让口令数的低三位是 0
    private val w: BigInteger = le(hash).mod(L).let { var x = it; for (i in 0..2) if (x.testBit(i)) x += L.shiftLeft(i); x }
    val message: ByteArray = encode(add(mul(B, secret), mul(if (client) M else N, w)))
    private var used = false

    /** 对方的 32 字节 → 64 字节共享密钥。只能用一次。 */
    fun finish(theirs: ByteArray): ByteArray {
        check(!used); used = true; require(theirs.size == 32)
        val q = add(decode(theirs), neg(mul(if (client) N else M, w)))
        val shared = encode(mul(q, secret)); val d = MessageDigest.getInstance("SHA-512")
        fun put(b: ByteArray) { d.update(ByteArray(8) { (b.size.toLong() shr (8 * it)).toByte() }); d.update(b) }
        val (n1, n2) = if (client) myName to theirName else theirName to myName; val (m1, m2) = if (client) message to theirs else theirs to message
        put(n1); put(n2); put(m1); put(m2); put(shared); put(hash); return d.digest()
    }

    companion object {
        private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        private val L = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        private val D = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val ROOT = BigInteger.valueOf(2).modPow((P - BigInteger.ONE).shiftRight(2), P)
        private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)
        private val ZERO = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        private val B = decode(hex("5866666666666666666666666666666666666666666666666666666666666666"))
        private val M = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))
        private val N = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))

        private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-512").digest(b)
        private fun le(b: ByteArray) = BigInteger(1, b.reversedArray())
        private fun add(p: Point, q: Point): Point {
            val a = (p.y - p.x) * (q.y - q.x); val b = (p.y + p.x) * (q.y + q.x); val c = p.t * D.shiftLeft(1) * q.t; val d = p.z.shiftLeft(1) * q.z
            val e = (b - a).mod(P); val f = (d - c).mod(P); val g = (d + c).mod(P); val h = (b + a).mod(P)
            return Point((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
        }
        private fun neg(p: Point) = Point(P - p.x, p.y, p.z, P - p.t)
        private fun mul(p: Point, k: BigInteger): Point { var r = ZERO; for (i in k.bitLength() - 1 downTo 0) { r = add(r, r); if (k.testBit(i)) r = add(r, p) }; return r }
        private fun encode(p: Point): ByteArray {
            val i = p.z.modInverse(P); val x = (p.x * i).mod(P); val y = (p.y * i).mod(P)
            val b = y.toByteArray().reversedArray().copyOf(32); if (x.testBit(0)) b[31] = (b[31].toInt() or 0x80).toByte(); return b
        }
        private fun decode(b: ByteArray): Point {
            val sign = b[31].toInt() and 0x80 != 0; val y = le(b).clearBit(255); require(y < P)
            val u = (y * y - BigInteger.ONE).mod(P); val v = (D * y * y + BigInteger.ONE).mod(P)
            val xx = (u * v.modInverse(P)).mod(P); var x = xx.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
            if ((x * x).mod(P) != xx) x = (x * ROOT).mod(P)
            require((x * x).mod(P) == xx) { "对方发来的不是有效的点" }
            if (x.testBit(0) != sign) x = (P - x).mod(P)
            return Point(x, y, BigInteger.ONE, (x * y).mod(P))
        }
    }
}
