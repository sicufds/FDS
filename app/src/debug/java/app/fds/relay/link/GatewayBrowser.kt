package app.fds.relay.link

import java.io.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.concurrent.thread

/** One authenticated stream, bounded concurrent 12315 CONNECT sessions. */
internal class GatewayBrowser(private val peer: Socket, private val live: ()->Boolean): Closeable {
    private val input=DataInputStream(peer.getInputStream())
    private val out=DataOutputStream(peer.getOutputStream())
    private val streams=ConcurrentHashMap<Int,Socket>()
    private val limit=Semaphore(12)
    private val seq=AtomicInteger()
    private val closed=AtomicBoolean()
    private val left=AtomicInteger(32*1024*1024)
    private val pending=ConcurrentHashMap.newKeySet<Socket>()
    private val opened=ConcurrentHashMap.newKeySet<Int>()
    private var listener:ServerSocket?=null
    private fun guard()=check(!closed.get() && live())
    override fun close(){
        if(closed.compareAndSet(false,true)){
            runCatching { listener?.close() }
            pending.forEach { runCatching { it.close() } }
            streams.values.forEach { runCatching { it.close() } }
            runCatching { peer.close() }
        }
    }
    companion object {
        private const val OPEN=1
        private const val OK=2
        private const val DATA=3
        private const val END=4
        fun valid(host:String)=host.length<=200 && Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)*12315\.cn""").matches(host)
        fun target(src:InputStream):String {
            val b=StringBuilder()
            while(!b.endsWith("\r\n\r\n")){
                val c=src.read()
                require(b.length<8192 && (c in 32..126 || c==13 || c==10))
                b.append(c.toChar())
            }
            val lines=b.toString().split("\r\n")
            val host=Regex("""CONNECT ([a-z0-9.-]+):443 HTTP/1\.[01]""").matchEntire(lines.first())!!.groupValues[1]
            require(valid(host))
            require(lines.drop(1).dropLast(2).all { it.contains(':') && '\r' !in it && '\n' !in it })
            return host
        }
    }
    @Synchronized private fun send(op:Int,id:Int,b:ByteArray=byteArrayOf()){
        guard()
        if(left.addAndGet(-9-b.size)<0){ close(); error("流量用尽") }
        try {
            out.writeByte(op); out.writeInt(id); out.writeInt(b.size); out.write(b); out.flush()
        } catch(e:IOException){ close(); throw e }
    }
    private fun finish(id:Int,notify:Boolean){
        val s=streams.remove(id) ?: return
        opened.remove(id)
        runCatching { s.close() }
        limit.release()
        if(notify) runCatching { send(END,id) }
    }
    private fun pump(id:Int,s:Socket){
        val buffer=ByteArray(16384)
        try {
            while(streams[id]===s){
                val n=s.getInputStream().read(buffer)
                if(n<0) break
                send(DATA,id,buffer.copyOf(n))
            }
        } catch(_:Exception){} finally { finish(id,true) }
    }
    private fun acceptLocal(server:ServerSocket,allow:(Socket)->Boolean){
        try {
            while(!closed.get()){
                val s=server.accept()
                if(!limit.tryAcquire()){ s.close(); continue }
                pending.add(s)
                thread(isDaemon=true){
                    var id=0
                    try {
                        guard()
                        s.soTimeout=5000
                        check(allow(s))
                        val host=target(s.getInputStream())
                        s.soTimeout=45000
                        id=seq.incrementAndGet()
                        streams[id]=s
                        send(OPEN,id,host.toByteArray())
                    } catch(_:Exception){
                        if(id!=0) finish(id,true) else { runCatching { s.close() }; limit.release() }
                    } finally { pending.remove(s) }
                }
            }
        } catch(_:Exception){ close() }
    }
    fun browser(server:ServerSocket,allow:(Socket)->Boolean)=use {
        listener=server
        thread(isDaemon=true){ acceptLocal(server,allow) }
        read(null)
    }
    fun exit(dial:(String,Socket)->Unit)=use { read(dial) }
    private fun read(dial:((String,Socket)->Unit)?){
        peer.soTimeout=90000
        val ids=HashSet<Int>()
        while(!closed.get()){
            val op=input.readUnsignedByte()
            val id=input.readInt()
            val n=input.readInt()
            check(id>0 && n in 0..16384 && left.addAndGet(-9-n)>=0)
            val b=ByteArray(n); input.readFully(b)
            guard()
            when(op){
                OPEN -> {
                    check(dial!=null && ids.size<1024 && ids.add(id))
                    val host=b.decodeToString(throwOnInvalidSequence=true)
                    check(valid(host))
                    if(!limit.tryAcquire()){ send(END,id); continue }
                    val s=Socket()
                    streams[id]=s
                    thread(isDaemon=true){
                        try {
                            guard()
                            s.soTimeout=45000
                            dial(host,s)
                            guard()
                            check(streams[id]===s)
                            opened.add(id)
                            send(OK,id)
                            pump(id,s)
                        } catch(_:Exception){ finish(id,true) }
                    }
                }
                OK -> {
                    check(dial==null && n==0)
                    val s=streams[id] ?: continue
                    check(opened.add(id))
                    try {
                        s.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                        thread(isDaemon=true){ pump(id,s) }
                    } catch(_:IOException){ finish(id,true) }
                }
                DATA -> {
                    val s=streams[id] ?: continue
                    check(id in opened && n>0)
                    try { s.getOutputStream().write(b) } catch(_:IOException){ finish(id,true) }
                }
                END -> { check(n==0); finish(id,false) }
                else -> error("未知帧")
            }
        }
    }
}