package app.katmobile

import java.io.InputStream

/** Keep only complete interleaved I/Q pairs in each block passed to the DSP. */
internal inline fun InputStream.readIqBlocks(format:IqFormat, consume:(ByteArray, Int)->Unit) {
    val buffer=ByteArray(16384 * format.bytesPerPair)
    var carry=0
    while(true) {
        val n=read(buffer,carry,buffer.size-carry)
        if(n<0) {
            require(carry==0) { "The IQ file contains an incomplete sample pair" }
            return
        }
        val available=carry+n
        carry=available % format.bytesPerPair
        val length=available-carry
        if(length>0) consume(buffer,length)
        if(carry>0) buffer.copyInto(buffer,0,length,available)
    }
}
