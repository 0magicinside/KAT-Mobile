package app.katmobile

import com.google.gson.Gson

data class NativeProtocol(val name:String="",val rf:String="",val coding:String="",val format:String="")
private data class NativeRecognition(val name:String="",val bits:Int=0,val integrity:String="",val decode:com.google.gson.JsonObject?=null)

/** KAT's receive core over JNI: the protocols that read a burst, their integrity, and the first one's decode (what its encoder sends from). */
object NativeDecoder {
    private val gson=Gson()
    val protocols:List<NativeProtocol>
    val loadProblem:String
    val available get()=protocols.isNotEmpty()
    init {
        var problem=""
        protocols=try{
            System.loadLibrary("kat_rx")
            gson.fromJson(nativeCatalog(),Array<NativeProtocol>::class.java).toList().also{require(it.size>=100);nativeReset()}
        }catch(e:ExceptionInInitializerError){problem=e.message.orEmpty();emptyList()}
        catch(e:UnsatisfiedLinkError){problem=e.message.orEmpty();emptyList()}
        catch(e:Exception){problem=e.message.orEmpty();emptyList()}
        loadProblem=problem
    }
    fun identify(pulses:List<Pulse>,frequency:Long,modulation:String,receiverPath:Boolean=false):Recognition? {
        if(!available||pulses.isEmpty()||pulses.size>32768)return null
        val input=IntArray(pulses.size){i->val p=pulses[i];if(p.level)p.duration_us else -p.duration_us}
        return runCatching{
            val found=gson.fromJson(nativeDecode(input,frequency,modulation=="FM",receiverPath),Array<NativeRecognition>::class.java)
                .filter{it.name.isNotBlank()&&it.bits in 1..4096}
            if(found.isEmpty())null else Recognition(found.joinToString(" + "){it.name},found.first().bits,
                "KAT RX · "+found.joinToString("; "){"${it.name}: ${it.bits} bit · ${it.integrity}"},found.first().decode?.toString().orEmpty())
        }.getOrNull()
    }
    fun reset(){if(available)nativeReset()}
    /** Point the core at the app's key folder and load the user's recovered keys from it (KeeLoq,
     * HiTag2, FAAC SLH and JLR), as desktop KAT loads them at startup. Returns a one-line status. */
    fun setConfigDir(path:String):String=
        if(!available)"" else runCatching{nativeSetConfigDir(path)}.getOrDefault("")
    @JvmStatic private external fun nativeSetConfigDir(path:String):String
    /**
     * PSA's key search on a capture's [decode] (JSON), as desktop KAT's `autobf`: {"result":
     * "recovered" with the key's "decode", "not_found", "dropped" or "not_needed", "label": the
     * search}. Every core for seconds: only on [KeySearch]'s thread, never the receiver's.
     */
    fun keySearch(decode:String):String=
        if(!available)"""{"result":"error"}""" else runCatching{nativeKeySearch(decode)}.getOrDefault("""{"result":"error"}""")
    @JvmStatic private external fun nativeKeySearch(decode:String):String
    @JvmStatic private external fun nativeCatalog():String
    @JvmStatic private external fun nativeDecode(pulses:IntArray,frequency:Long,fm:Boolean,receiverPath:Boolean):String
    @JvmStatic private external fun nativeReset()
}
