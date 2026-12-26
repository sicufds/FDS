package app.fds.relay.link

import java.io.Closeable
import java.net.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Opaque TLS records only. One disposable stream per foreground check. */
internal class GatewayRelay : Closeable {
    private val marker = "FDS-GATEWAY-P0".toByteArray()
    private val incoming = ArrayBlockingQueue<ByteArray>(64)
    private val drained=java.util.concurrent.CountDownLatch(1)
    fun awaitDrain() { drained.await(2,java.util.concurrent.TimeUnit.SECONDS) }
    @Volatile private var connected:Socket?=null
    private val closed = AtomicBoolean()
    private val claimed = AtomicBoolean()
    private val local = InetAddress.getLoopbackAddress()
    private val socket = Socket()
    private val wire = AtomicReference<LinkClient.Wire?>()
    private var listener: ServerSocket? = null
    private var registration: ((ByteArray, (ByteArray?) -> Unit) -> ((ByteArray?) -> Unit)?)? = null
    private fun receive(data:ByteArray?) {
        if (closed.get()) return
        if(data==null) {
            if(!incoming.offer(ByteArray(0))) close()
            return
        }
        if (data.isEmpty() || data.size > LinkFrame.MAX || !incoming.offer(data)) close()
    }
    private fun bridge(s:Socket, send:(ByteArray?)->Unit) {
        try {
            connected=s
            check(!closed.get())
            s.tcpNoDelay=true
            thread(isDaemon=true) {
                try {
                    while(!closed.get()) {
                        val bytes=incoming.take()
                        if(bytes.isEmpty()) { s.shutdownOutput(); break }
                        s.getOutputStream().write(bytes)
                    }
                } catch (_:Exception) { close() }
            }
            val buf=ByteArray(8192)
            while(!closed.get()) {
                val n=s.getInputStream().read(buf)
                if(n<0) break
                send(buf.copyOf(n))
            }
        } finally {
            s.close()
            close()
            try { send(null) } finally { drained.countDown() }
        }
    }
    fun waitForClient(port:Int) {
        val hook: (ByteArray,(ByteArray?)->Unit)->((ByteArray?)->Unit)? = { first, send ->
            if(!marker.contentEquals(first) || closed.get() || !claimed.compareAndSet(false,true)) null
            else {
                thread(isDaemon=true) {
                    try {
                        socket.connect(InetSocketAddress(local,port),3000)
                        bridge(socket,send)
                    } catch (_:Exception) { close() }
                }
                ::receive
            }
        }
        registration=hook
        LinkHost.debugStream=hook
    }
    fun dial(open: ((ByteArray)->Unit, (String)->Unit)->LinkClient.Wire): InetSocketAddress {
        val server=ServerSocket(0,1,local)
        listener=server
        val endpoint=InetSocketAddress(local,server.localPort)
        val w=open(::receive,{ receive(null) })
        wire.set(w)
        if(closed.get()) { w.close(); error("已断开") }
        w.send(marker)
        thread(isDaemon=true) {
            try {
                server.soTimeout=10000
                server.accept().use { s ->
                    server.close()
                    bridge(s) { if(it!=null) w.send(it) }
                }
            } catch (_:Exception) { close() }
        }
        return endpoint
    }
    override fun close() {
        if(closed.compareAndSet(false,true)) {
            if(registration!=null && LinkHost.debugStream===registration) LinkHost.debugStream=null
            incoming.clear()
            incoming.offer(ByteArray(0))
            runCatching { listener?.close() }
            runCatching { connected?.close() }
            runCatching { socket.close() }
            runCatching { wire.get()?.close() }
        }
    }
}