package app.katmobile

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow

/** Waveforms stay on disk. Search reads indexed headers only. */
internal data class LibraryRow(val id:String,val protocol:String,val heard:Long,val frequency:Long,val count:Int,val hits:Long,val paths:String="")

internal class SignalLibrary(context:Context,name:String="signals.db"):SQLiteOpenHelper(context,name,null,4){
    val revision=MutableStateFlow(0L)
    private val vault=Vault(context)
    private var closed=false
    init { setWriteAheadLoggingEnabled(true) }
    /** For good: SQLiteOpenHelper opens itself again at the next query, and one still on its way when the
     * vault closed the library made a new, empty signals.db beside the sealed one, which then did not open. */
    @Synchronized override fun close(){closed=true;super.close()}
    @Synchronized override fun getReadableDatabase():SQLiteDatabase{check(!closed){"The signal library is closed"};return super.getReadableDatabase()}
    @Synchronized override fun getWritableDatabase():SQLiteDatabase{check(!closed){"The signal library is closed"};return super.getWritableDatabase()}
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE records(collection TEXT,id TEXT,protocol TEXT,heard INTEGER,freq INTEGER,rx_path TEXT,payload BLOB,deleted INTEGER DEFAULT 0,hits INTEGER NOT NULL DEFAULT 1,PRIMARY KEY(collection,id))")
        db.execSQL("CREATE INDEX signal_order ON records(collection,deleted,heard DESC)")
        db.execSQL("CREATE INDEX signal_protocol ON records(collection,protocol,heard DESC)")
        createReceptionTables(db)
        db.execSQL("CREATE TABLE migrations(name TEXT PRIMARY KEY)")
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
        if(old<4)db.execSQL("ALTER TABLE records ADD COLUMN rx_path TEXT")
        if(old<3)createReceptionTables(db)
        if(old<2){
            db.execSQL("ALTER TABLE records ADD COLUMN hits INTEGER NOT NULL DEFAULT 1")
            db.rawQuery("SELECT id,collection FROM records WHERE collection='live'",null).use{rows->
                while(rows.moveToNext()){
                    val id=rows.getString(0);val collection=rows.getString(1)
                    val capture=readCapture(db,id,collection,visibleOnly=false)?:continue
                    if(capture.repeats>1)db.execSQL("UPDATE records SET hits=? WHERE id=? AND collection=?",arrayOf(capture.repeats,id,collection))
                }
            }
        }
    }
    private fun createReceptionTables(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE receipts(parent TEXT NOT NULL,seq INTEGER PRIMARY KEY,heard INTEGER NOT NULL,body BLOB NOT NULL)")
        db.execSQL("CREATE INDEX receipt_parent ON receipts(parent,seq DESC)")
        db.execSQL("CREATE TRIGGER forget_receipts AFTER DELETE ON records WHEN OLD.collection='live' BEGIN DELETE FROM receipts WHERE parent=OLD.id; END")
    }
    fun record(entry:Capture,received:Capture)=transaction{db->
        // UPDATE preserves the history when the grouped entry changes.
        val fields=values("live",entry,received.time)
        if(db.update("records",fields,"collection='live' AND id=?",arrayOf(entry.id))==0)
            db.insertOrThrow("records",null,fields)
        val lampPulses=when {
            received.protocol.startsWith("Princeton",true) && received.edgePreview==null -> received.pulses
            else -> received.pairedLampPreview().orEmpty()
        }
        val event=Reception(received.time,received.protocol,captureSource(received),received.heardFrequency,
            received.modulation,received.recentPeakDbm ?: received.edgePreview?.peak ?: received.rfPeak?.peakDbm,
            received.edgePreview?.ledUs?.size ?: received.pulses.size,
            received.edgePreview?.ledUs?.sumOf{it.toLong()} ?: received.durationUs,lampPulses,received.rxMode)
        db.insertOrThrow("receipts",null,ContentValues().apply{
            put("parent",entry.id);put("heard",received.time);put("body",vault.seal(StateFormat.gson.toJson(event).toByteArray()))
        })
    }
    fun receipt(parent:String,seq:Long):Reception? =
        readableDatabase.rawQuery("SELECT body FROM receipts WHERE parent=? AND seq=?",arrayOf(parent,seq.toString())).use{rows->
            if(rows.moveToFirst())StateFormat.gson.fromJson(String(vault.open(rows.getBlob(0))),Reception::class.java) else null
        }
    /** Read a waveform only when its saved export is selected for comparison. */
    fun comparisonPulses(report:ReceptionReport):List<Pulse> {
        val source=if(report.transport=="USB") "Flipper USB" else "Flipper BT"
        return readableDatabase.rawQuery("SELECT body FROM receipts WHERE heard=?",arrayOf(report.time.toString())).use{rows->
            while(rows.moveToNext()){
                val event=StateFormat.gson.fromJson(String(vault.open(rows.getBlob(0))),Reception::class.java)
                if(event.source==source && event.protocol==report.protocol && event.pulseCount==report.pulseCount)
                    return@use event.pulses
            }
            emptyList()
        }
    }
    fun receptionPage(parent:String,before:Long):List<Pair<Long,Reception>> =
        readableDatabase.rawQuery("SELECT seq,body FROM receipts WHERE parent=? AND seq<? ORDER BY seq DESC LIMIT 11",
            arrayOf(parent,before.toString())).use{rows->buildList{
                while(rows.moveToNext())add(rows.getLong(0) to StateFormat.gson.fromJson(String(vault.open(rows.getBlob(1))),Reception::class.java))
            }}
    private fun values(collection:String,c:Capture,heard:Long)=ContentValues().apply{
        put("collection",collection);put("id",c.id);put("protocol",c.protocol);put("heard",heard);put("freq",c.heardFrequency)
        // Keep the index bounded. Never copy arbitrary strings from an imported session here.
        put("rx_path", if(c.modulation=="AM" || c.modulation=="FM") c.rxLabel else "Other")
        put("hits",c.repeats.coerceAtLeast(1));put("payload",vault.seal(StateFormat.gson.toJson(c).toByteArray()))
    }
    fun put(c:Capture,heard:Long=c.time,collection:String="live"){
        writableDatabase.insertWithOnConflict("records",null,values(collection,c,heard),SQLiteDatabase.CONFLICT_REPLACE).also{check(it!=-1L)}
        revision.value++
    }
    private fun transaction(action:(SQLiteDatabase)->Unit){
        val db=writableDatabase
        db.beginTransaction()
        try{action(db);db.setTransactionSuccessful()}finally{db.endTransaction()}
        revision.value++
    }
    fun migrate(captures:List<Capture>)=transaction{db->
        val done=db.rawQuery("SELECT name FROM migrations LIMIT 1",null).use{it.moveToFirst()}
        if(!done){
            captures.forEach{db.insertWithOnConflict("records",null,values("live",it,it.time),SQLiteDatabase.CONFLICT_IGNORE)}
            db.execSQL("INSERT INTO migrations VALUES ('session')")
        }
        val repaired=db.rawQuery("SELECT 1 FROM migrations WHERE name='paired-led-v1'",null).use{it.moveToFirst()}
        if(!repaired){
            val ids=db.rawQuery("SELECT id FROM records WHERE collection='live' AND protocol='Unknown'",null).use{cursor->
                buildList { while(cursor.moveToNext()) add(cursor.getString(0)) }
            }
            for(id in ids){
                val old=readCapture(db,id,"live",false) ?: continue
                val updated=old.identifyPrincetonPreview()
                if(updated===old) continue
                val fields=ContentValues().apply {
                    put("protocol",updated.protocol)
                    put("payload",vault.seal(StateFormat.gson.toJson(updated).toByteArray()))
                }
                db.update("records",fields,"collection='live' AND id=?",arrayOf(id))
            }
            db.execSQL("INSERT INTO migrations VALUES ('paired-led-v1')")
        }
    }
    /** [captures] as rows, each sealed: a Keystore call each, seconds for a full session. */
    fun sealed(captures:List<Capture>):List<ContentValues> =captures.map{values("live",it,it.time)}
    /** The live signals replaced by [rows] ([sealed]). */
    fun replace(rows:List<ContentValues>)=transaction{db->
        db.delete("records","collection='live'",null)
        rows.forEach{db.insertOrThrow("records",null,it)}
    }
    /** What [captures] read as now (a recovered key names them, a transmission moves their counter); the
     * library keeps its own pulses, counts and an import's metadata. */
    fun refresh(captures:List<Capture>)=transaction{db->
        for(c in captures){
            val kept=readCapture(db,c.id,"live",false)?:continue
            val now=kept.copy(protocol=c.protocol,recognition=c.recognition).withDecode(c.decode)
            db.update("records",ContentValues().apply{
                put("protocol",now.protocol);put("payload",vault.seal(StateFormat.gson.toJson(now).toByteArray()))
            },"collection='live' AND id=?",arrayOf(c.id))
        }
    }
    fun hasProtocol(name:String):Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM records WHERE collection='live' AND deleted=0 AND trim(protocol)=? COLLATE NOCASE LIMIT 1",arrayOf(name)).use{it.moveToFirst()}

    fun liveGroup(protocol:String):Map<String,Long> =
        readableDatabase.rawQuery("SELECT id,hits FROM records WHERE collection='live' AND deleted=0 AND protocol=?",arrayOf(protocol)).use{rows->
            buildMap { while(rows.moveToNext()) put(rows.getString(0),rows.getLong(1)) }
        }

    fun removeRepeat(id:String,seq:Long):Pair<Capture,Long> {
        lateinit var result:Pair<Capture,Long>
        transaction { db ->
            val current=requireNotNull(readCapture(db,id,"live",true))
            check(current.repeats>1)
            check(db.delete("receipts","parent=? AND seq=?",arrayOf(id,seq.toString()))==1)
            val heard=db.rawQuery("SELECT heard FROM receipts WHERE parent=? ORDER BY seq DESC LIMIT 1",arrayOf(id)).use {
                if(it.moveToFirst())it.getLong(0) else current.time
            }
            val updated=current.copy(repeats=current.repeats-1)
            check(db.update("records",values("live",updated,heard),"collection='live' AND id=? AND deleted=0",arrayOf(id))==1)
            result=updated to heard
        }
        return result
    }

    fun hide(ids:Set<String>?,undo:Boolean=false)=transaction{db->
        if(undo)db.execSQL("UPDATE records SET deleted=0 WHERE collection='live' AND deleted=1")
        else{
            db.delete("records","collection='live' AND deleted=1",null)
            if(ids==null)db.execSQL("UPDATE records SET deleted=1 WHERE collection='live'")
            else ids.forEach{db.execSQL("UPDATE records SET deleted=1 WHERE collection='live' AND id=?",arrayOf(it))}
        }
    }
    fun drop(collection:String){require(collection!="live");writableDatabase.delete("records","collection=?",arrayOf(collection))}
    fun get(id:String,collection:String="live"):Capture? {
        // Android CursorWindow can be smaller than a long RAW waveform. Read chunks
        // in one snapshot so a repeat arriving during export cannot mix two versions.
        val db=readableDatabase
        db.beginTransactionNonExclusive()
        try{
            val capture=readCapture(db,id,collection,true)
            db.setTransactionSuccessful()
            return capture
        }finally{db.endTransaction()}
    }
    private fun readCapture(db:SQLiteDatabase,id:String,collection:String,visibleOnly:Boolean):Capture?{
            val args=arrayOf(id,collection)
            val visibility=if(visibleOnly)" AND deleted=0" else ""
            val length=db.rawQuery("SELECT length(payload) FROM records WHERE id=? AND collection=?"+visibility,args).use{
                if(!it.moveToFirst())return null
                it.getInt(0)
            }
            val bytes=ByteArray(length)
            var offset=0
            while(offset<length){
                val part=db.rawQuery("SELECT substr(payload,?,524288) FROM records WHERE id=? AND collection=?",arrayOf((offset+1).toString(),id,collection)).use{it.moveToFirst();it.getBlob(0)}
                check(part.isNotEmpty());part.copyInto(bytes,offset);offset+=part.size
            }
            return StateFormat.gson.fromJson(String(vault.open(bytes)),Capture::class.java)
    }
    fun rows(collection:String,search:String,protocol:String?,group:Boolean,limit:Int,kind:String="All"):List<LibraryRow>{
        val filter=if(protocol==null)"instr(lower(protocol),lower(?))>0" else "protocol=?"
        val fields=if(group)"'',protocol,MAX(heard),freq,COUNT(*),SUM(hits),GROUP_CONCAT(DISTINCT COALESCE(rx_path,'Legacy'))" else "id,protocol,heard,freq,1,hits,rx_path"
        val classification=when(kind){
            "Known"->" AND lower(trim(protocol)) NOT IN ('','unknown')"
            "Unknown"->" AND lower(trim(protocol)) IN ('','unknown')"
            else->""
        }
        val grouping=if(group)" GROUP BY protocol" else ""
        val sql="SELECT $fields FROM records WHERE collection=? AND deleted=0 AND $filter$classification$grouping ORDER BY 3 DESC,2,1 LIMIT ?"
        return readableDatabase.rawQuery(sql,arrayOf(collection,protocol?:search,limit.toString())).use{cur->
            buildList{while(cur.moveToNext())add(LibraryRow(cur.getString(0),cur.getString(1),cur.getLong(2),cur.getLong(3),cur.getInt(4),cur.getLong(5),cur.getString(6).orEmpty().replace(",", " · ")))}
        }
    }
    fun timeline(collection:String,page:Int):List<LibraryRow> =
        readableDatabase.rawQuery("SELECT id,protocol,heard,freq,rx_path FROM records WHERE collection=? AND deleted=0 ORDER BY heard,rowid LIMIT 51 OFFSET ?",arrayOf(collection,(page*50).toString())).use{cur->
            buildList{while(cur.moveToNext())add(LibraryRow(cur.getString(0),cur.getString(1),cur.getLong(2),cur.getLong(3),1,1,cur.getString(4).orEmpty()))}
        }
}
