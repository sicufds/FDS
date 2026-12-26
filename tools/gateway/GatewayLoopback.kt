package app.fds.relay.link
import java.net.*
import kotlinx.serialization.json.*
import java.io.*
import java.security.*
import javax.net.ssl.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*

fun main() {
    fun keys(name:String) = KeyStore.getInstance("PKCS12").apply {
        FileInputStream("$name.p12").use { load(it,"changeit".toCharArray()) }
    }
    fun manager(name:String) = KeyManagerFactory.getInstance("SunX509").run {
        init(keys(name),"changeit".toCharArray()); keyManagers.first()
    }
    fun pin(name:String) = MessageDigest.getInstance("SHA-256").digest(keys(name).getCertificate("test").publicKey.encoded)
    val home = InetAddress.getLoopbackAddress()
    for (ip in listOf("127.0.0.1","10.1.1.1","172.16.0.2","100.64.1.1","169.254.1.1","192.168.3.4","::1","224.1.1.1","203.0.113.8"))
        check(!GatewayCheck.publicV4(InetAddress.getByName(ip)))
    check(GatewayCheck.publicV4(InetAddress.getByName("8.8.8.8")))
    for (mode in listOf("ok","relay","wrong-client","wrong-server","revoked","wrong-host","cancel")) {
        val alive = AtomicBoolean(true)
        val called = AtomicBoolean()
        val host = if(mode=="wrong-host") "server" else GatewayCheck.HOST
        val trusts = TrustManagerFactory.getInstance("PKIX").apply { init(keys(host)) }
        val origin = SSLContext.getInstance("TLS").apply { init(arrayOf(manager(host)),trusts.trustManagers,null) }
        val listener = origin.serverSocketFactory.createServerSocket(0,1,home)
        val web = kotlin.concurrent.thread(isDaemon=true) {
            runCatching {
                listener.accept().use { s ->
                    val input = s.getInputStream().bufferedReader()
                    check(input.readLine()=="GET / HTTP/1.1")
                    check(input.readLine()=="Host: www.12315.cn")
                    check(input.readLine()=="Connection: close")
                    check(input.readLine()=="")
                    called.set(true)
                    if(mode=="cancel") { alive.set(false); Thread.sleep(800) }
                    s.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
        }
        val ready = ArrayBlockingQueue<Int>(1)
        val dialed = AtomicBoolean()
        val exit = GatewayCheck({alive.get()}) {}
        val sp = pin("server"); val cp = pin("client")
        val transport=GatewayRelay()
        val remote=GatewayRelay()
        val tools=AtomicInteger()
        val server = kotlin.concurrent.thread {
            runCatching {
                exit.serve(InetSocketAddress(home,0),GatewayCheck.deviceContext(manager("server"),false){
                    mode!="wrong-client" && it.contentEquals(cp)
                },{ if(mode=="relay") transport.waitForClient(it); ready.put(it) }) { s ->
                    dialed.set(true)
                    if(mode=="revoked") alive.set(false)
                    s.connect(InetSocketAddress(home,listener.localPort))
                }
            }
        }
        val port = ready.poll(5,TimeUnit.SECONDS)!!
        val dest=if(mode!="relay") InetSocketAddress(home,port) else remote.dial { got,gone ->
            val rows=LinkRegistry(object:LinkRegistry.Store {
                override fun load()=emptyList<LinkRegistry.Row>()
                override fun save(rows:List<LinkRegistry.Row>) {}
            },System::currentTimeMillis)
            val host=LinkHost(rows,{error("ledger")},object:LinkHost.Runner {
                override fun generation(link:String)=Unit
                override fun run(link:String,name:String,tool:String,args:JsonObject,stopped:()->Boolean):LinkHost.Done {
                    tools.incrementAndGet(); error("unexpected tool")
                }
            },{"id"},{"test"},"test","test",31,{_,_->object:LinkPipe {
                override val peer:ByteArray?=null
                override fun pump(cipher:ByteArray,plain:ByteArray):LinkTls.Out {
                    check(cipher.isEmpty() && plain.isEmpty())
                    return LinkTls.Out(byteArrayOf(),byteArrayOf())
                }
                override fun close() {}
            }},{error("pin")},{ByteArray(it)},System::currentTimeMillis,{})
            val sid=LinkCode.encode(ByteArray(16))
            host.online(object:LinkHost.Net {
                override fun text(type:String,build:JsonObjectBuilder.()->Unit){}
                override fun bytes(b:ByteArray) {
                    val f=LinkFrame.parse(b)!!
                    if(f.type==LinkFrame.DATA) got(f.body) else gone("closed")
                }
            })
            host.frame(LinkFrame.pack(LinkFrame.OPEN,sid,byteArrayOf(LinkFrame.DAILY)))
            object:LinkClient.Wire {
                override fun send(b:ByteArray)=host.frame(LinkFrame.pack(LinkFrame.DATA,sid,b))
                override fun close()=host.frame(LinkFrame.pack(LinkFrame.CLOSE,sid))
            }
        }
        val result = runCatching {
            GatewayCheck({true}) {}.request(dest,
                GatewayCheck.deviceContext(manager("client"),true){mode!="wrong-server" && it.contentEquals(sp)},origin.socketFactory)
        }
        remote.close(); transport.close(); listener.close(); check(tools.get()==0)
        server.join(3000); web.join(3000)
        check(!server.isAlive && !web.isAlive)
        if(mode=="ok" || mode=="relay") check(result.getOrThrow()==403) else check(result.isFailure)
        check(called.get()==(mode=="ok" || mode=="relay" || mode=="cancel"))
        check(dialed.get()==(mode!="wrong-client" && mode!="wrong-server"))
        println("PASS $mode $result")
    }

    for(bad in listOf("localhost","12315.cn.evil","fake12315.cn","127.0.0.1","a..12315.cn","a@12315.cn"))
        check(!GatewayBrowser.valid(bad))
    check(GatewayBrowser.valid("login.12315.cn"))
    run {
        val alive=AtomicBoolean(true)
        val ready=ArrayBlockingQueue<Int>(1)
        val transport=GatewayRelay()
        val remote=GatewayRelay()
        val tools=AtomicInteger()
        val sp=pin("server"); val cp=pin("client")
        val proxy=ServerSocket(0,12,home)
        val origin=ServerSocket(0,12,home)
        val count=AtomicInteger()
        val go=CountDownLatch(4)
        val echo=kotlin.concurrent.thread(isDaemon=true){
            repeat(4){
                val s=origin.accept()
                kotlin.concurrent.thread(isDaemon=true){
                    s.use {
                        val bytes=ByteArray(32768)
                        DataInputStream(it.getInputStream()).readFully(bytes)
                        go.countDown()
                        check(go.await(8,TimeUnit.SECONDS))
                        it.getOutputStream().write(bytes)
                    }
                }
            }
        }
        val server=kotlin.concurrent.thread(isDaemon=true){
            runCatching {
                GatewayCheck({alive.get()},true) {}.browserExit(
                    GatewayCheck.deviceContext(manager("server"),false){it.contentEquals(cp)},
                    {transport.waitForClient(it);ready.put(it)}){host,s ->
                    check(host=="www.12315.cn")
                    count.incrementAndGet()
                    s.connect(InetSocketAddress(home,origin.localPort))
                }
            }.onFailure { if(alive.get()) it.printStackTrace() }
        }
        ready.poll(5,TimeUnit.SECONDS)!!
        val dest=remote.dial { got,gone ->
            val rows=LinkRegistry(object:LinkRegistry.Store {
                override fun load()=emptyList<LinkRegistry.Row>()
                override fun save(rows:List<LinkRegistry.Row>) {}
            },System::currentTimeMillis)
            val host=LinkHost(rows,{error("ledger")},object:LinkHost.Runner {
                override fun generation(link:String)=Unit
                override fun run(link:String,name:String,tool:String,args:JsonObject,stopped:()->Boolean):LinkHost.Done {
                    tools.incrementAndGet(); error("unexpected tool")
                }
            },{"id"},{"test"},"test","test",31,{_,_->object:LinkPipe {
                override val peer:ByteArray?=null
                override fun pump(cipher:ByteArray,plain:ByteArray):LinkTls.Out {
                    check(cipher.isEmpty() && plain.isEmpty())
                    return LinkTls.Out(byteArrayOf(),byteArrayOf())
                }
                override fun close() {}
            }},{error("pin")},{ByteArray(it)},System::currentTimeMillis,{})
            val sid=LinkCode.encode(ByteArray(16))
            host.online(object:LinkHost.Net {
                override fun text(type:String,build:JsonObjectBuilder.()->Unit){}
                override fun bytes(b:ByteArray) {
                    val f=LinkFrame.parse(b)!!
                    if(f.type==LinkFrame.DATA) got(f.body) else gone("closed")
                }
            })
            host.frame(LinkFrame.pack(LinkFrame.OPEN,sid,byteArrayOf(LinkFrame.DAILY)))
            object:LinkClient.Wire {
                override fun send(b:ByteArray)=host.frame(LinkFrame.pack(LinkFrame.DATA,sid,b))
                override fun close()=host.frame(LinkFrame.pack(LinkFrame.CLOSE,sid))
            }
        }
        val started=CountDownLatch(1)
        val allow=AtomicBoolean(false)
        val client=kotlin.concurrent.thread(isDaemon=true){
            runCatching {
                GatewayCheck({alive.get()},true) {}.browserClient(dest,
                    GatewayCheck.deviceContext(manager("client"),true){it.contentEquals(sp)},
                    proxy,{allow.get()},{started.countDown()})
            }.onFailure { if(alive.get()) it.printStackTrace() }
        }
        check(started.await(6,TimeUnit.SECONDS))
        fun rejected(destName:String){
            Socket(home,proxy.localPort).use {
                it.soTimeout=4000
                it.getOutputStream().write("CONNECT $destName HTTP/1.1\r\n\r\n".toByteArray())
                check(try{it.getInputStream().read()==-1}catch(_:SocketException){true})
            }
        }
        rejected("www.12315.cn:443")
        allow.set(true)
        rejected("www.12315.cn:80")
        rejected("www.12315.cn.evil:443")
        check(count.get()==0)
        val ok=AtomicInteger()
        val jobs=(1..4).map { i ->
            kotlin.concurrent.thread(isDaemon=true){
                Socket(home,proxy.localPort).use {
                    it.soTimeout=12000
                    val input=DataInputStream(it.getInputStream())
                    it.getOutputStream().write("CONNECT www.12315.cn:443 HTTP/1.1\r\n\r\n".toByteArray())
                    val header="HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray()
                    check(ByteArray(header.size).also(input::readFully).contentEquals(header))
                    val bytes=ByteArray(32768){(it+i).toByte()}
                    it.getOutputStream().write(bytes)
                    check(ByteArray(bytes.size).also(input::readFully).contentEquals(bytes))
                    ok.incrementAndGet()
                }
            }
        }
        jobs.forEach { it.join(15000) }
        alive.set(false)
        client.join(4000);server.join(4000)
        remote.close();transport.close();proxy.close();origin.close()
        check(!client.isAlive && !server.isAlive && tools.get()==0 && count.get()==4 && ok.get()==4)
        println("PASS browser relay: UID, port, domain, 4 concurrent streams, revoke")
    }
}
