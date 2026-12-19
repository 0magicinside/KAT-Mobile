package app.katmobile

import android.content.Context
import android.os.SystemClock
import java.io.BufferedWriter
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow

internal object LedRecording {
    data class Status(val start:Long=0, val elapsed:Long=0, val frames:Int=0,
                      val last:Capture?=null, val file:File?=null, val active:Boolean=false)
    val state=MutableStateFlow(Status())
    private var writer:BufferedWriter?=null

    @Synchronized fun start(context:Context){
        if(writer!=null)return
        runCatching {
            val file=File.createTempFile("LED-", ".csv",context.cacheDir)
            writer=file.bufferedWriter()
            writer!!.appendLine("frame,elapsed_ms,frequency_hz,pulse,level,duration_us")
            state.value=Status(start=SystemClock.elapsedRealtime(),file=file,active=true)
        }.onFailure{stop();Hub.notice.value="Could not start recording: "+it.message}
    }
    @Synchronized fun accept(c:Capture){
        val out=writer ?: return
        if(!c.protocol.startsWith("Princeton",ignoreCase=true)) return
        val pulses=c.edgePreview?.ledUs?.mapIndexed{i,t->Pulse(i%2==0,t)} ?: c.pulses
        if(pulses.isEmpty())return
        val s=state.value
        val elapsed=SystemClock.elapsedRealtime()-s.start
        runCatching{
            for((index,p) in pulses.withIndex()){
                val level=if(p.level)"HIGH" else "LOW"
                out.appendLine("${s.frames+1},$elapsed,${c.frequency},${index+1},$level,${p.duration_us}")
            }
            out.flush()
            state.value=s.copy(elapsed=elapsed,frames=s.frames+1,last=c.copy(pulses=pulses))
        }.onFailure{stop();Hub.notice.value="Recording interrupted: "+it.message}
    }
    fun readFrame(file:File,number:Int):Capture {
        require(number>0)
        val pulses=mutableListOf<Pulse>()
        var frequency=0L
        file.bufferedReader().use { reader ->
            reader.readLine()
            for(line in reader.lineSequence()){
                val frame=line.substringBefore(',').toInt()
                if(frame>number) break
                if(frame!=number) continue
                val row=line.split(',')
                require(row.size==6 && row[3].toInt()==pulses.size+1)
                val hz=row[2].toLong()
                require(hz>0 && (frequency==0L || frequency==hz))
                frequency=hz
                require(row[4]=="HIGH" || row[4]=="LOW")
                pulses.add(Pulse(row[4]=="HIGH",row[5].toInt().also{require(it>0)}))
            }
        }
        require(pulses.isNotEmpty()){"Capture missing from recording"}
        return Capture(frequency=frequency,modulation="AM",protocol="Princeton",pulses=pulses)
    }

    @Synchronized fun stop(){
        val out=writer ?: return
        writer=null
        runCatching{out.close()}.onFailure{Hub.notice.value="Recording could not be finalized: "+it.message}
        val s=state.value
        state.value=s.copy(active=false,elapsed=SystemClock.elapsedRealtime()-s.start)
    }
}
