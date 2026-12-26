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

    for(ip in listOf("127.0.0.1","169.254.169.254","10.1.1.1","::1","fc00::1","fe80::1","2001:db8::1","2002::1"))
        check(!GatewayBrowser.publicIp(InetAddress.getByName(ip)))
    for(mode in listOf("legacy","direct","fallback","strict-client","strict-exit")){
        val relayBytes=AtomicLong()
        val rejected=AtomicInteger()
        val strict=mode.startsWith("strict")
        val via=ServerSocket(0,1,home).apply { soTimeout=6000 }
        fun candidate()=object:GatewayDirect {
            override fun offer()="local-test"
            override fun answer(offer:String):String {check(offer=="local-test");return "answer"}
            override fun connect(answer:String?):Socket {
                check(mode=="direct")
                return if(answer!=null) Socket(home,via.localPort) else via.accept()
            }
            override fun close(){via.close()}
        }
        val secret="test-key".toByteArray()
        val dns=DatagramSocket(0,home)
        dns.soTimeout=15000
        kotlin.concurrent.thread(isDaemon=true){
            repeat(if(strict) 0 else 2){
                val p=DatagramPacket(ByteArray(4096),4096)
                dns.receive(p)
                dns.send(p)
            }
        }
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
            repeat(if(strict) 0 else 4){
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
                GatewayCheck({alive.get()},true) {}.apply {
                    if(mode!="legacy") preferDirect(mode!="strict-exit",transport::close,::candidate)
                }.browserExit(
                    GatewayCheck.deviceContext(manager("server"),false){it.contentEquals(cp)},
                    {transport.waitForClient(it);ready.put(it)},object:GatewayBrowser.Egress {
                        override fun tcp(s:Socket,remote:InetSocketAddress){
                            check(remote.port in 8001..8004)
                            count.incrementAndGet()
                            s.connect(InetSocketAddress(home,origin.localPort))
                        }
                        override fun udp(s:DatagramSocket,remote:InetSocketAddress){
                            check(remote.port==53 || remote.port==443)
                            s.connect(InetSocketAddress(home,dns.localPort))
                        }
                    })
            }.onFailure { if(it is DirectRequired) rejected.incrementAndGet() else if(alive.get()) it.printStackTrace() }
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
                    if(f.type==LinkFrame.DATA) { relayBytes.addAndGet(f.body.size.toLong());got(f.body) } else gone("closed")
                }
            })
            host.frame(LinkFrame.pack(LinkFrame.OPEN,sid,byteArrayOf(LinkFrame.DAILY)))
            object:LinkClient.Wire {
                override fun send(b:ByteArray){relayBytes.addAndGet(b.size.toLong());host.frame(LinkFrame.pack(LinkFrame.DATA,sid,b))}
                override fun close()=host.frame(LinkFrame.pack(LinkFrame.CLOSE,sid))
            }
        }
        val started=CountDownLatch(1)
        val allow=AtomicBoolean(false)
        val client=kotlin.concurrent.thread(isDaemon=true){
            runCatching {
                GatewayCheck({alive.get()},true) {}.apply {
                    if(mode!="legacy") preferDirect(mode!="strict-client",remote::close,::candidate)
                }.browserClient(dest,
                    GatewayCheck.deviceContext(manager("client"),true){it.contentEquals(sp)},
                    proxy,secret,{started.countDown()})
            }.onFailure { if(it is DirectRequired) rejected.incrementAndGet() else if(alive.get()) it.printStackTrace() }
        }
        if(strict){
            server.join(7000);client.join(7000)
            check(started.count==1L && count.get()==0 && rejected.get()==2)
            remote.close();transport.close();proxy.close();origin.close();dns.close();via.close()
            println("PASS $mode: no data / no fallback")
            continue
        }
        check(started.await(10,TimeUnit.SECONDS))
        Thread.sleep(100)
        val signal=relayBytes.get()
        fun auth(s:Socket,key:ByteArray=secret){
            s.soTimeout=5000
            val out=s.getOutputStream()
            val input=DataInputStream(s.getInputStream())
            out.write(byteArrayOf(5,1,2))
            check(input.readUnsignedShort()==1282)
            out.write(byteArrayOf(1,3,102,100,115,key.size.toByte())+key)
            check(input.readUnsignedShort()==256)
        }
        fun start(s:Socket,cmd:Int,dst:InetSocketAddress){
            s.getOutputStream().write(byteArrayOf(5,cmd.toByte(),0)+GatewayBrowser.encode(dst))
            val response=ByteArray(10)
            DataInputStream(s.getInputStream()).readFully(response)
            check(response[0].toInt()==5 && response[1].toInt()==0)
        }
        Socket(home,proxy.localPort).use { check(runCatching{auth(it,byteArrayOf(1))}.exceptionOrNull() is EOFException) }
        Socket(home,proxy.localPort).use {
            auth(it)
            check(runCatching{start(it,1,InetSocketAddress(home,80))}.exceptionOrNull() is EOFException)
        }
        Socket(home,proxy.localPort).use {
            auth(it); start(it,5,InetSocketAddress("0.0.0.0",0))
            for(dst in listOf(InetSocketAddress("223.5.5.5",53),InetSocketAddress("2606:4700:4700::1111",443))){
                val a=GatewayBrowser.encode(dst)
                val data=ByteArray(1200){ it.toByte() }
                val packet=byteArrayOf(4,176.toByte(),(3+a.size).toByte())+a+data
                it.getOutputStream().write(packet)
                val back=ByteArray(packet.size)
                DataInputStream(it.getInputStream()).readFully(back)
                check(packet.contentEquals(back))
            }
        }
        dns.close()
        check(count.get()==0)
        val ok=AtomicInteger()
        val jobs=(1..4).map { i ->
            kotlin.concurrent.thread(isDaemon=true){
                Socket(home,proxy.localPort).use {
                    it.soTimeout=12000
                    val input=DataInputStream(it.getInputStream())
                    auth(it)
                    start(it,1,InetSocketAddress(if(i%2==0) "2606:4700:4700::1111" else "1.1.1.1",8000+i))
                    val bytes=ByteArray(32768){(it+i).toByte()}
                    it.getOutputStream().write(bytes)
                    check(ByteArray(bytes.size).also(input::readFully).contentEquals(bytes))
                    ok.incrementAndGet()
                }
            }
        }
        jobs.forEach { it.join(15000) }
        val transferred=relayBytes.get()-signal
        alive.set(false)
        client.join(4000);server.join(4000)
        remote.close();transport.close();proxy.close();origin.close()
        check(!client.isAlive && !server.isAlive && tools.get()==0 && count.get()==4 && ok.get()==4)
        via.close()
        check(if(mode=="direct") transferred==0L else transferred>=262144L)
        println("PASS $mode: relay before payload=$signal, during payload=$transferred bytes")
    }
}
