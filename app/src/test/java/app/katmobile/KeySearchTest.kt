package app.katmobile

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** PSA's key search queue ([KeySearch]): one search per frame, its copies take the result, a bounded queue. */
class KeySearchTest {
    private val runs=AtomicInteger()
    private val found="""{"result":"recovered","label":"PSA BF2","decode":{"protocol":"PSA","serial":11433210,"button":48,"counter":7874,"crc_valid":true,"data":"571A42612A675F9B","bits":128,"encoder_capable":true,"extra":"7CCD"}}"""
    private fun pending(data:String,unchecked:Boolean=false)=
        """{"protocol":"${if(unchecked)"PSA [unchecked]" else "PSA"}","serial":null,"button":null,"counter":null,"crc_valid":false,"data":"$data","bits":128,"encoder_capable":false,"extra":"7CCD","key_search":true${if(unchecked)",\"unchecked\":true" else ""}}"""

    @Before fun fake(){KeySearch.clear();KeySearch.searcher={d->runs.incrementAndGet();Thread.sleep(50);if(d.contains("571A4261"))found else """{"result":"not_found","label":"PSA BF1/BF2"}"""}}
    @After fun real(){KeySearch.clear();KeySearch.searcher={NativeDecoder.keySearch(it)}}

    @Test fun aDecodeAsksForTheSearchOnlyWhenItSaysSo(){
        assertNull(KeySearch.need(""))
        assertNull(KeySearch.need("""{"protocol":"PSA","serial":11433210,"data":"1","bits":128}"""))
        assertEquals(KeySearch.Need(false,"571A42612A675F9B|7CCD"),KeySearch.need(pending("571A42612A675F9B")))
        assertTrue(KeySearch.need(pending("571A42612A675F9B",unchecked=true))!!.unchecked)
    }

    @Test fun aFrameIsSearchedOnceAndItsCopiesTakeTheResult(){
        val need=KeySearch.need(pending("571A42612A675F9B"))!!
        val done=CountDownLatch(3);val outcomes=java.util.Collections.synchronizedList(mutableListOf<KeySearch.Outcome>())
        repeat(3){assertTrue(KeySearch.submit(need,pending("571A42612A675F9B")){outcomes+=it;done.countDown()})}
        assertTrue(done.await(5,TimeUnit.SECONDS))
        assertEquals(1,runs.get())
        val recovered=outcomes.distinct().single() as KeySearch.Outcome.Recovered
        assertEquals("PSA BF2",recovered.label)
        assertEquals(recovered,KeySearch.known(need))
        // A copy that comes later takes the known result without a search.
        val later=CountDownLatch(1);KeySearch.submit(need,pending("571A42612A675F9B")){later.countDown()}
        assertTrue(later.await(5,TimeUnit.SECONDS));assertEquals(1,runs.get())
    }

    @Test fun aFoundKeyGivesTheCaptureItsFieldsAndAMissSaysSo(){
        val c=Capture(protocol="PSA",recognition="KAT RX · PSA: 128 bit · Key search pending",decode=pending("571A42612A675F9B"))
        val with=c.withKey(KeySearch.Outcome.Recovered(JsonParserFound(found),"PSA BF2"))
        assertEquals("AE74FA",with.serial.trimStart('0'));assertEquals("0x30",with.button);assertEquals("1EC2",with.counter)
        assertTrue(with.recognition.contains("key found (PSA BF2)"));assertNull(KeySearch.need(with.decode))
        val without=c.withoutKey(KeySearch.Outcome.NotFound("PSA BF1/BF2"))
        assertTrue(without.recognition.contains("no key found (PSA BF1/BF2)"));assertEquals("",without.serial)
    }

    @Test fun theQueueIsBounded(){
        KeySearch.searcher={runs.incrementAndGet();Thread.sleep(100);"""{"result":"not_found"}"""}
        val accepted=(0 until KeySearch.MAX_WAITING+5).count{i->
            val d=pending("%016X".format(i))
            KeySearch.submit(KeySearch.need(d)!!,d){}
        }
        assertEquals(KeySearch.MAX_WAITING,accepted)
        assertFalse(KeySearch.submit(KeySearch.need(pending("FFFF"))!!,pending("FFFF")){})
    }

    private fun JsonParserFound(json:String)=com.google.gson.JsonParser.parseString(json).asJsonObject["decode"].toString()
}
