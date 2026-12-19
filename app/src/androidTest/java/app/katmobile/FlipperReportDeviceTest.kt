package app.katmobile

import android.content.Context
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** Auto-export's file on the device: Download/KAT-Flipper through MediaStore, as with no folder chosen. */
class FlipperReportDeviceTest {
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext

    /** The Pocket Remote's LED test frame (Princeton 0x731503): 24 bits and a 9.3 ms gap, 50 intervals. */
    private fun lamp(code:Int)=buildList{
        for(bit in 23 downTo 0){
            val set=(code shr bit) and 1!=0
            add(Pulse(true,if(set)900 else 300));add(Pulse(false,if(set)300 else 900))
        }
        add(Pulse(true,300));add(Pulse(false,9300))
    }

    /** Arm a test export, hand it the capture, wait for the write; the file's name and text. */
    private fun export(c:Capture):Pair<String,String> {
        val before=FlipperReports.lastFile.value
        FlipperReports.armed.value=true
        FlipperReports.accept(c)
        val until=System.currentTimeMillis()+10_000
        while(FlipperReports.lastFile.value==before && System.currentTimeMillis()<until) Thread.sleep(50)
        val uri:Uri=FlipperReports.lastFile.value.takeIf{it!=before} ?: error("no file: "+FlipperReports.status.value)
        try {
            assertTrue(FlipperReports.status.value,FlipperReports.status.value.startsWith("Test passed · "))
            assertFalse("a test export arms one write",FlipperReports.armed.value)
            val name=FlipperReports.status.value.removePrefix("Test passed · ")
            return name to ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use{it.readText()}
        } finally { ctx.contentResolver.delete(uri,null,null) }
    }

    @Test fun knownReceptionsAreSavedAsReportsAndTheLedFrameAsSub() {
        val prefs=ctx.getSharedPreferences("flipper_reports",Context.MODE_PRIVATE)
        val saved=prefs.all.toMap()
        try {
            prefs.edit().clear().commit()
            FlipperReports.init(ctx)
            FlipperReports.prefix="KAT test";FlipperReports.timestamp=false
            assertFalse(FlipperReports.enabled)

            // A known protocol over Bluetooth: a JSON report.
            val (json,report)=export(Capture(protocol="Kia V3",source="Pocket BLE live",frequency=433_920_000,modulation="FM",
                pulses=List(64){Pulse(it%2==0,400)}))
            assertTrue(json,Regex("KAT test-Bluetooth-[0-9a-f]{8}\\.json").matches(json))
            assertTrue(report,report.contains("\"protocol\":\"Kia V3\"") && report.contains("\"transport\":\"Bluetooth\"") && report.contains("\"pulseCount\":64"))

            // The LED frame received over USB, inside a burst with noise around it: the frame as a RAW .sub.
            val frame=lamp(0x731503)
            val (sub,text)=export(Capture(protocol="Princeton",source=RadioKind.FLIPPER.label,pulses=listOf(Pulse(false,32))+frame+frame+Pulse(true,24)))
            assertTrue(sub,Regex("KAT test-USB-[0-9a-f]{8}\\.sub").matches(sub))
            assertTrue(text,text.contains("Frequency: 433920000") && text.contains("RAW_Data:"))
            assertEquals(frame.size,text.lines().filter{it.startsWith("RAW_Data:")}.sumOf{it.removePrefix("RAW_Data:").trim().split(Regex("\\s+")).size})

            // Unknown signals and other radios are not exported.
            val last=FlipperReports.lastFile.value
            FlipperReports.armed.value=true
            FlipperReports.accept(Capture(protocol="Unknown",source=RadioKind.FLIPPER.label,pulses=frame))
            FlipperReports.accept(Capture(protocol="Princeton",source="HackRF",pulses=frame))
            Thread.sleep(500)
            assertEquals(last,FlipperReports.lastFile.value)
            assertTrue(FlipperReports.armed.value)
            FlipperReports.armed.value=false
        } finally {
            val editor=prefs.edit().clear()
            saved.forEach{(k,v)->when(v){is Boolean->editor.putBoolean(k,v);is String->editor.putString(k,v)}}
            editor.commit()
        }
    }
}
