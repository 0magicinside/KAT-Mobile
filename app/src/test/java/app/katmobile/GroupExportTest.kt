package app.katmobile

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.time.*
import java.util.zip.*

class GroupExportTest {
    @Test fun perFrequencyGainsOnlyApplyToHop(){
        val radio=RadioSettings(lna=32,vga=22,amp=false,frequency=433000000,hopping=true,
            hopGains=listOf(HopGain(433000000,RxGain(16,14,true))))
        val base=HackRfGainSnapshot(32,22,false)
        assertEquals(HackRfGainSnapshot(16,14,true),radio.captureGain("HackRF"))
        assertEquals(base,radio.copy(frequency=101300000).captureGain("HackRF"))
        assertEquals(base,radio.copy(hopping=false).captureGain("HackRF"))
        for(lane in "ABC")assertEquals(base,radio.captureGain("HackRF · channel $lane"))
        assertNull(radio.captureGain("IQ file"))
    }

    @Test fun mixedModesStayDistinctThroughStorageAndZip(){
        val a=Capture(rxMode="AUTO",modulation="AM",repeats=5)
        val entries=listOf(a,a.copy(rxMode="AM"),a.copy(modulation="FM"),a.copy(rxMode=null))
        assertTrue(a.sameReceptionAs(a.copy(),a.identity))
        for(c in entries.drop(1)) assertFalse(a.sameReceptionAs(c,a.identity))
        val saved=entries.map { StateFormat.gson.fromJson(StateFormat.gson.toJson(it),Capture::class.java) }
        assertEquals(entries.map{it.rxMode},saved.map{it.rxMode})
        assertNull("invalid".savedMode())
        val rows=saved.mapIndexed{i,c->LibraryRow(i.toString(),c.protocol,c.time,c.frequency,1,5)}
        val out=ByteArrayOutputStream()
        writeSignalGroup("Unknown",rows,out,{saved[it.toInt()]})
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            fun next()=run { zip.nextEntry; JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject }
            val list=next().getAsJsonArray("captures")
            for((i,c) in saved.withIndex()){
                val item=list[i].asJsonObject
                assertEquals(c.rxMode,item.get("rxMode")?.asString)
                assertEquals(c.modulation,item["modulation"].asString)
            }
            val m=next()
            assertEquals("kat-signal-group-v1",m["format"].asString)
            assertEquals(20,m["receptions"].asInt)
            assertEquals(2,m.getAsJsonObject("entriesByRxMode")["AUTO"].asInt)
            assertEquals(1,m.getAsJsonObject("entriesByRxMode")["unspecified"].asInt)
            assertEquals(3,m.getAsJsonObject("entriesByModulation")["AM"].asInt)
        }
    }

    @Test fun streamsBeyondRecentLimits(){
        val rows=(1..2001).map{LibraryRow(it.toString(),"Unknown",10000L+it,433920000L,1,2)}
        val sample=Capture(time=1234L,protocol="Unknown",repeats=2,serial="private",metadata="private",
            decode="private",location=CaptureLocation(1.0,2.0),pulses=List(110){Pulse(it%2==0,500)})
        val output=ByteArrayOutputStream()
        val result=writeSignalGroup("Unknown",rows,output,{sample})
        assertEquals(ExportStats(2001,4002,0),result)
        ZipInputStream(output.toByteArray().inputStream()).use{zip->
            assertEquals("captures.json",zip.nextEntry.name)
            val text=zip.readBytes().decodeToString()
            assertFalse(text.contains("private"))
            assertFalse(text.contains("location"))
            val list=JsonParser.parseString(text).asJsonObject.getAsJsonArray("captures")
            assertEquals(2001,list.size())
            assertEquals(110,list[2000].asJsonObject.getAsJsonArray("pulses").size())
            assertEquals("manifest.json",zip.nextEntry.name)
            assertEquals(4002,JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject["receptions"].asInt)
        }
    }
    @Test fun noPulsesAndMissingRows(){
        val row=LibraryRow("a","Known",0,315000000,1,1)
        assertEquals(1,writeSignalGroup("Known",listOf(row),ByteArrayOutputStream(),{Capture(protocol="Known")}).empty)
        assertThrows(IllegalStateException::class.java){
            writeSignalGroup("Known",listOf(row),ByteArrayOutputStream(),{null})
        }
    }
    @Test fun gainIsBoundToTheWaveformAndMissingIsDistinctFromOff(){
        val radio=RadioSettings(lna=24,vga=32,amp=true)
        assertNull(radio.captureGain("IQ file"))
        assertNull(radio.captureGain("RTL-SDR"))
        val gson=StateFormat.gson
        val old=gson.fromJson("{}",Capture::class.java)
        assertNull(old.rxGain)
        val entries=listOf(old,Capture(rxGain=radio.captureGain("HackRF")),
            Capture(rxGain=radio.copy(lna=0,vga=0,amp=false).captureGain("HackRF")))
        val rows=entries.indices.map{LibraryRow(it.toString(),"Unknown",0,433920000,1,1)}
        val output=ByteArrayOutputStream()
        val stats=writeSignalGroup("Unknown",rows,output,{id->
            gson.fromJson(gson.toJson(entries[id.toInt()]),Capture::class.java)
        })
        assertEquals(2,stats.withGain)
        ZipInputStream(output.toByteArray().inputStream()).use{zip->
            zip.nextEntry
            val data=JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject["captures"].asJsonArray
            assertFalse(data[0].asJsonObject.has("rxGain"))
            val gain=data[1].asJsonObject["rxGain"].asJsonObject
            assertEquals(24,gain["lnaDb"].asInt)
            assertEquals(32,gain["vgaDb"].asInt)
            assertTrue(gain["amp"].asBoolean)
            val zero=data[2].asJsonObject["rxGain"].asJsonObject
            assertEquals(0,zero["lnaDb"].asInt)
            assertEquals(0,zero["vgaDb"].asInt)
            assertFalse(zero["amp"].asBoolean)
            zip.nextEntry
            val manifest=JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject
            assertEquals(1,manifest["withoutRxGain"].asInt)
            assertEquals(2,manifest["withRxGain"].asInt)
        }
    }
    /** kat-signal-group-v1: pulses as signed microseconds (as .sub RAW_Data), the heard frequency
     * beside the tuned one, the receiver, and a manifest that says what was selected. */
    @Test fun v1RecordsAndManifestSayWhatWasExported(){
        val row=LibraryRow("a","Known",0,433920000,1,1)
        val capture=Capture(protocol="Known",frequency=433_900_000L,offsetHz=20412.5,source="RTL-SDR",
            pulses=listOf(Pulse(true,412),Pulse(false,388)))
        val output=ByteArrayOutputStream()
        writeSignalGroup("Known",listOf(row),output,{capture},
            GroupSelection("dates",LocalDate.of(2026,12,1),LocalDate.of(2026,12,19),ZoneId.of("Europe/Warsaw")))
        ZipInputStream(output.toByteArray().inputStream()).use{zip->
            zip.nextEntry
            val record=JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject["captures"].asJsonArray[0].asJsonObject
            assertEquals(listOf(412L,-388L),record["pulses"].asJsonArray.map{it.asLong})
            assertEquals(433_920_000L,record["frequency"].asLong) // heard: tuned + offset, to the kHz
            assertEquals(433_900_000L,record["tunedFrequency"].asLong)
            assertEquals("RTL-SDR",record["source"].asString)
            zip.nextEntry
            val manifest=JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject
            val selection=manifest["selection"].asJsonObject
            assertEquals("dates",selection["mode"].asString)
            assertEquals("2026-12-01",selection["from"].asString)
            assertEquals("2026-12-19",selection["through"].asString)
            assertEquals("Europe/Warsaw",selection["timeZone"].asString)
            assertTrue(manifest["app"].asString.startsWith("KAT Mobile "))
            assertNotNull(Instant.parse(manifest["exported"].asString))
        }
        // Without a selection, the manifest says "all" and no dates.
        val all=ByteArrayOutputStream()
        writeSignalGroup("Known",listOf(row),all,{capture})
        ZipInputStream(all.toByteArray().inputStream()).use{zip->
            zip.nextEntry; zip.nextEntry
            val selection=JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject["selection"].asJsonObject
            assertEquals("all",selection["mode"].asString)
            assertFalse(selection.has("from"))
        }
    }
    @Test fun usesLocalDay(){
        val t=Instant.parse("2025-12-31T23:30:00Z").toEpochMilli()
        assertEquals(LocalDate.of(2026,1,1),groupDay(t,ZoneOffset.ofHours(1)))
        assertEquals(LocalDate.of(2025,12,31),groupDay(t,ZoneOffset.UTC))
    }
}
