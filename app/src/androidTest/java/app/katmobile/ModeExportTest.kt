package app.katmobile

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ModeExportTest {
    private val ctx=InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun legacyUpgradeAndGroupedReport(){
        val name="mode-test-"+System.nanoTime()+".db"
        try {
            ctx.openOrCreateDatabase(name,0,null).use {
                it.execSQL("CREATE TABLE records(collection TEXT,id TEXT,protocol TEXT,heard INTEGER,freq INTEGER,payload BLOB,deleted INTEGER DEFAULT 0,hits INTEGER NOT NULL DEFAULT 1,PRIMARY KEY(collection,id))")
                it.execSQL("CREATE TABLE receipts(parent TEXT NOT NULL,seq INTEGER PRIMARY KEY,heard INTEGER NOT NULL,body BLOB NOT NULL)")
                it.execSQL("INSERT INTO records(collection,id,protocol,heard,freq) VALUES ('archive','legacy','Unknown',1,433920000)")
                it.version=3
            }
            SignalLibrary(ctx,name).use { db ->
                assertEquals("legacy",db.rows("archive","",null,false,1).single().id)
                repeat(37){ i ->
                    val c=Capture(rxMode=when(i%3){0->"AUTO";1->"AM";else->null},
                        modulation=if(i%3==0)"FM" else "AM",metadata="private",time=1700000000000L+i)
                    db.record(c,c)
                    assertEquals(c.rxMode,db.receptionPage(c.id,Long.MAX_VALUE).single().second.rxMode)
                }
                val g=db.rows("live","",null,true,100).single()
                assertEquals(37,g.count)
                assertTrue(g.paths.contains(pathLabel("AUTO","FM")))
                val rows=db.rows("live","","Unknown",false,100)
                val pdf=File(ctx.cacheDir,"mode-test-group.pdf")
                val stats=pdf.outputStream().use { writeGroupPdf("Unknown",rows,it,{id->db.get(id)},GroupSelection.All) }
                assertEquals(37,stats.entries)
                val (pages,bmp)=renderReport(pdf,1)
                bmp.recycle()
                assertEquals(2,pages)
                if(InstrumentationRegistry.getArguments().getString("parallelHardware")!="yes") pdf.delete()
            }
        } finally { ctx.deleteDatabase(name) }
    }

    @Test fun iqReportUsesRecordingMetadata(){
        val raw=File.createTempFile("mode-test-", ".cs8",ctx.cacheDir)
        val meta=File(raw.path+".json")
        val pdf=File(ctx.cacheDir,"mode-test-iq.pdf")
        try {
            raw.writeBytes(ByteArray(524288){(it%100).toByte()})
            assertNull(raw.iqMetadata().recordedMode())
            meta.writeText("""{"modulation":"AUTO"}""")
            assertEquals("AUTO",raw.iqMetadata().recordedMode())
            runBlocking(Dispatchers.IO) {
                makeReport(ctx,raw,IqPreview(raw,IqFormat.CS8,250000),IqSpec(250000,433920000,433920000),
                    0L,1,IntArray(256){0xff006655.toInt()},emptyList(),"",emptyList(),pdf)
            }
            val (pages,bmp)=renderReport(pdf,0)
            bmp.recycle()
            assertTrue(pages>=1)
            if(InstrumentationRegistry.getArguments().getString("parallelHardware")!="yes") pdf.delete()
        } finally { raw.delete();meta.delete() }
    }
}
