package app.katmobile

import android.content.ContentValues
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** A new version is installed over the old one: the signals that earlier versions kept have to come along. */
@RunWith(AndroidJUnit4::class)
class LibraryUpgradeTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val name="upgrade-test.db"
    @Before fun start(){
        check(context.packageName.endsWith(".qa")){"Only in the separate QA app"}
        context.deleteDatabase(name)
    }
    @After fun clean(){context.deleteDatabase(name)}

    /** The library as it was written then: 1 had no count of receptions, 2 no history of them, 3 is KAT Mobile 1.61.0's. */
    private fun write(version:Int,captures:List<Capture>){
        val vault=Vault(context)
        fun sealed(value:Any)=vault.seal(StateFormat.gson.toJsonTree(value).asJsonObject.apply{remove("rxMode")}.toString().toByteArray())
        context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use{db->
            val hits=if(version>1)",hits INTEGER NOT NULL DEFAULT 1" else ""
            db.execSQL("CREATE TABLE records(collection TEXT,id TEXT,protocol TEXT,heard INTEGER,freq INTEGER,payload BLOB,deleted INTEGER DEFAULT 0$hits,PRIMARY KEY(collection,id))")
            db.execSQL("CREATE INDEX signal_order ON records(collection,deleted,heard DESC)")
            db.execSQL("CREATE INDEX signal_protocol ON records(collection,protocol,heard DESC)")
            if(version>2){
                db.execSQL("CREATE TABLE receipts(parent TEXT NOT NULL,seq INTEGER PRIMARY KEY,heard INTEGER NOT NULL,body BLOB NOT NULL)")
                db.execSQL("CREATE INDEX receipt_parent ON receipts(parent,seq DESC)")
                db.execSQL("CREATE TRIGGER forget_receipts AFTER DELETE ON records WHEN OLD.collection='live' BEGIN DELETE FROM receipts WHERE parent=OLD.id; END")
            }
            db.execSQL("CREATE TABLE migrations(name TEXT PRIMARY KEY)")
            captures.forEach{c->
                db.insertOrThrow("records",null,ContentValues().apply{
                    put("collection","live");put("id",c.id);put("protocol",c.protocol);put("heard",c.time);put("freq",c.heardFrequency)
                    if(version>1)put("hits",c.repeats)
                    put("payload",sealed(c))
                })
                if(version>2)db.insertOrThrow("receipts",null,ContentValues().apply{
                    put("parent",c.id);put("heard",c.time)
                    put("body",sealed(Reception(c.time,c.protocol,"HackRF",c.heardFrequency,"AM",null,c.pulses.size,c.durationUs,emptyList())))
                })
            }
            db.version=version
        }
    }

    @Test fun signalsOfEarlierVersionsComeAlong(){
        val first=Capture(id="one",time=1_000,protocol="Princeton",repeats=3,pulses=listOf(Pulse(true,390),Pulse(false,1170)))
        val second=Capture(id="two",time=2_000,protocol="Unknown",pulses=listOf(Pulse(true,230),Pulse(false,450)))
        for(version in 1..3){
            context.deleteDatabase(name)
            write(version,listOf(first,second))
            val library=SignalLibrary(context,name)
            try{
                val rows=library.rows("live","",null,false,10)
                assertEquals("version $version",listOf("two" to 1L,"one" to 3L),rows.map{it.id to it.hits})
                assertEquals("version $version",first.pulses,library.get("one")!!.pulses)
                assertEquals("version $version",second.pulses,library.get("two")!!.pulses)
                // Which path they came by was not kept then.
                assertTrue("version $version",rows.all{it.paths.isEmpty()})
                assertEquals("version $version",listOf("Legacy"),library.rows("live","Princeton",null,true,10).map{it.paths})
                val heard=library.receptionPage("one",Long.MAX_VALUE).size
                assertEquals("version $version",if(version>2)1 else 0,heard)
                // And the library goes on with them.
                val again=first.copy(time=3_000,repeats=4)
                library.record(again,again)
                assertEquals("version $version",listOf("one" to 4L,"two" to 1L),library.rows("live","",null,false,10).map{it.id to it.hits})
                assertEquals("version $version",heard+1,library.receptionPage("one",Long.MAX_VALUE).size)
            }finally{library.close()}
        }
    }
}
