package app.katmobile

data class RfReading(val ms:Long,val dbm:Int)
data class RfPeak(val threshold:Int,val peakDbm:Int,val spanMs:Long,val samples:List<RfReading>,val clipped:Boolean)

/** One event per threshold crossing; two quiet readings re-arm the trigger. */
internal class RfPeakRecorder(private val threshold:Int) {
    private val samples=mutableListOf<RfReading>()
    private var started=0L
    private var peak=-128
    private var span=0L
    private var quiet=0
    private var known=false
    private var clipped=false

    fun read(now:Long,dbm:Int,recognized:Boolean):RfPeak? {
        if(samples.isEmpty()){
            if(dbm<threshold) return null
            started=now
        }
        span=now-started
        peak=maxOf(peak,dbm)
        known=known || recognized
        if(samples.size<256) samples.add(RfReading(span,dbm)) else clipped=true
        quiet=if(dbm<=threshold-5) quiet+1 else 0
        return if(quiet>=2) finish() else null
    }

    fun finish():RfPeak? {
        val record=if(samples.isNotEmpty() && !known) RfPeak(threshold,peak,span,samples.toList(),clipped) else null
        samples.clear()
        peak=-128
        quiet=0
        known=false
        clipped=false
        return record
    }
}
