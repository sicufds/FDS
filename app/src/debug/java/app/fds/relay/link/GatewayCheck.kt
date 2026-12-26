package app.fds.relay.link

import java.io.*
import java.net.*
import java.security.MessageDigest
import java.security.cert.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import javax.net.ssl.*

/** Debug only. One instance per foreground, user-approved check. */
internal class GatewayCheck(
    private val live: () -> Boolean,
    private val browserMode:Boolean=false,
    private val stage: (String) -> Unit
) : Closeable {
    companion object {
        const val HOST = "www.12315.cn"
        const val PORT = 43125
        
        fun publicV4(ip: InetAddress): Boolean {
            if (ip !is Inet4Address) return false
            val (a,b,c) = ip.address.map { it.toInt() and 255 }
            return a in 1..223 && a !in listOf(10,127) &&
                !(a == 100 && b in 64..127 || a == 169 && b == 254 ||
                  a == 172 && b in 16..31 || a == 192 &&
                  (b == 168 || b == 0 || b == 88 && c == 99) ||
                  a == 198 && (b in 18..19 || b == 51 && c == 100) ||
                  a == 203 && b == 0 && c == 113)
        }

        fun deviceContext(key: KeyManager, client: Boolean, accepts: (ByteArray) -> Boolean): SSLContext {
            val trust = object : X509TrustManager {
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                private fun verify(chain: Array<out X509Certificate>?, server: Boolean) {
                    val cert = chain?.singleOrNull() ?: throw CertificateException()
                    cert.checkValidity()
                    if (server != client || cert.publicKey.algorithm != "EC" ||
                        cert.basicConstraints >= 0 || cert.hasUnsupportedCriticalExtension() ||
                        !accepts(MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)))
                        throw CertificateException("未配对的设备")
                }
                override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) = verify(c,false)
                override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?) = verify(c,true)
            }
            return SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(key), arrayOf(trust), null) }
        }
    }

    private val PURPOSE=if(browserMode) "fds-gateway-ip-2" else "fds-gateway-p0"
    private val resources = CopyOnWriteArrayList<Closeable>()
    private val stopped = AtomicBoolean()
    private val used = AtomicBoolean()
    private val budget = AtomicInteger(1024 * 1024)
    private val timer = Executors.newSingleThreadScheduledExecutor()
    init {
        timer.scheduleAtFixedRate({
            if (!runCatching(live).getOrDefault(false)) close()
        }, 200, 200, TimeUnit.MILLISECONDS)
        if (!browserMode) timer.schedule({ close() }, 300, TimeUnit.SECONDS)
    }
    override fun close() {
        if (stopped.compareAndSet(false,true)) {
            timer.shutdownNow()
            resources.forEach { runCatching { it.close() } }
        }
    }
    private fun guard() = check(!stopped.get() && live()) { "授权已结束" }
    private fun <T:Closeable> keep(s: T): T {
        resources.add(s)
        if (stopped.get()) { s.close(); error("已停止") }
        return s
    }
    private fun secure(raw: Socket, ctx: SSLContext, client: Boolean): SSLSocket {
        guard()
        stage("设备认证")
        val s = keep(ctx.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port,true) as SSLSocket)
        s.soTimeout = 10000
        s.useClientMode = client
        if (!client) s.needClientAuth = true
        s.enabledProtocols = arrayOf("TLSv1.3")
        s.sslParameters = s.sslParameters.apply { applicationProtocols = arrayOf(PURPOSE) }
        s.startHandshake()
        check(s.applicationProtocol == PURPOSE && s.session.peerCertificates.size == 1)
        guard()
        return s
    }
    private fun begin() {
        check(used.compareAndSet(false,true))
        timer.schedule({ close() },30,TimeUnit.SECONDS)
        guard()
    }
    fun browserExit(ctx:SSLContext,ready:(Int)->Unit,dial:GatewayBrowser.Egress)=use {
        check(browserMode && used.compareAndSet(false,true))
        guard()
        val listener=keep(ServerSocket(0,1,InetAddress.getLoopbackAddress()))
        listener.soTimeout=300000
        ready(listener.localPort)
        val raw=keep(listener.accept())
        listener.close()
        val peer=secure(raw,ctx,false)
        stage("公网 VPN 出口已连接")
        keep(GatewayBrowser(peer,live)).exit(dial)
    }
    fun browserClient(endpoint:InetSocketAddress,ctx:SSLContext,proxy:ServerSocket,secret:ByteArray,ready:()->Unit)=use {
        check(browserMode && used.compareAndSet(false,true))
        guard()
        val raw=keep(Socket())
        raw.connect(endpoint,10000)
        val peer=secure(raw,ctx,true)
        guard()
        ready()
        keep(GatewayBrowser(peer,live)).browser(proxy,secret)
    }

    fun serve(address: InetSocketAddress, ctx: SSLContext, ready: (Int) -> Unit,
              dial: (Socket) -> Unit) = use {
        check(used.compareAndSet(false,true))
        guard()
        val listener = keep(ServerSocket())
        listener.bind(address,1)
        ready(listener.localPort)
        val raw = keep(listener.accept())
        listener.close()
        timer.schedule({ close() },30,TimeUnit.SECONDS)
        val peer = secure(raw,ctx,false)
        check(peer.inputStream.read() == 1)
        guard()
        stage("出口解析与连接")
        val dst = keep(Socket())
        dst.soTimeout = 10000
        dial(dst)
        guard()
        peer.outputStream.write(1)
        stage("转发站点 TLS")
        fun pump(src: Socket, to: Socket) {
            val buf = ByteArray(8192)
            while (true) {
                val n = src.inputStream.read(buf)
                if (n < 0) break
                guard()
                check(budget.addAndGet(-n) >= 0)
                to.outputStream.write(buf,0,n)
            }
        }
        val up = kotlin.concurrent.thread(isDaemon=true) {
            try { pump(peer,dst) } catch (_: Exception) { } finally { close() }
        }
        try { pump(dst,peer) } finally { close(); up.join(1000) }
    }

    fun request(remote: InetSocketAddress, ctx: SSLContext,
                web: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory): Int = use {
        begin()
        stage("连接出口")
        val raw = keep(Socket())
        raw.connect(remote,10000)
        val peer = secure(raw,ctx,true)
        peer.outputStream.write(1)
        stage("等待出口")
        check(peer.inputStream.read() == 1)
        guard()
        stage("站点 TLS")
        val site = keep(web.createSocket(peer,HOST,443,true) as SSLSocket)
        site.sslParameters = site.sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
            serverNames = listOf(SNIHostName(HOST))
        }
        site.startHandshake()
        guard()
        stage("读取状态")
        site.outputStream.write("GET / HTTP/1.1\r\nHost: $HOST\r\nConnection: close\r\n\r\n".toByteArray())
        val line = StringBuilder()
        while (line.length < 1024) {
            val b = site.inputStream.read()
            check(b >= 0)
            if (b == 10) break
            line.append(b.toChar())
        }
        guard()
        check(line.length < 1024)
        Regex("""HTTP/1\.[01] ([1-5]\d\d)(?: .*)?""").matchEntire(line.toString().trimEnd())
            ?.groupValues?.get(1)?.toInt() ?: error("无效响应")
    }
}
