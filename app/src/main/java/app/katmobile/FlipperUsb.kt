package app.katmobile

import android.hardware.usb.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Byte-oriented serial transport for Flipper Zero USB CDC (or a simulated Flipper in unit tests). */
interface FlipperSerial:AutoCloseable {
    /** Read into [buf]: >0 bytes read, 0 on timeout, -1 when closed or disconnected. */
    fun read(buf:ByteArray,timeoutMs:Int):Int
    /** Write [length] bytes from [data]: bytes written, or -1 on error/closed. */
    fun write(data:ByteArray,length:Int):Int
}

/** Thread-safe ordered byte queue fed by [FlipperUsb]'s queued Bulk-IN transfers. */
internal class ByteQueue {
    private val chunks=LinkedBlockingQueue<ByteArray>()
    private var head:ByteArray?=null
    private var offset=0
    @Volatile var closed=false
        private set

    fun put(bytes:ByteArray,length:Int){
        if(length>0&&!closed)chunks.put(bytes.copyOf(length))
    }

    fun close(){
        if(!closed){
            closed=true
            chunks.offer(ByteArray(0))
        }
    }

    fun read(buf:ByteArray,timeoutMs:Int):Int {
        var n=0
        while(n<buf.size){
            var h=head
            if(h==null){
                h=if(n==0)chunks.poll(timeoutMs.toLong().coerceAtLeast(0),TimeUnit.MILLISECONDS) else chunks.poll()
                if(h==null||h.isEmpty())break
                head=h;offset=0
            }
            val take=minOf(buf.size-n,h.size-offset)
            System.arraycopy(h,offset,buf,n,take)
            n+=take;offset+=take
            if(offset==h.size)head=null
        }
        return if(n==0&&closed)-1 else n
    }
}

/**
 * Flipper Zero USB CDC ACM serial console (`0x0483:0x5740`) over Android's USB Host API.
 * Configures 115200 8N1 and asserts DTR+RTS so the Flipper starts its console session, then
 * keeps asynchronous `UsbRequest` reads queued on Bulk IN so no CDC packets are dropped.
 */
class FlipperUsb(manager:UsbManager,private val device:UsbDevice):FlipperSerial {
    private val interfaces=(0 until device.interfaceCount).map(device::getInterface)
    private val dataIface=interfaces.firstOrNull{i->
        i.interfaceClass==UsbConstants.USB_CLASS_CDC_DATA&&
            bulkEndpoint(i,UsbConstants.USB_DIR_IN)!=null&&
            bulkEndpoint(i,UsbConstants.USB_DIR_OUT)!=null
    }?:error("This USB device has no Flipper serial console (CDC data interface)")
    private val controlIface=interfaces.firstOrNull{it.interfaceClass==UsbConstants.USB_CLASS_COMM}
    private val epIn=bulkEndpoint(dataIface,UsbConstants.USB_DIR_IN)!!
    private val epOut=bulkEndpoint(dataIface,UsbConstants.USB_DIR_OUT)!!
    private val connection=manager.openDevice(device)?:error("Android could not open the Flipper Zero USB device")
    private val inbox=ByteQueue()
    private val stopped=AtomicBoolean(false)
    private val closed=AtomicBoolean(false)
    private val received=AtomicLong(0L)
    private val requests=ArrayList<UsbRequest>()
    private var reader:Thread?=null

    val description:String=runCatching{device.productName?.trim()}.getOrNull()?.takeIf{it.isNotBlank()}?:"Flipper Zero"
    val bytesReceived:Long get()=received.get()

    init {
        try{
            controlIface?.let{check(connection.claimInterface(it,true)){"The Flipper's USB control interface is busy"}}
            check(connection.claimInterface(dataIface,true)){"The Flipper's serial console is busy (another app has it)"}
            val index=(controlIface?:dataIface).id
            connection.controlTransfer(CDC_OUT,SET_LINE_CODING,0,index,lineCoding(115_200),7,1000)
            check(connection.controlTransfer(CDC_OUT,SET_CONTROL_LINE_STATE,DTR or RTS,index,null,0,1000)>=0){
                "The Flipper Zero did not accept DTR; its USB console did not open"
            }
            repeat(QUEUED){
                val req=UsbRequest()
                check(req.initialize(connection,epIn)){"Could not open Flipper USB RX queue"}
                val buf=ByteBuffer.allocateDirect(BUFFER)
                req.clientData=buf
                requests.add(req)
                check(req.queue(buf)){"Could not queue Flipper USB RX buffer"}
            }
            reader=Thread(::readLoop,"kat-flipper-usb").apply{isDaemon=true;start()}
        }catch(e:Exception){
            close()
            throw e
        }
    }

    private fun readLoop(){
        val bytes=ByteArray(BUFFER)
        try{
            while(!stopped.get()){
                val req=try{connection.requestWait(250)}catch(_:java.util.concurrent.TimeoutException){continue}?:break
                if(stopped.get())break
                val buf=req.clientData as ByteBuffer
                val n=buf.position()
                if(n>0){
                    buf.flip()
                    buf.get(bytes,0,n)
                    inbox.put(bytes,n)
                    received.addAndGet(n.toLong())
                }
                buf.clear()
                if(!stopped.get()&&!req.queue(buf))break
            }
        }catch(_:Exception){}
        finally{inbox.close()}
    }

    override fun read(buf:ByteArray,timeoutMs:Int):Int=inbox.read(buf,timeoutMs)

    @Synchronized override fun write(data:ByteArray,length:Int):Int {
        if(stopped.get())return -1
        var sent=0
        while(sent<length){
            val n=connection.bulkTransfer(epOut,data,sent,minOf(length-sent,BUFFER),2000)
            if(n<0)return if(sent>0)sent else -1
            sent+=n
        }
        return sent
    }

    override fun close(){
        stopped.set(true)
        inbox.close()
        if(closed.compareAndSet(false,true)){
            requests.forEach{runCatching{it.cancel()}}
            runCatching{reader?.join(500)}
            requests.forEach{runCatching{it.close()}}
            requests.clear()
            val index=(controlIface?:dataIface).id
            runCatching{connection.controlTransfer(CDC_OUT,SET_CONTROL_LINE_STATE,0,index,null,0,250)}
            runCatching{connection.releaseInterface(dataIface)}
            controlIface?.let{runCatching{connection.releaseInterface(it)}}
            runCatching{connection.close()}
        }
    }

    companion object {
        const val VID_STM=0x0483
        const val PID_VCP=0x5740
        private const val CDC_OUT=0x21
        private const val SET_LINE_CODING=0x20
        private const val SET_CONTROL_LINE_STATE=0x22
        private const val DTR=0x01
        private const val RTS=0x02
        private const val QUEUED=4
        private const val BUFFER=4096

        fun lineCoding(baud:Int):ByteArray=ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(baud).put(0).put(0).put(8).array()

        private fun bulkEndpoint(iface:UsbInterface,dir:Int):UsbEndpoint? =
            (0 until iface.endpointCount).map(iface::getEndpoint)
                .firstOrNull{it.type==UsbConstants.USB_ENDPOINT_XFER_BULK&&it.direction==dir}

        fun supported(vendorId:Int,productId:Int,manufacturer:String?,product:String?):Boolean {
            if(vendorId==VID_STM&&productId==PID_VCP)return true
            val m=manufacturer.orEmpty();val p=product.orEmpty()
            return m.contains("Flipper",ignoreCase=true)||p.contains("Flipper",ignoreCase=true)
        }

        fun supported(d:UsbDevice):Boolean=supported(
            d.vendorId,
            d.productId,
            runCatching{d.manufacturerName}.getOrNull(),
            runCatching{d.productName}.getOrNull()
        )
    }
}
