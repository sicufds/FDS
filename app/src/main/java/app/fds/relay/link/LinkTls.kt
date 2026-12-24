package app.fds.relay.link

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.*
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

/** 设备通道专用的私钥，存在 Android Keystore 里，取不出来。只在配对流程里创建，打开通道时绝不自动补建。 */
internal object LinkKeys {
    /** 被控端固定一把；控制端每个配对一把。 */
    const val EXECUTOR = "fds_link_server_v1"
    private const val PREFIX = "fds_link_c_"
    private const val STORE = "AndroidKeyStore"
    fun newAlias(random: (Int) -> ByteArray) = PREFIX + LinkCode.encode(random(9))
    private fun mine(alias: String) = require(alias == EXECUTOR || alias.startsWith(PREFIX))
    private fun store() = KeyStore.getInstance(STORE).apply { load(null) }

    fun pinOf(cert: X509Certificate): ByteArray = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)

    private fun entry(alias: String): KeyStore.PrivateKeyEntry? {
        mine(alias)
        val e = store().getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: return null
        check(e.certificateChain.size == 1 && e.privateKey.algorithm == "EC" && e.privateKey.encoded == null) { "设备密钥不正确" }
        return e
    }
    @Synchronized fun pin(alias: String): ByteArray? = entry(alias)?.let { pinOf(it.certificate as X509Certificate) }
    @Synchronized fun create(alias: String): ByteArray {
        pin(alias)?.let { return it }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // 系统的 TLS 会先自己算好摘要再签
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE).build())
        }.generateKeyPair()
        return requireNotNull(pin(alias))
    }
    /** 删掉不在 keep 里的控制端钥匙。 */
    @Synchronized fun sweep(keep: Set<String>) { val s = store(); s.aliases().toList().filter { it.startsWith(PREFIX) && it !in keep }.forEach(s::deleteEntry) }
    @Synchronized fun delete(alias: String) { mine(alias); store().deleteEntry(alias) }

    /** 只会交出这一把钥匙。 */
    fun manager(alias: String): X509ExtendedKeyManager {
        val e = requireNotNull(entry(alias)) { "设备密钥已丢失，请重新配对" }
        return object : X509ExtendedKeyManager() {
            private fun ec(t: String?) = alias.takeIf { t == "EC" }
            private fun ec(t: Array<out String>?) = alias.takeIf { t?.contains("EC") == true }
            override fun getClientAliases(t: String?, i: Array<out Principal>?) = ec(t)?.let { arrayOf(it) }
            override fun getServerAliases(t: String?, i: Array<out Principal>?) = ec(t)?.let { arrayOf(it) }
            override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = ec(t)
            override fun chooseEngineClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: SSLEngine?) = ec(t)
            override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) = ec(t)
            override fun chooseEngineServerAlias(t: String?, i: Array<out Principal>?, s: SSLEngine?) = ec(t)
            override fun getCertificateChain(a: String?) = if (a == alias) arrayOf(e.certificate as X509Certificate) else null
            override fun getPrivateKey(a: String?): PrivateKey? = if (a == alias) e.privateKey else null
        }
    }
}

/** 通道只用到这几样；测试里换成不加密的。 */
internal interface LinkPipe : AutoCloseable { val peer: ByteArray?; fun pump(cipher: ByteArray = ByteArray(0), plain: ByteArray = ByteArray(0)): LinkTls.Out }

/**
 * 一条 TLS 1.3 双向认证通道，只做加解密，不管怎么传。每条通道新建，不恢复会话。
 * accept 判断对方的公钥摘要是否可信；握手和核对都完成之前，不交出任何明文。
 * 注意：TLS 1.3 里控制端会先于被控端认为握手完成，对方是否认可自己要等第一条消息。
 * 同一条通道的调用由本类串行；任何错误之后都不能再用。
 */
internal class LinkTls(client: Boolean, alias: String, private val alpn: String, private val accept: (ByteArray) -> Boolean) : LinkPipe {
    class Closed(why: String, cause: Throwable? = null) : IOException(why, cause)
    /** send 要原样交给对方；plain 是解出来的明文。 */
    class Out(val send: ByteArray, val plain: ByteArray)

    private inner class Trust(private val server: Boolean) : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        private fun check(chain: Array<out X509Certificate>?, peerIsServer: Boolean) {
            val c = chain?.singleOrNull() ?: throw CertificateException("对方身份不完整")
            if (peerIsServer != server || c.publicKey.algorithm != "EC" || c.basicConstraints >= 0 || c.hasUnsupportedCriticalExtension()) throw CertificateException("对方身份不正确")
            c.checkValidity()
            // 对方确实持有私钥，由 TLS 自己验证
            if (!accept(LinkKeys.pinOf(c))) throw CertificateException("不认识的设备")
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain, false)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = check(chain, true)
    }

    private val engine: SSLEngine = SSLContext.getInstance(VERSION).run {
        init(arrayOf<KeyManager>(LinkKeys.manager(alias)), arrayOf<TrustManager>(Trust(client)), null)
        createSSLEngine()
    }.apply {
        useClientMode = client
        enabledProtocols = arrayOf(VERSION)
        if (!client) needClientAuth = true
        sslParameters = sslParameters.apply { applicationProtocols = arrayOf(alpn) }
        beginHandshake()
    }
    private var pending = ByteArray(0)
    private var dead = false
    /** 对方的公钥摘要。非空表示握手和核对都已完成。 */
    @Volatile override var peer: ByteArray? = null
        private set

    private fun established(): ByteArray {
        val s = engine.session
        val c = s.peerCertificates.singleOrNull() as? X509Certificate
        val pin = c?.let { LinkKeys.pinOf(it) }
        if (s.protocol != VERSION || engine.applicationProtocol != alpn || pin == null || !accept(pin)) throw Closed("通道核对没有通过")
        return pin
    }

    /** 收到的密文和要发的明文都从这里过。两者都可以为空；刚创建时先调用一次。 */
    @Synchronized override fun pump(cipher: ByteArray, plain: ByteArray): Out {
        if (dead) throw Closed("通道已关闭")
        try {
            pending += cipher
            if (pending.size > MAX_PENDING) throw Closed("数据过多")
            val send = ByteArrayOutputStream(); val got = ByteArrayOutputStream()
            val box = ByteBuffer.allocate(BOX)
            fun wrap(src: ByteBuffer) {
                box.clear(); val r = engine.wrap(src, box)
                if (r.status != Status.OK) throw Closed("加密失败：${r.status}")
                box.flip(); send.write(box.array(), 0, box.limit())
            }
            var turns = 0
            while (true) {
                if (++turns > 4096) throw Closed("握手没有进展")
                val status = engine.handshakeStatus
                if (status == HandshakeStatus.NEED_TASK) { engine.delegatedTask?.run(); continue }
                if (status == HandshakeStatus.NEED_WRAP) { wrap(ByteBuffer.allocate(0)); continue }
                val idle = status == HandshakeStatus.NOT_HANDSHAKING || status == HandshakeStatus.FINISHED
                if (idle && peer == null) peer = established()
                val again = status.name == "NEED_UNWRAP_AGAIN"
                if (pending.isEmpty() && !again) break
                val src = ByteBuffer.wrap(pending); box.clear()
                val r = engine.unwrap(src, box)
                if (r.status == Status.BUFFER_UNDERFLOW) break
                if (r.status != Status.OK) throw Closed("对方关闭了通道")
                if (box.position() > 0) { if (peer == null) throw Closed("握手完成前收到数据"); got.write(box.array(), 0, box.position()) }
                pending = pending.copyOfRange(src.position(), pending.size)
                if (r.bytesConsumed() == 0 && r.bytesProduced() == 0 && engine.handshakeStatus == status) break
            }
            if (plain.isNotEmpty()) {
                if (peer == null) throw Closed("握手还没完成")
                val src = ByteBuffer.wrap(plain); while (src.hasRemaining()) wrap(src)
            }
            return Out(send.toByteArray(), got.toByteArray())
        } catch (e: Exception) {
            close()
            throw e as? Closed ?: Closed("通道出错", e)
        }
    }

    @Synchronized override fun close() {
        if (dead) return
        dead = true; peer = null; pending = NONE
        try { engine.closeOutbound() } catch (_: Exception) { }
    }

    companion object {
        const val PAIRING = "fds-link-pair/1"
        const val DAILY = "fds-link/1"
        private const val VERSION = "TLSv1.3"
        private const val BOX = 65_536
        private const val MAX_PENDING = 1_048_576
        private val NONE = ByteArray(0)
    }
}
