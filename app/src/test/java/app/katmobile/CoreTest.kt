package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class CoreTest {
    @Test fun iqClipUsesWholePairsAndClampsBothEnds() {
        val data=ByteArray(80){it.toByte()}
        for(width in listOf(2,4,8)){
            val range=IqSampleRange(2,5).withContextMs(1000,80L/width,1)
            val output=java.io.ByteArrayOutputStream()
            copyIqRange(data.inputStream(),output,range,width){}
            assertArrayEquals(data.copyOfRange(width,6*width),output.toByteArray())
        }
        assertEquals(IqSampleRange(0,10),IqSampleRange(1,9).withContextMs(1000,10,250))
        assertTrue(runCatching{copyIqRange(data.inputStream(),java.io.ByteArrayOutputStream(),IqSampleRange(1,100),2){}}.isFailure)
    }

    @Test fun importSigmfPairsEntriesInEitherOrderAndKeepsOneCopy() {
        val dir=java.nio.file.Files.createTempDirectory("kat-sigmf-read").toFile()
        val data=byteArrayOf(-128,127,0,1)
        val meta=sigmfMetadata(java.io.File("test.cs8"),IqFormat.CS8,IqSpec(2000000,433670000,433920000),1700000000000,false)
        fun archive(stem:String):ByteArray {
            val out=java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(out).use { zip ->
                for ((name,bytes) in listOf("notes.txt" to byteArrayOf(0),"sub/bench_rx433920000Hz.sigmf-data" to data,stem+".sigmf-meta" to meta.toByteArray())) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name));zip.write(bytes);zip.closeEntry()
                }
            }
            return out.toByteArray()
        }
        try {
            val zip=archive("sub/bench_rx433920000Hz")
            val first=importSigmf(zip.inputStream(),dir,1048576){}
            assertArrayEquals(data,first.readBytes())
            assertEquals(433920000L,StateFormat.iqSpec(first.name,RadioSettings()).target)
            assertEquals(first,importSigmf(zip.inputStream(),dir,1048576){})
            val before=dir.list()!!.toSet()
            assertTrue(runCatching { importSigmf(archive("different").inputStream(),dir,1048576){} }.isFailure)
            assertEquals(before,dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun autoIqQuietIntervalRestartsOnStrongBlocks() {
        val timer=IqQuietTimer(100)
        assertFalse(timer.update(true,40))
        assertFalse(timer.update(false,60))
        assertFalse(timer.update(true,40))
        assertFalse(timer.update(false,99))
        assertTrue(timer.update(false,1))
        assertFalse(timer.update(true,40))
    }

    @Test fun sigmfExportPreservesSamplesAndUsesActualCenterFrequency() {
        val dir=java.nio.file.Files.createTempDirectory("kat-sigmf").toFile()
        try {
            val file=java.io.File(dir,"bench_433670000Hz_2000000sps_rx433920000Hz_1700000000000.cs8")
            val data=byteArrayOf(-128,127,0,1)
            file.writeBytes(data)
            val output=java.io.ByteArrayOutputStream()
            exportSigmf(file,output,RadioSettings())
            java.util.zip.ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                assertEquals(file.nameWithoutExtension+".sigmf-meta",zip.nextEntry.name)
                val meta=com.google.gson.JsonParser.parseString(zip.readBytes().toString(Charsets.UTF_8)).asJsonObject
                assertEquals("ci8",meta["global"].asJsonObject["core:datatype"].asString)
                assertEquals(433670000L,meta["captures"].asJsonArray[0].asJsonObject["core:frequency"].asLong)
                assertEquals(file.nameWithoutExtension+".sigmf-data",zip.nextEntry.name)
                assertArrayEquals(data,zip.readBytes())
                assertNull(zip.nextEntry)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun preRollWrapAndTriggerScale() {
        val history=IqHistory(8)
        history.append(byteArrayOf(0,1,2,3,4,5),6)
        history.append(byteArrayOf(6,7,8,9),4)
        val out=java.io.ByteArrayOutputStream()
        history.replay { data,n -> out.write(data,0,n) }
        assertArrayEquals(byteArrayOf(2,3,4,5,6,7,8,9),out.toByteArray())
        assertEquals(-6.0206,iqPeakDb(ByteArray(128){64},128,false),0.001)
        assertEquals(-120.0,iqPeakDb(ByteArray(128),128,false),0.001)
        history.clear()
        assertEquals(0,history.size)
    }

    @Test fun streamRecordingMatchesExportAcrossUsbReadBoundaries() {
        val bytes = ByteArray(70002) { (it % 256).toByte() }
        for (native in listOf(IqFormat.CS8, IqFormat.CU8)) {
            for (setting in RecordingFormat.entries) {
                val target = setting.resolve(native)
                val expected = java.io.ByteArrayOutputStream()
                bytes.inputStream().exportIq(native, target, expected)
                val output = java.io.ByteArrayOutputStream()
                val writer = UsbIqWriter(native, target)
                var offset = 0
                for (count in listOf(1, 0, 1, 65535, 4465)) {
                    val length = writer.outputBytes(count)
                    val before = output.size()
                    writer.write(bytes.copyOfRange(offset, offset + count), count, output)
                    assertEquals(length, (output.size() - before).toLong())
                    offset += count
                }
                assertArrayEquals(expected.toByteArray(), output.toByteArray())
            }
        }
    }

    @Test fun unsignedIqExportPreservesHalfStepCenterAndPairOrder() {
        val original = byteArrayOf(0, 127, 128.toByte(), 255.toByte())
        fun convert(target: IqFormat): ByteBuffer {
            val out = java.io.ByteArrayOutputStream()
            original.inputStream().exportIq(IqFormat.CU8, target, out)
            return ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        }
        val integers = convert(IqFormat.CS16)
        val floats = convert(IqFormat.CF32)
        for (expected in listOf(-32640, -128, 128, 32640)) {
            assertEquals(expected, integers.short.toInt())
            assertEquals(expected / 32768f, floats.float, 0f)
        }
    }

    @Test fun iqExportRejectsTruncatedFinalPair() {
        val failure = runCatching {
            ByteArray(32769).inputStream().exportIq(IqFormat.CS8, IqFormat.CF32, java.io.ByteArrayOutputStream())
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    @Test fun independentHopTimerRotatesWithNoIqAndDoesNotAddCallbackTimeToDwell()=kotlinx.coroutines.runBlocking{
        var now=0L
        val seen=mutableListOf<Pair<Long,Long>>()
        val schedule=HopSchedule(listOf(315000000L,433920000L,868350000L),1000,now)
        try{
            runHopTimer(schedule,clock={now},wait={now+=it}){hop->
                seen+=now to hop.frequency
                if(seen.size==4)throw kotlinx.coroutines.CancellationException("test complete")
                now+=150 // Simulated tune/decoder work must not add 150 ms to each dwell.
            }
        }catch(_:kotlinx.coroutines.CancellationException){}
        assertEquals(listOf(1000L,2000L,3000L,4000L),seen.map{it.first})
        assertEquals(listOf(433920000L,868350000L,315000000L,433920000L),seen.map{it.second})
    }

    @Test fun hoppingFollowsDwellAndWrapsWithoutSignalGate(){
        val hop=HopSchedule(listOf(315000000L,433920000L,868350000L),1000,500)
        assertEquals(315000000L,hop.frequency)
        assertFalse(hop.advance(1499));assertTrue(hop.advance(1500));assertEquals(433920000L,hop.frequency)
        assertFalse(hop.advance(1500));assertTrue(hop.advance(2500));assertEquals(868350000L,hop.frequency)
        assertTrue(hop.advance(3500));assertEquals(315000000L,hop.frequency);assertEquals(3L,hop.switches)
        // A delayed USB callback advances one actual tune, without fake missed hops.
        assertTrue(hop.advance(10000));assertEquals(433920000L,hop.frequency);assertEquals(4L,hop.switches)
    }

    @Test fun desktopOffsetTuningAndIqNamesAgree(){
        assertEquals(433_670_000,Wire.liveCenter(433_920_000,2_000_000))
        val spec=StateFormat.iqSpec("kat_433670000Hz_2000000sps_rx433920000Hz_1794365554491.cs8",RadioSettings(sampleRate=4_000_000))
        assertEquals(2_000_000,spec.rate);assertEquals(433_670_000,spec.center);assertEquals(433_920_000,spec.target);assertEquals(250000.0,spec.offsetHz,0.0)
        val old=StateFormat.iqSpec("kat_433920000Hz_2000000sps_old.cs8",RadioSettings());assertEquals(0.0,old.offsetHz,0.0)
    }
    @Test fun fobV2PreservesEveryPulseAndUsesDesktopSignalObject(){
        val pulses=(0 until 170).map{Pulse(it%2==1,200+it*3)}
        val c=Capture(time=1794365015752,frequency=868350000,modulation="FM",protocol="Synthetic test",pulses=pulses)
        val text=StateFormat.fob(c);val root=com.google.gson.JsonParser.parseString(text).asJsonObject
        assertEquals("kat-fob",root["format"].asString);assertEquals("2.0",root["version"].asString)
        assertEquals(170,root["capture"].asJsonObject["raw_pair_count"].asInt)
        val imported=StateFormat.importFob(text);assertEquals(c.time,imported.time);assertEquals(c.frequency,imported.frequency);assertEquals(c.protocol,imported.protocol);assertEquals("FM",imported.modulation);assertEquals(pulses,imported.pulses)
        java.io.File("build/interop-tests").mkdirs();java.io.File("build/interop-tests/export.fob").writeText(text)
        val sub=StateFormat.rawSub(c.copy(modulation="AM"));val restored=StateFormat.importRawSub(sub);assertEquals(pulses,restored.pulses)
    }
    @Test fun frequencyPacketUsesMhzAndRemainderWithout32BitOverflow(){
        val request=Wire.frequency(5_800_125_000);val b=ByteBuffer.wrap(request.data).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16,request.request);assertFalse(request.input);assertEquals(5800,b.int);assertEquals(125000,b.int)
    }
    @Test fun sampleRatePacketIncludesDivider(){val r=Wire.configuration(RadioSettings()).first{it.request==6};val b=ByteBuffer.wrap(r.data).order(ByteOrder.LITTLE_ENDIAN);assertEquals(2_000_000,b.int);assertEquals(1,b.int)}
    @Test fun gainsUseInboundAcknowledgmentAndIndex(){val plan=Wire.configuration(RadioSettings(lna=40,vga=62));assertTrue(plan.first{it.request==19}.input);assertEquals(40,plan.first{it.request==19}.index);assertEquals(62,plan.first{it.request==20}.index)}
    @Test fun configurationContainsNoTransmitOrFirmwareWrites(){val plan=Wire.configuration(RadioSettings());assertFalse(plan.any{it.request in listOf(10,11,21)||it.request==1&&it.value==2});assertEquals(0,plan.first{it.request==1}.value)}
    @Test fun invalidHardwareSettingsAreRejected(){listOf(RadioSettings(lna=9),RadioSettings(vga=63),RadioSettings(sampleRate=1),RadioSettings(frequency=0),RadioSettings(bandwidth=20_000_000),RadioSettings(hopDwellMs=1)).forEach{assertTrue(runCatching{it.validate()}.isFailure)}}
    @Test fun frequencyInputIsExactAndBounded(){assertEquals(433_920_000,RadioSettings.mhz("433.92"));assertEquals(6_000_000_000,RadioSettings.mhz("6000"));assertTrue(runCatching{RadioSettings.mhz("6000.1")}.isFailure)}
    @Test fun displayRetainsShortToneBetweenRefreshes(){
        for(unsigned in listOf(false,true)){
            val quiet=ByteArray(4096){if(unsigned)128.toByte() else 0}
            val burst=quiet.copyOf()
            for(i in 0 until 1024){
                val phase=2*PI*128*i/1024
                val bias=if(unsigned)128 else 0
                burst[2048+i*2]=(bias+90*cos(phase)).toInt().toByte()
                burst[2049+i*2]=(bias+90*sin(phase)).toInt().toByte()
            }
            val window=SpectrumWindow(unsigned)
            window.observe(burst,burst.size);window.observe(quiet,quiet.size)
            val bins=window.finish()
            assertEquals(160,bins.indices.maxBy{bins[it]})
            assertTrue(bins.max()>-6f)
            window.observe(quiet,quiet.size)
            assertTrue(window.finish().max() < -40f)
            assertTrue(window.finish().isEmpty())
        }
    }
    @Test fun fftFindsSyntheticCarrierAtExpectedOffset(){val n=1024;val bytes=ByteArray(n*2);repeat(n){val phase=2*PI*32*it/n;bytes[it*2]=(cos(phase)*100).toInt().toByte();bytes[it*2+1]=(sin(phase)*100).toInt().toByte()};val bins=Spectrum.fft(bytes);assertEquals(256,bins.size);assertTrue(abs(bins.indices.maxBy{bins[it]}-136)<=1);assertTrue(bins.max()>-10f)}
    @Test fun zeroInputHasNoInventedSignal(){val captures=mutableListOf<Capture>();val engine=SignalEngine(RadioSettings(),captures::add);repeat(10){engine.process(ByteArray(16384))};engine.flush();assertTrue(captures.isEmpty());assertTrue(engine.powerDb<=-80)}
    @Test fun amBurstHasRealPulseDurationsAcrossUsbChunks(){
        val captures=mutableListOf<Capture>();val engine=SignalEngine(RadioSettings(),captures::add)
        val raw=java.io.ByteArrayOutputStream()
        repeat(16){repeat(800){raw.write(100);raw.write(0)};repeat(800){raw.write(0);raw.write(0)}}
        repeat(50000){raw.write(0);raw.write(0)}
        raw.toByteArray().toList().chunked(16384).forEach{engine.process(it.toByteArray())};engine.flush()
        assertEquals(1,captures.size);assertTrue(captures.single().pulses.size>=30)
        assertTrue(captures.single().pulses.filter{it.level}.all{abs(it.duration_us-400)<=8})
    }
    @Test fun rawSubRoundTripPreservesPulseLevels(){val c=Capture(pulses=listOf(Pulse(true,400),Pulse(false,800),Pulse(true,200)));val result=StateFormat.importRawSub(StateFormat.rawSub(c));assertEquals(c.frequency,result.frequency);assertEquals(c.pulses,result.pulses)}
    @Test fun fmDiscriminatorExtractsSyntheticFskTimings(){
        val captures=mutableListOf<Capture>();val engine=SignalEngine(RadioSettings(modulation="FM"),captures::add)
        val raw=java.io.ByteArrayOutputStream();var phase=0.0
        repeat(20){bit->repeat(800){phase+=(if(bit%2==0)1 else -1)*2*PI*30000/2_000_000;raw.write((cos(phase)*100).toInt().toByte().toInt());raw.write((sin(phase)*100).toInt().toByte().toInt())}}
        repeat(50000){raw.write(0);raw.write(0)}
        raw.toByteArray().toList().chunked(16384).forEach{engine.process(it.toByteArray())};engine.flush()
        assertEquals(1,captures.size);assertEquals("FM",captures.single().modulation)
        assertTrue(captures.single().pulses.size>=18)
        assertTrue(captures.single().pulses.take(18).all{abs(it.duration_us-400)<=16})
    }
    @Test fun rawImporterRejectsNonRawAndAbsurdPulse(){assertTrue(runCatching{StateFormat.importRawSub("Frequency: 433920000\nProtocol: KeeLoq\nRAW_Data: 100 -100")}.isFailure);assertTrue(runCatching{StateFormat.importRawSub("Frequency: 433920000\nProtocol: RAW\nRAW_Data: 999999999999 -100")}.isFailure)}
    @Test fun fobImportDoesNotRecomputeSavedCounterFromHistoricalPulses(){val text="""{"protocol":"Imported","frequency":433920000,"serial":42,"counter":171,"raw_pairs":[{"level":true,"duration_us":400},{"level":false,"duration_us":800}]}""";val c=StateFormat.importFob(text);assertEquals("171",c.counter);assertEquals(text,c.metadata);assertEquals("171",StateFormat.importFob(StateFormat.captureJson(c,true)).counter)}
    @Test fun jsonExportCanExcludeRawWithoutChangingMetadata(){val c=StateFormat.importFob("""{"counter":171,"raw_pairs":[{"level":true,"duration_us":400}]}""");val exported=StateFormat.captureJson(c,false);assertFalse(exported.contains("raw_pairs"));assertEquals("171",StateFormat.importFob(exported).counter);assertEquals(1,c.pulses.size)}
    @Test fun mobileCaptureJsonReimportsPulses(){val c=Capture(pulses=listOf(Pulse(true,20),Pulse(false,40)));assertEquals(c.pulses,StateFormat.importFob(StateFormat.captureJson(c,true)).pulses)}
    @Test fun sessionMigrationRetainsDefaultSettings(){val state=StateFormat.decode("""{"settings":{"frequency":315000000},"captures":[{"id":"old","pulses":[]}]}""");assertEquals(315_000_000,state.settings.frequency);assertEquals(32,state.settings.lna);assertTrue(state.settings.autosave);assertEquals(47,state.settings.txVga);assertTrue(state.settings.txAmp);assertEquals("",state.captures.single().decode)}

    @Test fun transmitConfigurationIsDesktopKatsAndWritesNoFirmware(){
        val plan=Wire.txConfiguration(433_920_000,30,true)
        assertEquals(listOf(1,6,7,16,21,17),plan.map{it.request})
        assertEquals("transceiver off first",0,plan.first().value)
        val lo=ByteBuffer.wrap(plan.first{it.request==16}.data).order(ByteOrder.LITTLE_ENDIAN);assertEquals(433,lo.int);assertEquals(420_000,lo.int)
        val rate=ByteBuffer.wrap(plan.first{it.request==6}.data).order(ByteOrder.LITTLE_ENDIAN);assertEquals(2_000_000,rate.int);assertEquals(1,rate.int)
        val filter=plan.first{it.request==7};assertEquals(1_750_000,filter.value or (filter.index shl 16))
        val gain=plan.first{it.request==21};assertTrue(gain.input);assertEquals(30,gain.index)
        assertEquals(1,plan.first{it.request==17}.value)
        assertFalse(plan.any{it.request in listOf(10,11,13)})
        assertEquals(2,Wire.transceiver(Wire.MODE_TX).value)
        assertTrue(runCatching{Wire.txConfiguration(433_920_000,48,false)}.isFailure)
        assertTrue(runCatching{Wire.txConfiguration(1_200_000,47,false)}.isFailure)
    }

    /** A HackRF that records what it is sent. */
    private class FakeHackRf:TxSink{
        val events=mutableListOf<String>();val sent=java.io.ByteArrayOutputStream();var failAt=-1;private var writes=0
        override val capacity=4*HackRfTx.CHUNK
        override fun write(data:ByteArray,offset:Int,length:Int){if(writes++==failAt)error("USB unplugged");events+="write $length";sent.write(data,offset,length)}
        override fun drain(){events+="drain"}
        fun control(c:Control){events+="control ${c.request}"+if(c.request==1)"=${c.value}" else ""}
    }
    @Test fun aTransmissionPrimesKeysSendsSilenceAndTurnsOff(){
        val hackrf=FakeHackRf();val iq=ByteArray(300_000){(it%251).toByte()}
        HackRfTx(hackrf::control,hackrf,pause={hackrf.events+="pause $it"}).send(iq,433_920_000,47,true)
        val e=hackrf.events
        assertEquals(listOf("control 1=0","control 6","control 7","control 16","control 21","control 17"),e.take(6))
        val keyed=e.indexOf("control 1=2");assertEquals("keyed once",1,e.count{it=="control 1=2"})
        assertEquals("libhackrf's order: transfers queued, then TX mode",List(4){"write 65536"},e.subList(6,keyed))
        assertEquals(listOf("drain","pause 25","control 1=0"),e.takeLast(3))
        val bytes=hackrf.sent.toByteArray()
        assertArrayEquals(iq,bytes.copyOfRange(0,iq.size))
        assertTrue("silence pushes the last samples out of the HackRF's 32 KB buffer",bytes.size-iq.size>=32768&&bytes.copyOfRange(iq.size,bytes.size).all{it==0.toByte()})
    }
    @Test fun aShortTransmissionIsKeyedOnceItsSamplesAreQueued(){
        val hackrf=FakeHackRf();HackRfTx(hackrf::control,hackrf,pause={}).send(ByteArray(1000){7},315_000_000,0,false)
        // A whole number of USB packets, filled up with silence: a short last packet left 8 ms old samples on air.
        assertEquals(listOf("write 1024","control 1=2","write 65536","drain","control 1=0"),hackrf.events.drop(6))
        assertTrue(hackrf.sent.toByteArray().let{sent->sent.take(1000).all{it==7.toByte()}&&sent.drop(1000).all{it==0.toByte()}})
    }
    /** An unplugged radio's reads fail at once, one after the other; a single interrupted wait is not that. */
    @Test fun anUnpluggedRadioIsToldFromAQuietOne(){
        var waited=0L;val gone=UsbGone("HackRF"){waited+=it}
        repeat(3){repeat(UsbGone.LIMIT-1){gone.refused()};gone.answered()}
        val error=runCatching{repeat(UsbGone.LIMIT){gone.refused()}}.exceptionOrNull()
        assertEquals("The HackRF was disconnected",error?.message)
        assertTrue("it does not spin: $waited ms",waited>=UsbGone.LIMIT*10L)
    }
    /** The pre-roll is written over many reads, and the file is what was heard, in order, whenever it starts and ends. */
    @Test fun thePreRollIsWrittenInPartsAndInOrder(){
        val random=java.util.Random(9)
        repeat(300){
            val n=2*(1+random.nextInt(2000));val ring=IqHistory(2*random.nextInt(60_000))
            val heard=java.io.ByteArrayOutputStream();val file=java.io.ByteArrayOutputStream()
            var written=0
            fun read()=ByteArray(n).also(random::nextBytes).also(heard::write)
            repeat(random.nextInt(60)){ring.append(read(),n)}
            val from=heard.size()-ring.aligned
            val recording=PreRoll(ring){bytes,count->file.write(bytes,0,count);written+=count}
            repeat(1+random.nextInt(60)){written=0;recording.read(read(),n);assertTrue("$written bytes for a read of $n",written<=5*n)}
            recording.finish()
            assertArrayEquals(heard.toByteArray().copyOfRange(from,heard.size()),file.toByteArray())
        }
    }
    /** What the app exports as JSON comes back as it was: sendable, and on the channel the remote was heard on. */
    @Test fun anExportedCaptureKeepsItsDecodeAndOffset(){
        val decode="""{"protocol":"Ford V1","serial":1193046,"button":1,"counter":16,"crc_valid":true,"data":"26000010","bits":136,"encoder_capable":true,"extra":"11"}"""
        val c=Capture(frequency=433_920_000,modulation="FM",protocol="Ford V1",offsetHz=-329_500.0,pulses=listOf(Pulse(true,130),Pulse(false,130))).withDecode(decode)
        val back=StateFormat.importFob(StateFormat.captureJson(c,true))
        assertEquals(listOf(c.heardFrequency,c.decode,c.counter,c.serial),listOf(back.heardFrequency,back.decode,back.counter,back.serial))
        // Not a decode the encoders cannot read (a file edited by hand).
        assertEquals("",StateFormat.importFob("""{"protocol":"X","decode":"{\"protocol\":[]}","pulses":[{"level":true,"duration_us":400}]}""").decode)
    }
    /** A .fob (and the JSON) of a remote sent from since holds the code sent last everywhere: desktop KAT reads raw_data_hex first. */
    @Test fun anImportedFobIsExportedWithTheCodeSentLast(){
        val fob="""{"version":"2.1","format":"kat-fob","signal":{"protocol":"Kia V5","frequency":433920000,"data_hex":"01","data_bits":64,"counter":1},"vehicle":{"make":"Kia"},
            "capture":{"timestamp":"2026-12-01T10:00:00Z","raw_data_hex":"01","raw_pairs":[{"level":true,"duration_us":400}]}}"""
        val sent=StateFormat.importFob(fob).withDecode("""{"protocol":"Kia V5","serial":42,"button":1,"counter":2,"crc_valid":true,"data":"02","bits":64,"encoder_capable":true}""")
        for(text in listOf(StateFormat.fob(sent),StateFormat.captureJson(sent,true))){
            val root=com.google.gson.JsonParser.parseString(text).asJsonObject
            assertEquals(listOf("02","02",2),listOf(root["capture"].asJsonObject["raw_data_hex"].asString,root["signal"].asJsonObject["data_hex"].asString,root["signal"].asJsonObject["counter"].asInt))
        }
    }
    @Test fun desktopKatsSessionIsNotReadAsThePhones(){
        val error=runCatching{StateFormat.decode("""{"format":"kat-session","version":1,"captures":[{"id":3,"protocol":"Kia V5"}]}""")}.exceptionOrNull()
        assertTrue("$error",error?.message?.contains(".fob")==true)
    }
    /** The session keeps an imported .fob without its raw IQ, whose samples stay in the library; no export says the samples are there. */
    @Test fun anImportedFobsRawIqStaysOutOfTheSession(){
        val fob="""{"version":"2.1","format":"kat-fob","signal":{"protocol":"Princeton","frequency":433920000},"vehicle":{"make":""},"capture":{"timestamp":"2026-12-01T10:00:00Z",
            "raw_pairs":[{"level":true,"duration_us":400}],"iq":{"format":"cs8","sample_rate":2000000,"center_frequency":433670000,"sample_count":8,"data_base64":"${"A".repeat(24)}"}}}"""
        val c=StateFormat.importFob(fob);val kept=c.withoutIq()
        assertFalse(c.iqInLibrary);assertTrue(kept.iqInLibrary)
        assertFalse(kept.metadata.contains("AAAA"));assertEquals(c.iqSummary,kept.iqSummary);assertNotNull(kept.iqSummary)
        assertFalse(StateFormat.fob(kept).contains("\"iq\""));assertTrue(StateFormat.fob(c).contains("AAAA"))
        assertSame("nothing to take out",kept,kept.withoutIq())
    }
    /** The app's own file picker is not leaving it: with "Now" the vault locked as the picker opened, and its answer was lost. */
    @Test fun theVaultStaysOpenBehindTheFilePicker(){
        fun delay(seconds:Int,screen:Boolean=false,picker:Boolean=false)=vaultDelayMs(seconds,screen,picker)
        assertEquals(listOf(0L,30_000L,900_000L),listOf(0,30,900).map{delay(it)})
        assertEquals("five minutes, or the chosen delay if longer",listOf(300_000L,300_000L,900_000L),listOf(0,30,900).map{delay(it,picker=true)})
        assertEquals("the screen going off locks it all the same",listOf(0L,0L),listOf(0,900).map{delay(it,screen=true,picker=true)})
    }
    /** An idle radio's next recording: the RTL-SDR's own rate, not the HackRF's setting. */
    @Test fun theRecordingBudgetIsTheRadiosOwn(){
        val s=RadioSettings(sampleRate=20_000_000,bandwidth=3_500_000,rtlSampleRate=2_400_000)
        assertEquals(2_400_000,RadioStatus(radioKind=RadioKind.RTLSDR).budgetRate(s))
        assertEquals(20_000_000,RadioStatus(radioKind=RadioKind.HACKRF).budgetRate(s))
        assertEquals(8_000_000,RadioStatus(running=true,radioKind=RadioKind.HACKRF,activeSampleRate=8_000_000).budgetRate(s))
    }
    @Test fun aFailedTransmissionStillTurnsTheTransmitterOff(){
        val hackrf=FakeHackRf().apply{failAt=5}
        val error=runCatching{HackRfTx(hackrf::control,hackrf,pause={}).send(ByteArray(600_000),433_920_000,40,false)}.exceptionOrNull()
        assertEquals("USB unplugged",error?.message)
        assertTrue(hackrf.events.contains("control 1=2"));assertEquals("control 1=0",hackrf.events.last())
        val cancelled=FakeHackRf();var calls=0
        assertTrue(runCatching{HackRfTx(cancelled::control,cancelled,pause={}).send(ByteArray(600_000),433_920_000,40,false){++calls>2}}.isFailure)
        assertEquals("control 1=0",cancelled.events.last())
    }
    @Test fun txPowerIsValidatedAndImportedFromKatsConfig(){
        assertTrue(runCatching{RadioSettings(txVga=48).validate()}.isFailure)
        val s=StateFormat.ini("[radio]\ntx_vga_gain=30\ntx_amp=false",RadioSettings());assertEquals(30,s.txVga);assertFalse(s.txAmp)
        assertEquals(listOf("47 dB + amp","40 dB + amp","30 dB + amp","47 dB","40 dB","30 dB","20 dB","10 dB","0 dB"),TX_POWER_STEPS.map{(g,a)->txPowerLabel(g,a)})
    }
    @Test fun aDecodeShowsDesktopKatsFieldsAndTravelsInTheFob(){
        val decode="""{"protocol":"KeeLoq (DoorHan)","serial":4660,"button":2,"counter":3,"crc_valid":true,"data":"B910EF112C480004","bits":64,"encoder_capable":true,"extra":"64"}"""
        val c=Capture(pulses=listOf(Pulse(true,400),Pulse(false,800))).withDecode(decode)
        assertEquals(listOf("0001234","0x02","0003"),listOf(c.serial,c.button,c.counter))
        val signal=com.google.gson.JsonParser.parseString(StateFormat.fob(c)).asJsonObject["signal"].asJsonObject
        assertEquals("KeeLoq (DoorHan)",signal["protocol"].asString);assertEquals("B910EF112C480004",signal["data_hex"].asString)
        assertEquals(64,signal["data_bits"].asInt);assertEquals(3,signal["counter"].asInt);assertEquals(2,signal["button"].asInt)
        assertEquals("0001234",signal["serial"].asString);assertEquals("0000000000000064",signal["data_extra"].asString);assertTrue(signal["encoder_capable"].asBoolean)
        assertEquals(c,c.withDecode(""))
    }
    /** A config.ini as desktop KAT writes it (hop list in MHz, a 100 ms dwell) imports: it failed with "Failed requirement." (the list was divided by a million, the dwell below the app's 250 ms). */
    @Test fun transmissionsStayInKatsBand(){
        listOf(300_000_000L,315_000_000L,433_920_000L,868_350_000L,928_000_000L).forEach{assertEquals(null,TxBand.refusal(it))}
        assertTrue(TxBand.refusal(43_392_000L)!!.contains("43.392 MHz"))
        listOf(0L,299_999_999L,928_000_001L,2_400_000_000L,-1L).forEach{assertTrue(TxBand.refusal(it)!=null)}
    }
    @Test fun desktopConfigIniImports(){
        val s=StateFormat.ini("[radio]\ndefault_frequency = 433920000\nhop_frequencies = 315.00, 433.92, 430.50, 868.35\nhop_dwell_ms = 100\n",RadioSettings())
        assertEquals("315,433.92,430.5,868.35",s.hopFrequencies);assertEquals(250,s.hopDwellMs);assertEquals(433_920_000L,s.frequency)
        val hz=StateFormat.ini("[radio]\ndefault_frequency = 315\nhop_frequencies = 433920000, 315000000\n",RadioSettings())
        assertEquals("433.92,315",hz.hopFrequencies);assertEquals(315_000_000L,hz.frequency)
    }
    @Test fun iniImportOnlyAppliesReceptionAndHistoryPreferences(){val s=StateFormat.ini("[radio]\ndefault_frequency=315000000\ndefault_lna_gain=40\ndefault_vga_gain=40\n[general]\nmax_captures=0\nignore_duplicates=false\nautobf=true",RadioSettings());assertEquals(315_000_000,s.frequency);assertEquals(40,s.lna);assertEquals(2000,s.maxCaptures);assertFalse(s.ignoreDuplicates)}

    @Test fun sdrDeviceClassificationMatchesHackRfAndRtlSdrVidPids(){
        assertEquals(RadioKind.HACKRF,SdrDevices.kindOf(0x1d50,0x6089))
        assertEquals(RadioKind.HACKRF,SdrDevices.kindOf(0x1d50,0x604b))
        assertEquals(RadioKind.HACKRF,SdrDevices.kindOf(0x1d50,0xcc15))
        assertEquals(RadioKind.RTLSDR,SdrDevices.kindOf(0x0bda,0x2832))
        assertEquals(RadioKind.RTLSDR,SdrDevices.kindOf(0x0bda,0x2838))
        assertEquals(RadioKind.RTLSDR,SdrDevices.kindOf(0x1f4d,0xd803))
        assertNull(SdrDevices.kindOf(0x1234,0x5678))
        assertEquals(42,SdrDevices.RTL_SDR_IDS.size)
        assertTrue(RadioKind.HACKRF.supportsTx)
        assertFalse(RadioKind.RTLSDR.supportsTx)
        // The Flipper Zero's console (ST's virtual COM port), a transmitter as on desktop KAT.
        assertEquals(RadioKind.FLIPPER,SdrDevices.kindOf(0x0483,0x5740))
        assertTrue(RadioKind.FLIPPER.supportsTx)
    }
    @Test fun fftFindsSyntheticCarrierInUnsignedCu8Samples(){
        val n=1024;val bytes=ByteArray(n*2)
        repeat(n){val phase=2*PI*32*it/n;bytes[it*2]=(127.5+cos(phase)*100).roundToInt().coerceIn(0,255).toByte();bytes[it*2+1]=(127.5+sin(phase)*100).roundToInt().coerceIn(0,255).toByte()}
        val bins=Spectrum.fft(bytes,bytes.size,unsigned=true)
        assertEquals(256,bins.size)
        assertTrue(abs(bins.indices.maxBy{bins[it]}-136)<=1)
        assertTrue(bins.max()>-10f)
        // Silent CU8 centered at 128 has near-zero power instead of a full-scale DC spike.
        val quiet=ByteArray(n*2){128.toByte()}
        val quietBins=Spectrum.fft(quiet,quiet.size,unsigned=true)
        assertTrue("Quiet CU8 spectrum max was ${quietBins.max()}",quietBins.max()<-40f)
    }
    @Test fun rtlSdrSettingsValidateAndMigrateCleanlyFromOldSessions(){
        val migrated=StateFormat.decode("""{"settings":{"frequency":433920000},"captures":[]}""")
        assertEquals(2_000_000,migrated.settings.rtlSampleRate)
        assertTrue(migrated.settings.rtlAutoGain)
        assertEquals(402,migrated.settings.rtlGainTenthsDb)
        assertEquals(0,migrated.settings.rtlPpm)
        assertFalse(migrated.settings.rtlBiasTee)
        assertTrue(runCatching{RadioSettings(rtlSampleRate=8_000_000).validate()}.isFailure)
        assertTrue(runCatching{RadioSettings(rtlGainTenthsDb=123).validate()}.isFailure)
        assertTrue(runCatching{RadioSettings(rtlPpm=150).validate()}.isFailure)
        assertTrue(runCatching{RadioSettings(rtlSampleRate=2_400_000,rtlAutoGain=false,rtlGainTenthsDb=496,rtlPpm=-15,rtlBiasTee=true).validate()}.isSuccess)
        assertEquals("Auto (AGC)",RtlSdrUsb.gainLabel(true,402))
        assertEquals("40.2 dB",RtlSdrUsb.gainLabel(false,402))
        assertEquals(16000,RtlSdrUsb.retuneFlushBytes(2_000_000))
        val cu8Spec=StateFormat.iqSpec("kat_433670000Hz_2000000sps_rx433920000Hz_1794365554491.cu8",RadioSettings())
        assertEquals(2_000_000,cu8Spec.rate);assertEquals(433_670_000,cu8Spec.center);assertEquals(433_920_000,cu8Spec.target);assertEquals(250_000.0,cu8Spec.offsetHz,0.0)
    }

    /** A custom CC1101 preset is FM or AM by its MDMCFG2 register, not by its name: every custom 2-FSK file (Honda1, F4 — the Ford / JLR keys) was read as AM. */
    @Test fun aCustomPresetIsReadByItsRegisters(){
        val honda1="Preset: FuriHalSubGhzPresetCustom\nCustom_preset_module: CC1101\nCustom_preset_data: 02 0D 0B 06 08 32 07 04 14 00 13 02 12 04 11 36 10 69 15 32 18 18 19 16 1D 91 1C 00 1B 07 20 FB 22 10 21 56 00 00 C0 00 00 00 00 00 00 00"
        val customOok="Preset: FuriHalSubGhzPresetCustom\nCustom_preset_module: CC1101\nCustom_preset_data: 02 0D 0B 06 08 32 07 04 14 00 13 00 12 30 11 32 10 17 18 18 19 18 1D 91 1C 00 1B 07 20 FB 22 11 21 B6 00 00 00 C0 00 00 00 00 00 00"
        assertEquals("FM",Presets.rf(honda1));assertEquals("AM",Presets.rf(customOok))
        assertEquals("FM",Presets.rf("Preset: FuriHalSubGhzPreset2FSKDev476Async"));assertEquals("FM",Presets.rf("Preset: FM20K"))
        assertEquals("AM",Presets.rf("Preset: FuriHalSubGhzPresetOok270Async"));assertEquals("AM",Presets.rf("Preset: AM650"))
        assertNull(Presets.rf("Preset: FuriHalSubGhzPresetCustom"));assertNull(Presets.rf(""))
        // A RAW file with it imports as FM, keeps its preset and writes it back, registers and all.
        val sub="Filetype: Flipper SubGhz RAW File\r\nVersion: 1\r\nFrequency: 433920000\r\n${honda1.replace("\n","\r\n")}\r\nProtocol: RAW\r\nRAW_Data: 400 -800 400 -800\r\n"
        val c=StateFormat.importRawSub(sub)
        assertEquals("FM",c.modulation);assertEquals(honda1,c.subPreset)
        assertTrue(StateFormat.rawSub(c),StateFormat.rawSub(c).contains("\nFrequency: 433920000\n$honda1\nProtocol: RAW\n"))
        // Its .fob carries the preset, which a re-import (and desktop KAT) reads back.
        val signal=com.google.gson.JsonParser.parseString(StateFormat.fob(c)).asJsonObject["signal"].asJsonObject
        assertEquals("FuriHalSubGhzPresetCustom",signal["preset"].asString);assertEquals("CC1101",signal["custom_preset_module"].asString)
        assertTrue(signal["custom_preset_data"].asString.startsWith("02 0D 0B 06"))
        val back=StateFormat.importFob(StateFormat.fob(c));assertEquals("FM",back.modulation);assertEquals(honda1,back.subPreset)
    }
    /** An FM capture exports with an FSK preset (the RAW .sub said OOK650 for everything, and a .fob of an FM capture had none). */
    @Test fun anFmCaptureIsNeverWrittenOok(){
        val c=Capture(modulation="FM",pulses=listOf(Pulse(true,400),Pulse(false,800)))
        assertTrue(StateFormat.rawSub(c).contains("\nPreset: FuriHalSubGhzPreset2FSKDev476Async\nProtocol: RAW\n"))
        val signal=com.google.gson.JsonParser.parseString(StateFormat.fob(c)).asJsonObject["signal"].asJsonObject
        assertEquals("FuriHalSubGhzPreset2FSKDev476Async",signal["preset"].asString)
        assertTrue(StateFormat.rawSub(c.copy(modulation="AM")).contains("\nPreset: FuriHalSubGhzPresetOok650Async\n"))
    }
    /** A desktop KAT .fob of an imported file has no `received_rf` and says the line coding in `modulation`: its preset decides FM. */
    @Test fun aDesktopFobIsReadByItsPreset(){
        val fob="""{"version":"2.0","format":"kat-fob","signal":{"protocol":"Ford V1","frequency":433920000,"modulation":"Manchester","rf_modulation":"FM",
            "preset":"FuriHalSubGhzPresetCustom","custom_preset_module":"CC1101","custom_preset_data":"02 0D 0B 06 08 32 07 04 14 00 13 02 12 04 11 83 10 6A 15 31 18 18 19 16 1D 91 1C 00 1B 07 20 FB 22 10 21 56 00 00 C0 00 00 00 00 00 00 00"},
            "capture":{"timestamp":"2026-12-03T10:00:00Z","raw_pairs":[{"level":true,"duration_us":400},{"level":false,"duration_us":800}]}}"""
        val c=StateFormat.importFob(fob)
        assertEquals("FM",c.modulation)
        assertTrue(c.subPreset,c.subPreset.startsWith("Preset: FuriHalSubGhzPresetCustom\nCustom_preset_module: CC1101\nCustom_preset_data: 02 0D"))
        assertEquals("AM",StateFormat.importFob("""{"protocol":"X","modulation":"PWM","raw_pairs":[{"level":true,"duration_us":400}]}""").modulation)
    }
}
