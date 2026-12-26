package app.fds.relay.link

import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.concurrent.thread

/** Wire v2. Numeric destinations only. Each exit operation is bound to the approved network. */
internal class GatewayBrowser(private val peer:Socket, private val live:()->Boolean):Closeable {
    interface Egress {
        fun tcp(s:Socket,remote:InetSocketAddress)
        fun udp(s:DatagramSocket,remote:InetSocketAddress)
    }
    companion object {
        const val OPEN=1
        const val OK=2
        const val DATA=3
        const val END=4
        const val UDP=5
        fun publicIp(ip:InetAddress):Boolean {
            if(ip is Inet4Address) return GatewayCheck.publicV4(ip)
            val a=ip.address.map { it.toInt() and 255 }
            if(ip !is Inet6Address || a[0] !in 32..63) return false
            return !(a[0]==32 && (a[1]==2 || a[1]==1 && (a[2]<2 || a[2]==13 && a[3]==184))
                || a[0]==63 && a[1]==255 && a[2]<16)
        }
        fun address(input:DataInputStream):InetSocketAddress {
            val b=ByteArray(when(input.readUnsignedByte()){1->4;4->16;else->error("numeric IP required")})
            input.readFully(b)
            val ip=InetAddress.getByAddress(b)
            require(ip.address.size==b.size)
            return InetSocketAddress(ip,input.readUnsignedShort())
        }
        fun encode(a:InetSocketAddress):ByteArray {
            val b=a.address.address
            return byteArrayOf(if(b.size==4) 1 else 4)+b+byteArrayOf((a.port ushr 8).toByte(),a.port.toByte())
        }
        private val success=byteArrayOf(5,0,0,1,127,0,0,1,0,0)
    }
    private val source=DataInputStream(peer.getInputStream())
    private val sink=DataOutputStream(BufferedOutputStream(peer.getOutputStream()))
    private val dead=AtomicBoolean()
    private val next=AtomicInteger()
    private val slots=Semaphore(96)
    private val pending=ConcurrentHashMap.newKeySet<Socket>()
    private val streams=ConcurrentHashMap<Int,Socket>()
    private val opened=ConcurrentHashMap.newKeySet<Int>()
    private val datagrams=ConcurrentHashMap<Pair<Int,InetSocketAddress>,DatagramSocket>()
    private val associations=ConcurrentHashMap.newKeySet<Int>()
    @Volatile private var listener:ServerSocket?=null
    private fun guard()=check(!dead.get() && live())
    override fun close(){
        if(!dead.compareAndSet(false,true)) return
        runCatching { listener?.close() }
        pending.forEach { runCatching { it.close() } }
        streams.values.forEach { runCatching { it.close() } }
        datagrams.values.forEach { it.close() }
        runCatching { peer.close() }
    }
    @Synchronized private fun send(op:Int,id:Int,b:ByteArray=byteArrayOf()){
        guard()
        require(b.size<=65535)
        try {
            sink.writeByte(op);sink.writeInt(id);sink.writeShort(b.size);sink.write(b);sink.flush()
        } catch(e:IOException){close();throw e}
    }
    private fun end(id:Int,notify:Boolean){
        associations.remove(id)
        datagrams.keys.filter { it.first==id }.forEach { datagrams.remove(it)?.close() }
        val s=streams.remove(id)
        opened.remove(id)
        if(s!=null){runCatching { s.close() };slots.release()}
        if(notify) runCatching { send(END,id) }
    }
    private fun pump(id:Int,s:Socket){
        val b=ByteArray(16384)
        try {
            while(streams[id]===s){
                val n=s.getInputStream().read(b)
                if(n<0) break
                send(DATA,id,b.copyOf(n))
            }
        } catch(_:Exception){} finally { end(id,true) }
    }
    // HEV UDP-over-TCP uses command 5 and a two-byte payload size followed by header size.
    private fun local(s:Socket,secret:ByteArray){
        var id=0
        try {
            guard()
            s.soTimeout=8000
            val input=DataInputStream(s.getInputStream())
            val out=s.getOutputStream()
            fun field()=ByteArray(input.readUnsignedByte()).also(input::readFully)
            check(input.readUnsignedByte()==5 && 2.toByte() in field())
            out.write(byteArrayOf(5,2))
            check(input.readUnsignedByte()==1 && field().contentEquals("fds".toByteArray()))
            check(MessageDigest.isEqual(field(),secret))
            out.write(byteArrayOf(1,0))
            check(input.readUnsignedByte()==5)
            val cmd=input.readUnsignedByte()
            check(input.readUnsignedByte()==0)
            val addr=address(input)
            guard()
            id=next.incrementAndGet()
            streams[id]=s
            pending.remove(s)
            s.soTimeout=0
            if(cmd==1){
                check(publicIp(addr.address) && addr.port>0)
                send(OPEN,id,encode(addr))
                return
            }
            check(cmd==5)
            associations.add(id)
            out.write(success)
            while(!dead.get()){
                val n=input.readUnsignedShort()
                val h=input.readUnsignedByte()
                val dst=address(input)
                val head=encode(dst)
                check(h==3+head.size && n<=65507 && dst.port>0)
                val data=ByteArray(n).also(input::readFully)
                if(publicIp(dst.address)) send(UDP,id,head+data)
            }
        } catch(_:Exception){}
        pending.remove(s)
        if(id==0){runCatching { s.close() };slots.release()} else end(id,true)
    }
    fun browser(server:ServerSocket,secret:ByteArray)=use {
        listener=server
        thread(isDaemon=true){
            try {
                while(!dead.get()){
                    val s=server.accept()
                    if(!slots.tryAcquire()){s.close();continue}
                    pending.add(s)
                    thread(isDaemon=true){local(s,secret)}
                }
            } catch(_:IOException){close()}
        }
        read(null)
    }
    fun exit(dial:Egress)=use { read(dial) }
    private fun datagram(id:Int,b:ByteArray,egress:Egress?){
        val input=DataInputStream(b.inputStream())
        val dst=address(input)
        val data=input.readBytes()
        if(!publicIp(dst.address) || dst.port==0 || data.size>65507) return
        if(egress==null){
            if(id !in associations) return
            val s=streams[id] ?: return
            try {
                s.getOutputStream().write(byteArrayOf((data.size ushr 8).toByte(),data.size.toByte(),
                    (3+b.size-data.size).toByte())+b)
            } catch(_:IOException){end(id,true)}
            return
        }
        val key=id to dst
        try {
            val socket=datagrams[key] ?: run {
                if(datagrams.size>=128) return
                val d=DatagramSocket(null)
                try {
                    guard()
                    egress.udp(d,dst)
                    d.soTimeout=60000
                    datagrams[key]=d
                    guard()
                } catch(e:Exception){datagrams.remove(key,d);d.close();throw e}
                thread(isDaemon=true){
                    try {
                        val buf=ByteArray(65507)
                        while(!dead.get()){
                            val p=DatagramPacket(buf,buf.size)
                            d.receive(p)
                            send(UDP,id,encode(dst)+buf.copyOf(p.length))
                        }
                    } catch(_:Exception){} finally {datagrams.remove(key,d);d.close()}
                }
                d
            }
            guard()
            socket.send(DatagramPacket(data,data.size))
        } catch(_:Exception){datagrams.remove(key)?.close()}
    }
    private fun read(egress:Egress?){
        peer.soTimeout=90000
        thread(isDaemon=true){
            try {
                while(!dead.get()){
                    Thread.sleep(20000)
                    if(!dead.get()) send(6,1)
                }
            } catch(_:Exception){close()}
        }
        while(!dead.get()){
            val op=source.readUnsignedByte()
            val id=source.readInt()
            val b=ByteArray(source.readUnsignedShort()).also(source::readFully)
            guard()
            check(id>0)
            when(op){
                OPEN->{
                    check(egress!=null && !streams.containsKey(id))
                    val dst=address(DataInputStream(b.inputStream()))
                    if(!publicIp(dst.address)||dst.port==0||!slots.tryAcquire()){send(END,id);continue}
                    val s=Socket()
                    streams[id]=s
                    thread(isDaemon=true){
                        try {
                            guard()
                            egress.tcp(s,dst)
                            guard()
                            check(streams[id]===s)
                            opened.add(id)
                            send(OK,id)
                            pump(id,s)
                        } catch(_:Exception){end(id,true)}
                    }
                }
                OK->{
                    check(egress==null)
                    val s=streams[id] ?: continue
                    check(id !in associations && opened.add(id))
                    try {
                        s.getOutputStream().write(success)
                        thread(isDaemon=true){pump(id,s)}
                    } catch(_:Exception){end(id,true)}
                }
                DATA->{
                    val s=streams[id] ?: continue
                    if(id !in opened){end(id,true);continue}
                    try {s.getOutputStream().write(b)} catch(_:IOException){end(id,true)}
                }
                END->end(id,false)
                UDP->datagram(id,b,egress)
                6->check(b.isEmpty())
                else->error("unknown frame")
            }
        }
    }
}