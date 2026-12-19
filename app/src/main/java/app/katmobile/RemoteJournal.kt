package app.katmobile

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal data class RemotePress(val ledger:String,val seq:Long,val seconds:Long,val hz:Long,val trace:String="",val wave:String="")

internal data class AwayReview(val ledger:String,val baseline:Long,val latest:Long,val received:Long,val session:Long,val history:Long)

internal class RemoteJournal(context:Context): SQLiteOpenHelper(context,"remote-rx.db",null,5) {
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE press(site TEXT, ledger TEXT, seq INTEGER, seconds INTEGER, hz INTEGER, trace TEXT NOT NULL DEFAULT '', wave TEXT NOT NULL DEFAULT '', hidden INTEGER NOT NULL DEFAULT 0, delivery TEXT NOT NULL DEFAULT 'unknown', PRIMARY KEY(site,ledger,seq))")
        createReview(db)
        db.execSQL("CREATE TABLE progress(site TEXT, ledger TEXT, synced INTEGER, PRIMARY KEY(site,ledger))")
    }
    override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int) {
        if(old<5) {
            db.execSQL("ALTER TABLE press ADD COLUMN delivery TEXT NOT NULL DEFAULT 'unknown'")
            createReview(db)
        }
        if(old<4) db.execSQL("ALTER TABLE press ADD COLUMN wave TEXT NOT NULL DEFAULT ''")
        if(old<3) db.execSQL("ALTER TABLE press ADD COLUMN trace TEXT NOT NULL DEFAULT ''")
        if(old<2) db.execSQL("ALTER TABLE press ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
    }
    private fun createReview(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE away(site TEXT PRIMARY KEY, ledger TEXT NOT NULL, baseline INTEGER NOT NULL, latest INTEGER NOT NULL)")
    }

    fun observeTotal(site:String, ledger:String, count:Long) {
        val db=writableDatabase
        db.execSQL("INSERT OR IGNORE INTO away VALUES(?,?,?,?)", arrayOf(site,ledger,count,count))
        db.execSQL("UPDATE away SET latest=MAX(latest,?) WHERE site=? AND ledger=?", arrayOf(count,site,ledger))
    }

    fun markDeparture(site:String, ledger:String, seq:Long) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO away VALUES(?,?,?,?)", arrayOf(site,ledger,seq,seq))
    }

    fun review(site:String):AwayReview? = readableDatabase.rawQuery("""
        SELECT a.ledger,a.baseline,MAX(a.latest,COALESCE(MAX(p.seq),0)),COUNT(p.seq),
            COUNT(CASE WHEN p.delivery='session' THEN 1 END),
            COUNT(CASE WHEN p.delivery='history' THEN 1 END)
        FROM away a LEFT JOIN press p ON p.site=a.site AND p.ledger=a.ledger AND p.seq>a.baseline
        WHERE a.site=? GROUP BY a.site
    """,arrayOf(site)).use { r ->
        if(!r.moveToFirst()) null else AwayReview(r.getString(0),r.getLong(1),r.getLong(2),
            r.getLong(3),r.getLong(4),r.getLong(5))
    }

    fun remove(site:String,event:RemotePress?) {
        val where=if(event==null) "site=?" else "site=? AND ledger=? AND seq=?"
        val args=if(event==null) arrayOf(site) else arrayOf(site,event.ledger,event.seq.toString())
        writableDatabase.update("press",ContentValues().apply {put("hidden",1)},where,args)
    }
    fun restore(site:String) {
        writableDatabase.update("press",ContentValues().apply {put("hidden",0)},"site=?",arrayOf(site))
    }
    fun cursor(site:String,ledger:String):Long = readableDatabase.rawQuery(
        "SELECT synced FROM progress WHERE site=? AND ledger=?",arrayOf(site,ledger)
    ).use { if(it.moveToFirst()) it.getLong(0) else 0 }

    fun ingest(site:String,line:String,delivery:String="unknown"):Boolean {
        val p=line.split('|')
        if(p.firstOrNull()=="W") {
            if(p.size!=4 || !p[1].matches(Regex("[0-9a-f]{8}")) ||
                (p[2].toLongOrNull() ?: 0L) !in 1..0xffffffffL || decodeLedWave(p[3]).isEmpty()) return false
            return writableDatabase.update("press",ContentValues().apply {put("wave",p[3])},
                "site=? AND ledger=? AND seq=? AND wave=''",arrayOf(site,p[1],p[2]))>0
        }
        if(p.size !in 5..6 || p[0]!="E" || !p[1].matches(Regex("[0-9a-f]{8}"))) return false
        val seq=p[2].toLongOrNull()?.takeIf { it in 1..0xffffffffL } ?: return false
        val seconds=p[3].toLongOrNull()?.takeIf { it in 0..0xffffffffL } ?: return false
        val hz=p[4].toLongOrNull()?.takeIf { it in 281000000..962000000 } ?: return false
        val trace=p.getOrElse(5){""}
        if(trace.isNotEmpty() && !trace.matches(Regex("([0-7][0-9a-f]|80|ff){24}"))) return false
        val db=writableDatabase
        db.beginTransaction()
        try {
            val values=ContentValues().apply {
                put("delivery",delivery); put("site",site); put("ledger",p[1]); put("seq",seq); put("seconds",seconds); put("hz",hz);put("trace",trace)
            }
            val added=db.insertWithOnConflict("press",null,values,SQLiteDatabase.CONFLICT_IGNORE)!=-1L
            val enriched=!added && trace.isNotEmpty() && db.update("press",ContentValues().apply {put("trace",trace)},
                "site=? AND ledger=? AND seq=? AND trace=''",arrayOf(site,p[1],seq.toString()))>0
            val previous=cursor(site,p[1])
            if(seq==previous+1) {
                var last=previous
                db.rawQuery("SELECT seq FROM press WHERE site=? AND ledger=? AND seq>=? ORDER BY seq",arrayOf(site,p[1],seq.toString())).use {
                    while(it.moveToNext() && it.getLong(0)==last+1) last++
                }
                db.execSQL("INSERT OR REPLACE INTO progress VALUES(?,?,?)",arrayOf<Any>(site,p[1],last))
            }
            db.setTransactionSuccessful()
            return added || enriched
        } finally { db.endTransaction() }
    }

    fun recent(site:String,newest:Boolean=true,limit:Int=100):List<RemotePress> = readableDatabase.rawQuery(
        "SELECT ledger,seq,seconds,hz,trace,wave FROM press WHERE site=? AND hidden=0 ORDER BY seconds ${if(newest) "DESC" else "ASC"},seq ${if(newest) "DESC" else "ASC"} LIMIT ${limit.coerceAtLeast(1)}",arrayOf(site)
    ).use { rows -> buildList { while(rows.moveToNext()) add(RemotePress(rows.getString(0),rows.getLong(1),rows.getLong(2),rows.getLong(3),rows.getString(4),rows.getString(5))) } }
}

internal fun decodeLedWave(encoded:String):List<Pulse> {
    if(encoded.length!=150) return emptyList()
    val alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    return encoded.chunked(3).mapIndexed { i, digits ->
        val parts=digits.map { alphabet.indexOf(it) }
        if(parts.any { it<0 }) return emptyList()
        val us=(parts[0] shl 12)+(parts[1] shl 6)+parts[2]
        if(us !in 1..65535) return emptyList()
        Pulse(i%2==0,us)
    }
}
