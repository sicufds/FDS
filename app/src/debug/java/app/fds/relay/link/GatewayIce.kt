package app.fds.relay.link

import android.content.Context
import org.webrtc.*
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Reliable data only. ICE has STUN but no TURN credentials or relay candidates. */
internal class GatewayIce private constructor(private val factory:PeerConnectionFactory):GatewayDirect {
    companion object {
        private val factories=mutableMapOf<Boolean,PeerConnectionFactory>()
        private var initialized=false
        @Synchronized fun create(context:Context,exit:Boolean):GatewayIce {
            if(!initialized){
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                    .builder(context.applicationContext).createInitializationOptions())
                initialized=true
            }
            val factory=factories.getOrPut(exit) {
                val options=PeerConnectionFactory.Options().apply {
                    networkIgnoreMask=PeerConnectionFactory.Options.ADAPTER_TYPE_VPN or
                        PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
                    if(exit) networkIgnoreMask=networkIgnoreMask or PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or
                        PeerConnectionFactory.Options.ADAPTER_TYPE_ETHERNET
                }
                PeerConnectionFactory.builder().setOptions(options).createPeerConnectionFactory()
            }
            return GatewayIce(factory).apply {
                try { initChannel() } catch(t:Throwable){close();throw t}
            }
        }
    }

    private val gathered=CountDownLatch(1)
    private val opened=CountDownLatch(1)
    private val closed=AtomicBoolean()
    private val stopped=AtomicBoolean()
    private val incoming=ArrayBlockingQueue<ByteArray>(256)
    private lateinit var pc:PeerConnection
    private lateinit var dc:DataChannel
    private val access=Any()
    @Volatile private var pipe:Socket?=null
    private fun stopIO(){
        if(stopped.compareAndSet(false,true)){
            gathered.countDown();opened.countDown()
            incoming.clear(); incoming.offer(byteArrayOf())
            runCatching { pipe?.close() }
        }
    }
    private fun initChannel(){
        val stun=PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
        val cfg=PeerConnection.RTCConfiguration(listOf(stun)).apply {
            disableIPv6OnWifi=false
            maxIPv6Networks=4
            tcpCandidatePolicy=PeerConnection.TcpCandidatePolicy.DISABLED
            sdpSemantics=PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        pc=requireNotNull(factory.createPeerConnection(cfg,object:PeerConnection.Observer {
            override fun onIceGatheringChange(s:PeerConnection.IceGatheringState){
                if(s==PeerConnection.IceGatheringState.COMPLETE) gathered.countDown()
            }
            override fun onIceConnectionChange(s:PeerConnection.IceConnectionState){
                if(s==PeerConnection.IceConnectionState.FAILED || s==PeerConnection.IceConnectionState.CLOSED) stopIO()
            }
            override fun onSignalingChange(s:PeerConnection.SignalingState) {}
            override fun onIceConnectionReceivingChange(r:Boolean) {}
            override fun onIceCandidate(c:IceCandidate) {}
            override fun onIceCandidatesRemoved(c:Array<out IceCandidate>) {}
            override fun onAddStream(s:MediaStream) {}
            override fun onRemoveStream(s:MediaStream) {}
            override fun onDataChannel(c:DataChannel) { stopIO() }
            override fun onRenegotiationNeeded() {}
        }))
        dc=requireNotNull(pc.createDataChannel("fds-vpn",DataChannel.Init().apply {
            negotiated=true;id=0;ordered=true
        }))
        dc.registerObserver(object:DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount:Long) {}
            override fun onStateChange(){
                when(dc.state()){
                    DataChannel.State.OPEN -> opened.countDown()
                    DataChannel.State.CLOSING,DataChannel.State.CLOSED -> stopIO()
                    else -> Unit
                }
            }
            override fun onMessage(b:DataChannel.Buffer){
                if(stopped.get()) return
                val n=b.data.remaining()
                if(!b.binary || n !in 1..16384 || !incoming.offer(ByteArray(n).also { b.data.get(it) })) stopIO()
            }
        })
    }
    private class Result:SdpObserver {
        val value=CompletableFuture<SessionDescription?>()
        override fun onCreateSuccess(d:SessionDescription){value.complete(d)}
        override fun onSetSuccess(){value.complete(null)}
        override fun onCreateFailure(e:String){value.completeExceptionally(IOException("ICE offer"))}
        override fun onSetFailure(e:String){value.completeExceptionally(IOException("ICE description"))}
    }
    private fun step(fn:(SdpObserver)->Unit):SessionDescription? {
        val result=Result()
        synchronized(access){ check(!stopped.get());fn(result) }
        return result.value.get(3,TimeUnit.SECONDS)
    }
    private fun remote(type:SessionDescription.Type,sdp:String){
        val media=sdp.lineSequence().filter { it.startsWith("m=") }.toList()
        require(media.size==1 && media.single().startsWith("m=application "))
        require(" typ relay" !in sdp && "a=fingerprint:" in sdp)
        step { pc.setRemoteDescription(it,SessionDescription(type,sdp)) }
    }
    private fun local(offer:Boolean):String {
        val d=requireNotNull(step {
            if(offer) pc.createOffer(it,MediaConstraints()) else pc.createAnswer(it,MediaConstraints())
        })
        step { pc.setLocalDescription(it,d) }
        gathered.await(2500,TimeUnit.MILLISECONDS)
        return synchronized(access){
            check(!stopped.get())
            val s=pc.localDescription.description
            check("a=candidate:" in s && " typ relay" !in s && s.toByteArray().size<=49152)
            s
        }
    }
    override fun offer()=local(true)
    override fun answer(offer:String):String {
        remote(SessionDescription.Type.OFFER,offer)
        return local(false)
    }
    override fun connect(answer:String?):Socket {
        if(answer!=null) remote(SessionDescription.Type.ANSWER,answer)
        check(opened.await(8,TimeUnit.SECONDS) && !stopped.get())
        // Local socket pair adapts the ordered channel to Android's SSLSocket.
        val home=InetAddress.getLoopbackAddress()
        val app=Socket()
        try {
            ServerSocket(0,1,home).use { listener ->
                listener.soTimeout=2000
                app.connect(InetSocketAddress(home,listener.localPort),2000)
                val io=listener.accept()
                pipe=io
                check(io.port==app.localPort && !stopped.get())
                io.tcpNoDelay=true
                app.tcpNoDelay=true
                thread(isDaemon=true,name="gateway-ice-in"){
                    try {
                        while(!stopped.get()){
                            val b=incoming.take()
                            if(b.isEmpty()) break
                            io.getOutputStream().write(b)
                        }
                    } catch(_:IOException){} finally { stopIO() }
                }
                thread(isDaemon=true,name="gateway-ice-out"){
                    try {
                        val buf=ByteArray(16384)
                        while(!stopped.get()){
                            val n=io.getInputStream().read(buf)
                            if(n<0) break
                            while(synchronized(access){!stopped.get() && dc.bufferedAmount()>524288}) Thread.sleep(5)
                            synchronized(access){
                                check(!stopped.get() && dc.send(DataChannel.Buffer(ByteBuffer.wrap(buf,0,n),true)))
                            }
                        }
                    } catch(_:Exception){} finally {stopIO()}
                }
            }
            return app
        } catch(e:Exception){ app.close();pipe?.close();throw e }
    }
    override fun close(){
        if(!closed.compareAndSet(false,true)) return
        stopIO()
        synchronized(access){
            if(::dc.isInitialized) runCatching { dc.unregisterObserver();dc.close();dc.dispose() }
            if(::pc.isInitialized) runCatching { pc.dispose() }
        }
    }
}