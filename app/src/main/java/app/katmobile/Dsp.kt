package app.katmobile

import kotlin.math.*

/** Keeps one actual IQ window from the strongest sampled part of each display interval. */
internal class SpectrumWindow(private val unsigned:Boolean){
    private val samples=ByteArray(2048)
    private var best=-1L
    fun clear(){best=-1L}
    fun observe(data:ByteArray,length:Int){
        var start=0
        while(start+samples.size<=length){
            var energy=0L
            var i=start
            while(i<start+samples.size){
                val a=if(unsigned)(data[i].toInt() and 255)-128 else data[i].toInt()
                val b=if(unsigned)(data[i+1].toInt() and 255)-128 else data[i+1].toInt()
                energy+=a*a+b*b
                i+=64
            }
            if(energy>best){best=energy;data.copyInto(samples,0,start,start+samples.size)}
            start+=samples.size
        }
    }
    fun finish():List<Float>{
        if(best<0)return emptyList()
        clear()
        return Spectrum.fft(samples,unsigned=unsigned)
    }
}

object Spectrum {
    internal fun transform(re:DoubleArray, im:DoubleArray) {
        val size=re.size
        var j=0
        for(i in 1 until size){var bit=size shr 1;while(j and bit!=0){j=j xor bit;bit=bit shr 1};j=j xor bit;if(i<j){val r=re[i];re[i]=re[j];re[j]=r;val q=im[i];im[i]=im[j];im[j]=q}}
        var len=2
        while(len<=size){val angle=-2*PI/len;val wr0=cos(angle);val wi0=sin(angle)
            for(start in 0 until size step len){var wr=1.0;var wi=0.0
                for(k in 0 until len/2){val a=start+k;val b=a+len/2;val r=re[b]*wr-im[b]*wi;val q=re[b]*wi+im[b]*wr
                    re[b]=re[a]-r;im[b]=im[a]-q;re[a]+=r;im[a]+=q
                    val next=wr*wr0-wi*wi0;wi=wr*wi0+wi*wr0;wr=next
                }
            };len*=2
        }
    }

    fun fft(bytes:ByteArray,length:Int=bytes.size,unsigned:Boolean=false):List<Float>{
        return fft(bytes,length,if(unsigned) IqFormat.CU8 else IqFormat.CS8)
    }
    fun fft(bytes:ByteArray,length:Int,format:IqFormat):List<Float>{
        val size=1024
        if(length<size*format.bytesPerPair)return emptyList()
        val data=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val re=DoubleArray(size);val im=DoubleArray(size)
        for(i in 0 until size){
            val w=0.5-0.5*cos(2*PI*i/(size-1))
            re[i]=data.iqComponent(format)*w
            im[i]=data.iqComponent(format)*w
        }
        transform(re,im)
        return (0 until 256).map{bin->(0..3).maxOf{k->val i=(bin*4+k+size/2)%size;(20*log10(max(hypot(re[i],im[i])/(size/2),1e-5))).toFloat()}.coerceIn(-100f,6f)}
    }
}
