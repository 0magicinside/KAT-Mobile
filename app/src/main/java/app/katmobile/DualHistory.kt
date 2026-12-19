package app.katmobile

import kotlinx.coroutines.flow.MutableStateFlow

internal data class DualPoint(val timeMs:Long,val am:Int,val fm:Int,val amFloor:Int?,val fmFloor:Int?,val radioMs:Long?=null) {
    val rise:Int get()=maxOf(amFloor?.let { am-it } ?: 0,fmFloor?.let { fm-it } ?: 0)
}
internal data class DualFrame(val endMs:Long,val durations:List<Int>) {
    val startMs:Double get()=endMs-durations.sum()/1000.0
}
internal data class DualWindow(val points:List<DualPoint>,val marker:Int,val frame:DualFrame?=null)
internal data class DualTrace(val live:List<DualPoint> = emptyList(),val last:DualWindow?=null,val named:DualWindow?=null)

/** The two maxima in a point belong to the same Remote polling interval. */
internal class DualHistory {
    val trace=MutableStateFlow(DualTrace())
    private var post=0
    private var armed=true
    private var quiet=0

    fun clear() {
        post=0
        armed=true
        quiet=0
        trace.value=DualTrace()
    }

    fun append(time:Long,am:Int,fm:Int,radioMs:Long?=null) {
        val previous=trace.value
        val background=previous.live.takeLast(16)
        fun median(values:List<Int>)=if(values.size>=6) values.sorted()[values.size/2] else null
        val point=DualPoint(time,am,fm,median(background.map { it.am }),median(background.map { it.fm }),radioMs)
        val live=(previous.live+point).takeLast(64)
        var event=previous.last
        if(armed && point.rise>=10) {
            val points=live.takeLast(17)
            event=DualWindow(points,points.lastIndex)
            post=8
            armed=false
            quiet=0
        } else if(post>0 && event!=null) {
            val points=event.points+point
            val marker=if(point.rise>points[event.marker].rise) points.lastIndex else event.marker
            event=DualWindow(points,marker)
            post--
        } else if(!armed) {
            quiet=if(point.rise<=4) quiet+1 else 0
            if(quiet>=3) armed=true
        }
        val named=previous.named?.let { if(it.points.size-it.marker<=8) it.copy(points=it.points+point) else it }
        trace.value=DualTrace(live,event,named)
    }

    fun attach(frame:DualFrame) {
        val state=trace.value
        val i=state.live.indexOfFirst { it.radioMs!=null && it.radioMs>=frame.endMs }
        if(i<0 || (i==0 && state.live.size==64)) return
        val start=(i-16).coerceAtLeast(0)
        val window=DualWindow(state.live.subList(start,state.live.size).take(i-start+9),i-start,frame)
        trace.value=state.copy(named=window)
    }
}
