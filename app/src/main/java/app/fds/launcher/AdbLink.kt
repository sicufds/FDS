package app.fds.launcher

import android.annotation.SuppressLint
import android.net.ssl.SSLSockets
import androidx.annotation.RequiresApi
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** 系统无线调试认得的身份：一把 RSA 密钥和它的自签证书。 */
internal class AdbIdentity(val key: PrivateKey, val cert: X509Certificate) {
    /** adb 的公钥格式：524 字节的结构，再转 Base64，后面跟一个名字。 */
    val publicKey: ByteArray get() {
        val n = (cert.publicKey as RSAPublicKey).modulus; val word = BigInteger.ONE.shiftLeft(32)
        val d = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN).putInt(64).putInt(n.modInverse(word).negate().toInt())
        for (x in listOf(n, BigInteger.ONE.shiftLeft(4096).mod(n))) d.put(x.toByteArray().reversedArray().copyOf(256))
        return Base64.getEncoder().encode(d.putInt(65537).array()) + " FDS@phone".toByteArray()
    }
    fun save(): String = Base64.getEncoder().let { it.encodeToString(key.encoded) + "." + it.encodeToString(cert.encoded) }

    companion object {
        fun load(s: String): AdbIdentity { val (k, c) = s.split('.').map { Base64.getDecoder().decode(it) }
            return AdbIdentity(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(k)), CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(c)) as X509Certificate) }

        fun create(): AdbIdentity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            fun der(tag: Int, vararg parts: ByteArray): ByteArray { val b = parts.fold(ByteArray(0)) { a, p -> a + p }
                val len = if (b.size < 128) byteArrayOf(b.size.toByte()) else BigInteger.valueOf(b.size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray().let { byteArrayOf((0x80 or it.size).toByte()) + it }
                return byteArrayOf(tag.toByte()) + len + b }
            val alg = der(0x30, der(6, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 1, 1, 11)), der(5))
            val name = der(0x30, der(0x31, der(0x30, der(6, byteArrayOf(0x55, 4, 3)), der(12, "FDS".toByteArray()))))
            val life = der(0x30, der(0x17, "200101000000Z".toByteArray()), der(0x18, "20600101000000Z".toByteArray()))
            val body = der(0x30, der(0xa0, der(2, byteArrayOf(2))), der(2, BigInteger(63, SecureRandom()).add(BigInteger.ONE).toByteArray()), alg, name, life, name, pair.public.encoded)
            val sign = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(body); sign() }
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der(0x30, body, alg, der(3, byteArrayOf(0), sign)))) as X509Certificate
            cert.verify(pair.public); return AdbIdentity(pair.private, cert)
        }
    }
}

/**
 * 和这台手机自己的无线调试说话：配对一次，之后连上去启动 FDS 的服务。
 * 只连本机回环地址；只用来启动，不当命令通道。需要安卓 12（系统从这一版起提供 TLS 密钥导出）。
 */
@RequiresApi(31)
internal object AdbLink {
    private const val WAIT = 6_000
    private val HOME = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    /** 系统的证书是临时自签的，没有可信来源可查。配对靠六位码验证；连上之后靠 [BuiltInShell] 核对服务身份。 */
    private fun tls(id: AdbIdentity): SSLContext {
        val mine = object : X509ExtendedKeyManager() {
            override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf("fds")
            override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = "fds"
            override fun getServerAliases(t: String?, i: Array<out Principal>?) = arrayOf("fds")
            override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) = "fds"
            override fun getPrivateKey(a: String?) = id.key
            override fun getCertificateChain(a: String?) = arrayOf(id.cert)
        }
        val any = @SuppressLint("CustomX509TrustManager") object : X509TrustManager {
            @SuppressLint("TrustAllX509TrustManager") override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) {}
            @SuppressLint("TrustAllX509TrustManager") override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?) {}
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        return SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(mine), arrayOf(any), SecureRandom()) }
    }
    private fun dial(port: Int) = Socket().apply { connect(InetSocketAddress(HOME, port), WAIT); soTimeout = WAIT; tcpNoDelay = true }
    private fun wrap(id: AdbIdentity, raw: Socket, port: Int) = (tls(id).socketFactory.createSocket(raw, "127.0.0.1", port, true) as SSLSocket).apply { useClientMode = true; enabledProtocols = arrayOf("TLSv1.3"); startHandshake() }

    /** 用系统显示的六位码配对。码不对时抛出 [WrongCode]。code 用完即抹掉。 */
    fun pair(id: AdbIdentity, port: Int, code: CharArray) = try { dial(port).use { raw -> wrap(id, raw, port).use { s ->
        check(SSLSockets.isSupportedSocket(s)) { "系统的 TLS 组件不支持" }
        val secret = ByteArray(6) { code[it].code.toByte() } + SSLSockets.exportKeyingMaterial(s, "adb-label\u0000", null, 64)!!
        val out = s.outputStream; val inp = DataInputStream(s.inputStream)
        fun swap(type: Int, b: ByteArray, size: Int): ByteArray {
            out.write(ByteBuffer.allocate(6 + b.size).put(1).put(type.toByte()).putInt(b.size).put(b).array()); out.flush()
            val v = inp.readUnsignedByte(); val t = inp.readUnsignedByte(); val n = inp.readInt()
            if (v != 1 || t != type || n != size) throw IOException("系统的回答不对"); return ByteArray(n).also(inp::readFully)
        }
        val spake = Spake2(true, "adb pair client\u0000".toByteArray(), "adb pair server\u0000".toByteArray(), secret); secret.fill(0)
        val shared = spake.finish(swap(0, spake.message, 32))
        fun mac(k: ByteArray, m: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(k, "HmacSHA256")); doFinal(m) }
        val key = SecretKeySpec(mac(mac(ByteArray(32), shared), "adb pairing_auth aes-128-gcm key\u0001".toByteArray()), 0, 16, "AES")
        fun gcm(mode: Int, b: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, key, GCMParameterSpec(128, ByteArray(12))); doFinal(b) }
        // 一条固定 8192 字节的记录：类型 0 是公钥
        val mine = ByteArray(PEER).also { id.publicKey.copyInto(it, 1) }
        // 码不对时系统直接断开，不说原因
        val theirs = try { swap(1, gcm(Cipher.ENCRYPT_MODE, mine), PEER + 16) } catch (e: IOException) { throw WrongCode() }
        try { gcm(Cipher.DECRYPT_MODE, theirs) } catch (_: java.security.GeneralSecurityException) { throw WrongCode() }
        Unit
    } } } finally { code.fill('\u0000') }
    class WrongCode : IOException("配对码不对，或系统的配对窗口已经关闭")
    class NotPaired : IOException("系统不认识 FDS 的钥匙，需要重新配对")
    private const val PEER = 8192

    private fun id(s: String) = ByteBuffer.wrap(s.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
    private class Note(val cmd: Int, val a: Int, val b: Int, val data: ByteArray)
    private fun send(o: OutputStream, cmd: String, a: Int, b: Int, d: ByteArray = ByteArray(0)) { val c = id(cmd)
        o.write(ByteBuffer.allocate(24 + d.size).order(ByteOrder.LITTLE_ENDIAN).putInt(c).putInt(a).putInt(b).putInt(d.size).putInt(d.sumOf { it.toInt() and 255 }).putInt(c.inv()).put(d).array()); o.flush() }
    private fun read(i: DataInputStream): Note { val h = ByteBuffer.wrap(ByteArray(24).also(i::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val c = h.int; val a = h.int; val b = h.int; val n = h.int; h.int; if (h.int != c.inv() || n !in 0..1_048_576) throw IOException("系统的回答不对"); return Note(c, a, b, ByteArray(n).also(i::readFully)) }

    /** 执行一条命令：input 从标准输入给进去（不出现在命令行里），返回它的输出。 */
    fun run(id: AdbIdentity, port: Int, command: String, input: ByteArray): String = dial(port).use { raw ->
        send(raw.outputStream, "CNXN", 0x01000001, 262_144, "host::features=cmd\u0000".toByteArray())
        val hello = read(DataInputStream(raw.inputStream)); if (hello.cmd != id("STLS")) throw IOException("这个端口不是无线调试")
        send(raw.outputStream, "STLS", 0x01000000, 0)
        wrap(id, raw, port).use { s ->
            val i = DataInputStream(s.inputStream); val o = s.outputStream
            // 钥匙不认识时系统在握手之后断开
            val me = try { read(i) } catch (e: IOException) { throw NotPaired() }; if (me.cmd != id("CNXN")) throw NotPaired()
            send(o, "OPEN", 1, 0, "exec:$command\u0000".toByteArray())
            var peer = 0; val got = ByteArrayOutputStream()
            while (true) { val n = read(i)
                when (n.cmd) {
                    id("OKAY") -> if (peer == 0) { peer = n.a; if (input.isNotEmpty()) send(o, "WRTE", 1, peer, input) }
                    id("WRTE") -> { got.write(n.data); send(o, "OKAY", 1, peer); if (got.size() > 65_536) break }
                    id("CLSE") -> { if (peer == 0) throw IOException("系统没有执行启动命令"); break }
                } }
            got.toString("UTF-8")
        }
    }
}
