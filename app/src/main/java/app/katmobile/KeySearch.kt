package app.katmobile

import com.google.gson.JsonParser
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * PSA's key search in the background, as desktop KAT's `autobf` runs it (`app/auto_bf.rs`). An
 * undecrypted PSA (TEA) frame gets ProtoPirate's BF1/BF2 search (2^24 TEA keys each, every core,
 * seconds on a phone), one search at a time, oldest first, on a thread of its own, never the
 * receiver's. A frame is searched once; its copies wait for that search and take its result.
 *
 * The capture waits outside the list until its search ends ([Hub.add]): with its key it joins the
 * list decoded (serial, button, counter; it can be sent); without, a listed PSA frame joins
 * undecrypted and a `PSA [unchecked]` frame of the adaptive AM path is dropped, since noise never
 * decrypts.
 */
object KeySearch {
    /** A decode that asks for the search ([Capture.decode]'s `key_search`); [frame]: its data and extra. */
    data class Need(val unchecked:Boolean,val frame:String)

    sealed interface Outcome {
        /** The key was found: the decode with its fields (plain PSA), and the search that found it. */
        data class Recovered(val decode:String,val label:String):Outcome
        /** No key fits ([label]: the search that ran). */
        data class NotFound(val label:String):Outcome
    }

    /** Frames queued or running at most; beyond, a new frame is not searched (a burst of noise). */
    const val MAX_WAITING=32

    private val worker=Executors.newSingleThreadExecutor{r->Thread(r,"kat-psa-key-search").apply{isDaemon=true;priority=Thread.MIN_PRIORITY}}
    private val results=object:LinkedHashMap<String,Outcome>(64,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Outcome>?)=size>512
    }
    private val waiting=LinkedHashMap<String,MutableList<(Outcome)->Unit>>()

    /** How many frames are queued or being searched. */
    val searching=MutableStateFlow(0)

    /** What [decode] (a capture's decode JSON) asks of the search; null when it asks for none. */
    fun need(decode:String):Need?{
        if(!decode.contains("key_search"))return null
        val d=runCatching{JsonParser.parseString(decode).asJsonObject}.getOrNull()?:return null
        if(d["key_search"]?.takeIf{it.isJsonPrimitive}?.asBoolean!=true)return null
        val frame=listOf("data","extra").joinToString("|"){d[it]?.takeIf{v->v.isJsonPrimitive}?.asString.orEmpty()}
        return Need(d["unchecked"]?.takeIf{it.isJsonPrimitive}?.asBoolean==true,frame)
    }

    /** The result of [need]'s frame if it was searched. */
    @Synchronized fun known(need:Need):Outcome?=results[need.frame]

    /** Whether [need]'s frame is queued or being searched. */
    @Synchronized fun waiting(need:Need):Boolean=need.frame in waiting

    /**
     * Search [decode]'s frame, or wait for the search of it that runs; [done] gets the result on
     * the search's thread. False when [MAX_WAITING] frames wait already: nothing is searched.
     */
    @Synchronized fun submit(need:Need,decode:String,done:(Outcome)->Unit):Boolean{
        results[need.frame]?.let{known->worker.execute{done(known)};return true}
        waiting[need.frame]?.let{it+=done;return true}
        if(waiting.size>=MAX_WAITING)return false
        waiting[need.frame]=mutableListOf(done)
        searching.value=waiting.size
        worker.execute{
            val outcome=search(decode)
            val callbacks=synchronized(this){
                results[need.frame]=outcome
                waiting.remove(need.frame).orEmpty().also{searching.value=waiting.size}
            }
            callbacks.forEach{runCatching{it(outcome)}}
        }
        return true
    }

    /** The search itself: KAT's core ([NativeDecoder.keySearch]); tests put their own here. */
    internal var searcher:(String)->String={NativeDecoder.keySearch(it)}

    /** Forget every result and wait for the searches that run (tests). */
    internal fun clear(){worker.submit{}.get();synchronized(this){results.clear()}}

    private fun search(decode:String):Outcome{
        val r=runCatching{JsonParser.parseString(searcher(decode)).asJsonObject}.getOrNull()
        val label=r?.get("label")?.takeIf{it.isJsonPrimitive}?.asString.orEmpty()
        val found=r?.get("decode")?.takeIf{it.isJsonObject}
        return if(r?.get("result")?.asString=="recovered"&&found!=null)Outcome.Recovered(found.toString(),label)else Outcome.NotFound(label)
    }
}

/** The capture once PSA's key search found its key: the key's decode, and the search in its evidence. */
fun Capture.withKey(found:KeySearch.Outcome.Recovered):Capture=withDecode(found.decode).copy(protocol="PSA",
    recognition=recognition.replace("Key search pending","key found (${found.label})"))

/** The capture once PSA's key search found no key: listed undecrypted, the search in its evidence. */
fun Capture.withoutKey(missed:KeySearch.Outcome.NotFound):Capture=copy(
    recognition=recognition.replace("Key search pending","no key found"+missed.label.takeIf{it.isNotBlank()}?.let{" ($it)"}.orEmpty()))
