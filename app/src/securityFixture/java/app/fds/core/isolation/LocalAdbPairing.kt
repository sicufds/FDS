package app.fds.core.isolation

import io.github.muntashirakon.crypto.spake2.Spake2Context
import io.github.muntashirakon.crypto.spake2.Spake2Role
import org.conscrypt.Conscrypt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.*
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.*
import javax.crypto.*
import javax.crypto.spec.*
import javax.net.ssl.*

/** Security fixture only. One user-confirmed pairing, no discovery or command service. */
internal object LocalAdbPairing {
    private val loop = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
    private const val SIZE = 8192
    private val clock = Executors.newSingleThreadScheduledExecutor()

    fun run(item: BridgeLocalControl.Submission): Boolean = try {
        BridgeLocalControl.exchange(item) { port, digits, key ->
            Socket().use { raw ->
                val timer = clock.scheduleAtFixedRate({
                    if (BridgeLocalControl.snapshot().phase != EmbeddedShellStartup.Phase.PAIRING)
                        raw.close()
                }, 0, 100, TimeUnit.MILLISECONDS)
                val limit = clock.schedule({ raw.close() }, 15, TimeUnit.SECONDS)
                try {
                    raw.connect(InetSocketAddress(loop, port), 3000)
                    raw.soTimeout = 5000
                    val ctx = context()
                    (ctx.socketFactory.createSocket(raw, "127.0.0.1", port, true) as SSLSocket).use { tls ->
                        tls.enabledProtocols = arrayOf("TLSv1.3")
                        tls.startHandshake()
                        val peer = ByteArray(SIZE)
                        val publicKey = encode(key.certificate.publicKey as RSAPublicKey)
                        publicKey.copyInto(peer, 1)
                        val reply = exchange(tls, digits, peer, false)
                        try {
                            val end = reply.indexOf(0.toByte())
                            reply[0].toInt() == 1 && end in 2..256 &&
                                (1 until end).all { reply[it].toInt() in 33..126 }
                        } finally { reply.fill(0) }
                    }
                } finally {
                    timer.cancel(false)
                    limit.cancel(false)
                }
            }
        }
    } catch (_: Exception) { false }

    // Pairing uses a self-signed ephemeral peer. Only the TLS-exporter-bound
    // PAKE and authenticated peer record establish pairing. Never reuse this
    // context for a service connection or any non-loopback destination.
    internal fun context(): SSLContext {
        // Only this one-off bootstrap certificate is software-backed. The
        // authenticated peer record still contains the Keystore public key.
        val ephemeral = okhttp3.tls.HeldCertificate.Builder().rsa2048()
            .commonName("FDS temporary pairing").build()
        val cert = ephemeral.certificate
        val manager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf("local")
            override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = "local"
            override fun getServerAliases(t: String?, i: Array<out Principal>?) = arrayOf("local")
            override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) =
                if (t == "RSA") "local" else null
            override fun getPrivateKey(alias: String?) = if (alias == "local") ephemeral.keyPair.private else null
            override fun getCertificateChain(alias: String?) = if (alias == "local") arrayOf(cert) else null
        }
        val bootstrap = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<out X509Certificate>, type: String) = checkPeer(chain)
            override fun checkServerTrusted(chain: Array<out X509Certificate>, type: String) = checkPeer(chain)
            private fun checkPeer(chain: Array<out X509Certificate>) {
                require(chain.size == 1)
                val leaf = chain.single()
                require((leaf.publicKey as RSAPublicKey).modulus.bitLength() >= 2048)
                leaf.verify(leaf.publicKey)
            }
        }
        return SSLContext.getInstance("TLSv1.3", Conscrypt.newProvider()).apply {
            init(arrayOf(manager), arrayOf(bootstrap), SecureRandom())
        }
    }

    private fun encode(key: RSAPublicKey): ByteArray {
        val n = key.modulus
        require(n.bitLength() == 2048 && key.publicExponent == BigInteger.valueOf(65537))
        val word = BigInteger.ONE.shiftLeft(32)
        val data = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(64).putInt(n.modInverse(word).negate().toInt())
        for (number in listOf(n, BigInteger.ONE.shiftLeft(4096).mod(n))) {
            data.put(number.toByteArray().reversedArray().copyOf(256))
        }
        data.putInt(65537)
        return Base64.getEncoder().encode(data.array()) + " FDS@local".toByteArray()
    }

    internal fun exchange(socket: SSLSocket, digits: CharArray, peer: ByteArray, server: Boolean): ByteArray {
        require(peer.size == SIZE && digits.size == 6)
        val input = DataInputStream(socket.inputStream)
        val output = DataOutputStream(socket.outputStream)
        fun round(type: Int, bytes: ByteArray, size: Int): ByteArray {
            require(bytes.size == size)
            output.writeByte(1)
            output.writeByte(type)
            output.writeInt(size)
            output.write(bytes)
            output.flush()
            require(input.readUnsignedByte() == 1 && input.readUnsignedByte() == type && input.readInt() == size)
            return ByteArray(size).also { input.readFully(it) }
        }
        val alice = "adb pair client\u0000".toByteArray()
        val bob = "adb pair server\u0000".toByteArray()
        val spake = if (server) Spake2Context(Spake2Role.Bob, bob, alice)
                    else Spake2Context(Spake2Role.Alice, alice, bob)
        val secret = ByteArray(70)
        try {
            val exported = checkNotNull(Conscrypt.exportKeyingMaterial(socket, "adb-label\u0000", null, 64))
            exported.copyInto(secret, 6)
            exported.fill(0)
            for (i in digits.indices) secret[i] = digits[i].code.toByte()
            val message = spake.generateMessage(secret)
            secret.fill(0)
            val shared = spake.processMessage(round(0, message, 32))
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
            val prk = try { mac.doFinal(shared) } finally { shared.fill(0) }
            try { mac.init(SecretKeySpec(prk, "HmacSHA256")) } finally { prk.fill(0) }
            val block = mac.doFinal("adb pairing_auth aes-128-gcm key\u0001".toByteArray())
            val key = try { SecretKeySpec(block, 0, 16, "AES") } finally { block.fill(0) }
            fun crypt(mode: Int, bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(mode, key, GCMParameterSpec(128, ByteArray(12)))
                doFinal(bytes)
            }
            return crypt(Cipher.DECRYPT_MODE, round(1, crypt(Cipher.ENCRYPT_MODE, peer), SIZE + 16))
        } finally {
            secret.fill(0)
            spake.destroy()
        }
    }
}
