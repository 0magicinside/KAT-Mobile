package app.katmobile

import android.hardware.usb.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** The published HackRF vendor protocol: receiving (bulk IN 0x81) and transmitting (bulk OUT 0x02). */
class HackRfUsb(private val manager:UsbManager,private val device:UsbDevice):SdrUsb {
    override val kind=RadioKind.HACKRF
    override val iqFormat=IqFormat.CS8
    private val iface=(0 until device.interfaceCount).map(device::getInterface).firstOrNull{i->(0 until i.endpointCount).any{i.getEndpoint(it).address==0x81}}?:error("No HackRF RX interface")
    private val endpoint=(0 until iface.endpointCount).map(iface::getEndpoint).first{it.address==0x81&&it.type==UsbConstants.USB_ENDPOINT_XFER_BULK}
    private val txEndpoint=(0 until iface.endpointCount).map(iface::getEndpoint).firstOrNull{it.address==0x02&&it.type==UsbConstants.USB_ENDPOINT_XFER_BULK}
    private val connection=manager.openDevice(device)?:error("Android could not open the USB device")
    private val stopped=AtomicBoolean(false)
    private val queued=ArrayList<UsbRequest>()
    @Volatile private var tuneGeneration=0L
    override val description:String
    init {
        try{
            check(connection.claimInterface(iface,true)){"The USB interface is busy"}
            val version=ByteArray(128);val n=connection.controlTransfer(0xC0,15,0,0,version,version.size,1000)
            check(n>0){"HackRF did not respond to the firmware request"}
            description=String(version,0,n).trimEnd('\u0000')
        }catch(e:Exception){connection.close();throw e}
    }
    override fun sampleRate(s:RadioSettings):Int=s.sampleRate
    @Synchronized fun control(c:Control){
        check(!stopped.get()){"The USB connection is closed"}
        val result=connection.controlTransfer(if(c.input)0xC0 else 0x40,c.request,c.value,c.index,c.data,c.data.size,1000)
        check(result==c.data.size&&(!c.input||c.request !in listOf(19,20,21)||c.data[0].toInt()!=0)){"HackRF request ${c.request} rejected ($result)"}
    }
    override fun configure(s:RadioSettings,center:Long){Wire.configuration(s).map{if(it.request==16)Wire.frequency(center)else it}.forEach(::control)}
    fun hopTo(center:Long,from:RxGain,to:RxGain){
        // Disable the RF stage before retuning, enable it only after the new gain is set.
        if(from.amp && !to.amp)control(Control(false,17,0))
        control(Wire.frequency(center))
        if(from.lna!=to.lna)control(Control(true,19,index=to.lna,data=ByteArray(1)))
        if(from.vga!=to.vga)control(Control(true,20,index=to.vga,data=ByteArray(1)))
        if(!from.amp && to.amp)control(Control(false,17,1))
        tuneGeneration++
    }
    override fun tune(hz:Long){control(Wire.frequency(hz));tuneGeneration++}
    override fun isCurrentGeneration(generation:Long)=generation==tuneGeneration
    override fun read(hopping:Boolean,consume:(ByteArray,Int,Long)->Unit){
        val buffers=ArrayList<ByteBuffer>()
        val capacity=transferSize(hopping)
        val generations=HashMap<UsbRequest,Long>()
        try{
            repeat(8){val request=UsbRequest();check(request.initialize(connection,endpoint)){"Could not open the USB RX queue"};val buffer=ByteBuffer.allocateDirect(capacity);request.clientData=buffer;buffers.add(buffer);synchronized(queued){queued.add(request)};generations[request]=tuneGeneration;check(request.queue(buffer)){"The USB buffer was rejected"}}
            control(Control(false,1,value=1))
            val bytes=ByteArray(capacity);var last=android.os.SystemClock.elapsedRealtime()
            val gone=UsbGone("HackRF")
            while(!stopped.get()){
                val request=try{connection.requestWait(1000).also{if(it==null&&!stopped.get())gone.refused()else gone.answered()}}catch(_:java.util.concurrent.TimeoutException){null}
                if(stopped.get())break
                if(request==null){if(android.os.SystemClock.elapsedRealtime()-last>5000)error("No USB data. Check the OTG cable and power supply.");continue}
                val buffer=request.clientData as ByteBuffer;val length=buffer.position()
                if(length>0&&generations[request]==tuneGeneration){require(length%2==0){"Incomplete IQ sample"};buffer.flip();buffer.get(bytes,0,length);consume(bytes,length,generations.getValue(request));last=android.os.SystemClock.elapsedRealtime()}
                buffer.clear();generations[request]=tuneGeneration;if(!stopped.get())check(request.queue(buffer)){"USB RX transfer interrupted"}
            }
        }finally{
            runCatching{if(!stopped.get())control(Control(false,1))}
            synchronized(queued){queued.forEach{runCatching{it.cancel()};runCatching{it.close()}};queued.clear()}
        }
    }
    /** Send [iq] (KAT's core: 2 MS/s, the waveform 500 kHz above the LO) on [carrierHz]. Receiving must be stopped. */
    fun transmit(iq:ByteArray,carrierHz:Long,vgaGain:Int,amp:Boolean,cancelled:()->Boolean={false}){
        check(!stopped.get()){"The USB connection is closed"}
        val out=txEndpoint?:error("This HackRF has no transmit endpoint")
        val pipe=OutPipe(connection,out)
        try{HackRfTx(::control,pipe).send(iq,carrierHz,vgaGain,amp,cancelled)}finally{pipe.close()}
    }
    private val closed=AtomicBoolean(false)
    /** Ends [read], from any thread: its transfers are cancelled, which wakes it. Closing the connection
     * under it (as this did) left it waiting for up to a second, before every send too. */
    override fun stop(){if(stopped.compareAndSet(false,true)){
        runCatching{connection.controlTransfer(0x40,1,0,0,null,0,500)}
        synchronized(queued){queued.forEach{runCatching{it.cancel()}}}
    }}
    override fun close(){stop();if(closed.compareAndSet(false,true))connection.close()}

    /** The bulk OUT endpoint with [DEPTH] chunks in flight (libhackrf keeps 4 transfers), so the HackRF never waits for the next one. */
    private class OutPipe(private val connection:UsbDeviceConnection,endpoint:UsbEndpoint):TxSink {
        // Android 8 takes at most 16 KiB per transfer, as for reading ([transferSize]): every send failed there.
        private val limit=if(android.os.Build.VERSION.SDK_INT>=28)HackRfTx.CHUNK else 16384
        private val requests=List(DEPTH*(HackRfTx.CHUNK/limit)){UsbRequest().also{check(it.initialize(connection,endpoint)){"Could not open the USB TX queue"};it.clientData=ByteBuffer.allocateDirect(limit)}}
        private val idle=ArrayDeque(requests)
        private var busy=0
        override val capacity=DEPTH*HackRfTx.CHUNK
        override fun write(data:ByteArray,offset:Int,length:Int){
            require(length in 1..HackRfTx.CHUNK)
            var at=offset
            while(at<offset+length){
                val n=minOf(limit,offset+length-at)
                val request=idle.removeFirstOrNull()?:await()
                val buffer=request.clientData as ByteBuffer
                buffer.clear();buffer.put(data,at,n);buffer.flip()
                check(request.queue(buffer)){"The USB transfer was refused"}
                busy++;at+=n
            }
        }
        override fun drain(){while(busy>0)idle.addLast(await())}
        private fun await():UsbRequest{
            val done=try{connection.requestWait(2000)}catch(_:java.util.concurrent.TimeoutException){null}?:error("The HackRF stopped taking samples")
            busy--
            // Android hands back a transfer that failed like one that went through: only its count tells. The
            // hole on air was reported as "Sent", and the counter moved on.
            check(!(done.clientData as ByteBuffer).hasRemaining()){"The HackRF took only part of a transfer"}
            return done
        }
        fun close(){requests.forEach{runCatching{it.cancel()};runCatching{it.close()}}}
        companion object{const val DEPTH=4}
    }
    companion object {
        /** Bytes per USB read: 256 KiB on Android 9+, 16 KiB below (the platform's limit). Short
         * queues keep a hop from spending its dwell on old-frequency samples. */
        fun transferSize(hopping:Boolean)=if(!hopping&&android.os.Build.VERSION.SDK_INT>=28)262144 else 16384
        fun supported(d:UsbDevice)=d.vendorId==0x1d50&&d.productId in listOf(0x6089,0x604b,0xcc15)
        fun devices(manager:UsbManager)=manager.deviceList.values.filter(::supported).sortedBy{it.deviceName}
    }
}
