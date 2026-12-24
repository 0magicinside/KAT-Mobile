package app.katmobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Before fun reset(){
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".qa")){"Destructive test setup is restricted to the separate QA app"}
        // The saved session is read off the main thread at start; the app is shown once it is in.
        compose.waitUntil(15000){!Hub.loading.value}
        compose.runOnIdle{compose.activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;Hub.notice.value="";Hub.restore(Saved())}
        compose.waitUntil(15000){compose.activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT}
    }
    @After fun removeTestData(){if(!InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".qa"))return;compose.runOnIdle{Hub.notice.value="";Hub.restore(Saved())};runBlocking{Hub.flush()}}
    private fun capture(name:String){compose.mainClock.advanceTimeBy(800);compose.waitForIdle();Thread.sleep(1000);val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot();File(compose.activity.filesDir,"qa").mkdirs();File(compose.activity.filesDir,"qa/$name.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
    /** The library reads its group headers, entries and details on Dispatchers.IO: they come a moment after the click. */
    private fun waitFor(what:SemanticsMatcher){compose.waitUntil(10_000){compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun hopTimerChangesEverySecondWithoutAnyReceivedSignal()=runBlocking{
        val events=kotlinx.coroutines.channels.Channel<Pair<Long,Long>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val start=android.os.SystemClock.elapsedRealtime()
        val schedule=HopSchedule(listOf(315000000L,433920000L,868350000L),1000,start)
        val timer=launch(Dispatchers.Default){runHopTimer(schedule,android.os.SystemClock::elapsedRealtime){hop->events.trySend(android.os.SystemClock.elapsedRealtime() to hop.frequency)}}
        try{
            val received=withTimeout(6000){List(3){events.receive()}}
            assertEquals(listOf(433920000L,868350000L,315000000L),received.map{it.second})
            var previous=start
            received.forEach{(at,_)->assertTrue("Timer interval ${at-previous} ms",at-previous in 900..1800);previous=at}
        }finally{timer.cancelAndJoin();events.close()}
    }
    @Test fun deletingLatestFlipperBurstDuringRxWaitsForAnotherBurst() {
        compose.onNodeWithContentDescription("Flipper",useUnmergedTree=true).performClick()
        val older=Capture(protocol="Earlier",source=RadioKind.FLIPPER.label,pulses=listOf(Pulse(true,500),Pulse(false,500)))
        val latest=older.copy(id="second",protocol="Princeton",frequency=315000000,time=older.time+1000)
        try {
            compose.runOnIdle {
                Hub.status.value=RadioStatus(running=true,radioKind=RadioKind.FLIPPER)
                Hub.add(older)
                Hub.add(latest)
            }
            compose.onNodeWithTag("flipper-feed").performScrollToNode(hasText("Delete"))
            compose.onNodeWithText("Delete").performClick()
            compose.onNodeWithText("Waiting for a new signal…").assertExists()
            compose.runOnIdle {
                assertTrue(Hub.status.value.running)
                assertNull(Hub.lastFlipperBurst.value)
                assertTrue(Hub.captures.value.any{it.id==older.id})
                assertFalse(Hub.captures.value.any{it.id==latest.id})
                Hub.add(latest.copy(id="next"))
            }
            compose.onNodeWithText("Princeton").assertExists()
        } finally {
            compose.runOnIdle { Hub.status.value=RadioStatus() }
        }
    }
    @Test fun monitoringUpdatesAcrossTabsAndIncludesDuplicates(){
        val first=Capture(protocol="Monitor A",pulses=listOf(Pulse(true,400),Pulse(false,800)))
        compose.runOnIdle{Hub.add(first)}
        compose.onNodeWithTag("receiver-feed").performScrollToNode(hasTestTag("latest-reception"))
        val latest = compose.onNodeWithTag("latest-reception")
        // The clickable recognition row also includes the protocol in its merged text.
        latest.onChildren().filterToOne(hasTextExactly("Monitor A")).assertExists()
        latest.onChildren().filterToOne(hasText("LAST RECOGNIZED")).assert(hasText("Monitor A"))
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        val second=Capture(protocol="Monitor B",pulses=listOf(Pulse(true,600),Pulse(false,1200)))
        compose.runOnIdle{Hub.add(second)}
        compose.waitUntil(5000){compose.onAllNodesWithTag("protocol-group-Monitor B").fetchSemanticsNodes().isNotEmpty()}
        val duplicate=second.copy(id="monitor-duplicate",time=second.time+1000)
        // The latest reception is the entry the repeat joined (a send from it advances that entry; the
        // repeat's own copy is in no list).
        compose.runOnIdle{Hub.add(duplicate);assertEquals(2,Hub.captures.value.size);assertEquals(2,Hub.captures.value.last().repeats);assertEquals(Hub.captures.value.last().id,Hub.latestReception.value?.id);assertEquals(duplicate.time,Hub.latestReception.value?.time);assertEquals(second.pulses,Hub.captures.value.last().pulses)}
        compose.onNodeWithText("HackRF",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("receiver-feed").performScrollToNode(hasTestTag("latest-reception"))
        compose.onNodeWithTag("latest-reception").assertIsDisplayed()
        compose.onNodeWithText("Details",useUnmergedTree=true).performClick()
        compose.onNodeWithText("Monitor B · HackRF",substring=true).assertExists()
        compose.onNodeWithText("Close").performClick()
        capture("07-monitoring")
    }
    @Test fun englishAboutShowsKaraThanksAndReleaseNotes(){
        compose.onNodeWithContentDescription("About",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("about-list").performScrollToNode(hasTestTag("kara-thanks"))
        compose.onNodeWithTag("kara-thanks").assertIsDisplayed()
        capture("08-kara-thanks")
        compose.onNodeWithTag("about-list").performScrollToNode(hasText("Changes"))
        compose.onNodeWithText("GitHub").assertHasClickAction()
        compose.onNodeWithText("Changes").performClick()
        compose.onNodeWithText("What's new · ${BuildConfig.VERSION_NAME}").assertExists()
        compose.onNodeWithText("English edition").assertExists()
        compose.onNodeWithText("kat-core ${BuildConfig.KAT_CORE}").assertExists()
        capture("09-whats-new")
        compose.onNodeWithText("Close").performClick()
    }
    @Test fun navigationAndSettingsAreUsable(){
        compose.onNodeWithText("Start RX").assertIsDisplayed();capture("01-receiver")
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        capture("02-settings");compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Frequency (MHz)"))
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("TX power: 47 dB + amp"));compose.onNodeWithText("TX power: 47 dB + amp").assertExists()
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick();compose.onNodeWithText("No matching recordings").assertExists()
        compose.onNodeWithText("Archive",useUnmergedTree=true).performClick();compose.onNodeWithText("IQ archive").assertExists()
    }
    private fun assumeRadiosDisconnected() {
        val usb = compose.activity.getSystemService(android.hardware.usb.UsbManager::class.java)
        Assume.assumeTrue("This test needs an empty USB bus and no Bluetooth session",
            usb.deviceList.isEmpty() && !PocketBle.active.value && !PocketBle.ready.value)
    }
    @Test fun noUsbDeviceCannotBecomeFakeLiveReception(){
        assumeRadiosDisconnected()
        compose.onNodeWithText("Start RX").performClick()
        compose.onNodeWithText("No HackRF or RTL-SDR found.",substring=true).assertExists()
        assertFalse(Hub.status.value.running)
        compose.onNodeWithText("OK").performClick()
    }
    @Test fun importedMetadataSurvivesEncryptedSessionReload(){
        compose.runOnIdle{Hub.importCapture(StateFormat.importFob("""{"protocol":"Test signal","serial":42,"counter":171,"raw_pairs":[{"level":true,"duration_us":400},{"level":false,"duration_us":800}]}"""))}
        runBlocking{Hub.flush()}
        val restored=Vault(compose.activity).load();assertEquals("171",restored.captures.single().counter);assertEquals(2,restored.captures.single().pulses.size)
        val file=File(compose.activity.filesDir,"session.enc");assertFalse(String(file.readBytes()).contains("Test signal"))
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        waitFor(hasText("Test signal"));compose.onNodeWithText("Test signal").performClick()
        waitFor(hasTestTag("capture-row"));compose.onAllNodesWithTag("capture-row").onFirst().performClick()
        waitFor(hasText("Counter: 171",substring=true));capture("03-signal")
        // Android recreates the activity (dark mode, folding while a file picker is open): the open signal stays.
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15000){!Hub.loading.value}
        waitFor(hasText("Counter: 171",substring=true))
    }
    @Test fun detectionSwitchesUpdateTheSharedPreferences(){
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        val context = compose.activity
        fun checkSwitch(label:String, read:(Appearance)->Boolean) {
            val before = read(ConnectedRx.appearance(context))
            compose.onNodeWithTag("settings-list").performScrollToNode(hasText(label))
            val toggle = compose.onNodeWithTag("toggle-$label")
            toggle.performScrollTo().performClick()
            compose.waitUntil(5000){read(ConnectedRx.appearance(context))!=before}
            toggle.performClick()
            compose.waitUntil(5000){read(ConnectedRx.appearance(context))==before}
        }
        checkSwitch("Detection sound"){it.sound}
        checkSwitch("Detection vibration"){it.vibration}
        checkSwitch("New protocols only"){it.unique}
        checkSwitch("HackRF alerts"){!it.silenceHackRF}
        checkSwitch("Flipper alerts · USB & Bluetooth"){!it.silenceFlipper}
    }
    @Test fun olderPageOnlyRemovesTheSelectedTimestamp(){
        val sample=Capture(protocol="Nexus",source=RadioKind.HACKRF.label,pulses=listOf(Pulse(true,430)))
        compose.runOnIdle { repeat(13){Hub.add(sample.copy(id="older-$it",time=1000L+it*100L))} }
        val db=requireNotNull(Hub.library)
        val id=Hub.captures.value.single().id
        val firstPage=db.receptionPage(id,Long.MAX_VALUE)
        val older=db.receptionPage(id,firstPage[9].first)
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        fun waitTag(tag:String){
            compose.waitUntil(10000){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        }
        waitTag("protocol-group-Nexus")
        compose.onNodeWithTag("protocol-group-Nexus").performClick()
        waitTag("capture-row")
        compose.onNodeWithTag("capture-row").performClick()
        compose.onNodeWithText("Show receptions · ×13").performScrollTo().performClick()
        compose.waitUntil(10000){compose.onAllNodesWithText("Older").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("Older").performScrollTo().performClick()
        compose.waitUntil(10000){compose.onAllNodesWithTag("reception-row").fetchSemanticsNodes().size==3}
        compose.onAllNodesWithTag("reception-row")[1].performScrollTo().performTouchInput{longClick()}
        compose.onNodeWithText("Delete reception").performClick()
        compose.waitUntil(10000){Hub.captures.value.single().repeats==12}
        assertEquals(older.filterIndexed{i,_->i!=1},db.receptionPage(id,firstPage[9].first))
        assertEquals(2200L,Hub.lastHeard.value[id])
        compose.onNodeWithText("Hide receptions").performScrollTo().performClick()
        compose.onNodeWithText("Show receptions · ×12").assertExists()
    }

    @Test fun groupDeletionLeavesOtherProtocolsAndRestoresAllMembers(){
        val sample=Capture(protocol="Nexus",pulses=listOf(Pulse(true,500)))
        compose.runOnIdle {
            Hub.importCapture(sample.copy(id="a"))
            Hub.importCapture(sample.copy(id="b",repeats=51))
            Hub.importCapture(sample.copy(id="other",protocol="Other"))
        }
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        val tag="protocol-group-Nexus"
        compose.waitUntil(10000){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag(tag).performTouchInput{longClick()}
        compose.waitUntil(10000){compose.onAllNodesWithTag("group-delete").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("group-delete").performScrollTo().performClick()
        compose.onNodeWithText("Delete group").performClick()
        compose.waitForIdle()
        assertEquals("other",Hub.captures.value.single().id)
        compose.onNodeWithContentDescription("Undo deletion").performClick()
        compose.waitForIdle()
        assertEquals(mapOf("a" to 1L,"b" to 51L),Hub.library!!.liveGroup("Nexus"))
        assertEquals(3,Hub.captures.value.size)
    }

    @Test fun nexusGroupAndSingleReceptionAreIndependent(){
        val first=Capture(protocol="Nexus",source=RadioKind.HACKRF.label,time=1000L,pulses=listOf(Pulse(true,410),Pulse(false,810)))
        compose.runOnIdle {
            repeat(52){Hub.add(first.copy(id="sample-$it",time=1000L+it*100L))}
        }
        val db=requireNotNull(Hub.library)
        val id=Hub.captures.value.single().id
        val newest=db.receptionPage(id,Long.MAX_VALUE).first().first
        assertEquals(52,db.get(id)!!.repeats)
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        fun waitTag(tag:String){
            compose.waitUntil(10000){compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        }
        val tag="protocol-group-Nexus"
        waitTag(tag)
        compose.onNodeWithTag(tag).performClick()
        waitTag("capture-row")
        compose.onNodeWithTag("capture-row").performClick()
        compose.onNodeWithText("Show receptions · ×52").performScrollTo().performClick()
        waitTag("reception-row")
        compose.onAllNodesWithTag("reception-row").onFirst().performScrollTo().performTouchInput{longClick()}
        compose.onNodeWithText("Delete reception").performClick()
        compose.waitUntil(10000){Hub.captures.value.single().repeats==51}
        assertNull(db.receipt(id,newest))
        assertEquals(6000L,Hub.lastHeard.value[id])
        assertEquals(51,db.get(id)!!.repeats)
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("All protocols").performClick()
        waitTag(tag)
        compose.onNodeWithTag(tag).performTouchInput{longClick()}
        compose.waitUntil(10000){compose.onAllNodesWithTag("group-delete").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("group-delete").performScrollTo().performClick()
        compose.onNodeWithText("Delete group").performClick()
        compose.waitForIdle()
        assertFalse(db.hasProtocol("NEXUS"))
        compose.onNodeWithContentDescription("Undo deletion").performClick()
        compose.waitForIdle()
        assertEquals(51,db.get(id)!!.repeats)
        assertTrue(db.hasProtocol("nexus"))
        assertNull(db.receipt(id,newest))
    }

    @Test fun longPressDeletesOnlyTheChosenEntryAndUndoRestoresIt(){
        val older = Capture(protocol="Test history",time=1000,pulses=listOf(Pulse(true,400)))
        val newer = older.copy(id="newer",time=2000)
        compose.runOnIdle { Hub.importCapture(older); Hub.importCapture(newer) }
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        compose.waitUntil(10000){compose.onAllNodesWithTag("protocol-group-Test history").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("protocol-group-Test history").performClick()
        val rows = compose.onAllNodesWithTag("capture-row")
        compose.waitUntil(10000){rows.fetchSemanticsNodes().size==2}
        rows.onFirst().performTouchInput { longClick() }
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(2,Hub.captures.value.size)
        rows.onFirst().performTouchInput { longClick() }
        compose.onNodeWithText("Delete signal").performClick()
        compose.waitUntil(10000){rows.fetchSemanticsNodes().size==1}
        assertEquals(older.id,Hub.captures.value.single().id)
        compose.onNodeWithText("Delete this signal?").assertDoesNotExist()
        compose.onNodeWithContentDescription("Undo deletion").performClick()
        compose.waitForIdle()
        assertEquals(2, Hub.captures.value.size)
        assertNotNull(Hub.library!!.get(newer.id))
        // Undo inserts a new semantics node. Query again instead of retaining the original IDs.
        compose.waitUntil(10000){compose.onAllNodesWithTag("capture-row").fetchSemanticsNodes().size==2}
        assertEquals(setOf(older.id,newer.id),Hub.captures.value.map{it.id}.toSet())
    }
    @Test fun clearHistoryHasConfirmationAndUndo(){
        compose.runOnIdle{Hub.importCapture(Capture(protocol="Test history",pulses=listOf(Pulse(true,400))))}
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        compose.onNodeWithContentDescription("Clear history").performClick();compose.onNodeWithText("Clear signal history?").assertExists()
        compose.onNodeWithText("Delete",useUnmergedTree=true).performClick();compose.waitUntil(5000){Hub.captures.value.isEmpty()}
        compose.onNodeWithContentDescription("Undo deletion").performClick();compose.waitUntil(5000){Hub.captures.value.size==1}
    }
    @Test fun landscapeShowsLiveListBesideReceiver(){
        val original=compose.activity.requestedOrientation
        try{
            compose.runOnIdle{compose.activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE}
            compose.waitUntil(15000){compose.activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE}
            compose.onNodeWithText("LIVE CAPTURES").assertExists();compose.onNodeWithText("Start RX").assertExists();Thread.sleep(1500);capture("04-landscape")
        }finally{compose.runOnIdle{compose.activity.requestedOrientation=original}}
    }
    @Test fun archiveDecodesTheSameRecordingInThreeFormats() {
        val context=compose.activity
        val samples=princetonIq(80000.0)
        var reference:List<Pair<String,Long>>?=null
        for(ext in listOf("cs8","C16","cf32")) {
            val format=requireNotNull(IqFormat.fromName("test.$ext"))
            val file=File(context.filesDir,"kat_433920000Hz_2000000sps_compare.$ext")
            val uri=android.net.Uri.fromFile(file)
            try {
                val data=java.nio.ByteBuffer.allocate(samples.size / 2 * format.bytesPerPair)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for(value in samples) when(format) {
                    IqFormat.CS16 -> data.putShort((value.toInt()*256).toShort())
                    IqFormat.CF32 -> data.putFloat(value/128f)
                    else -> data.put(value)
                }
                file.writeBytes(data.array())
                compose.runOnIdle { Hub.configure(RadioSettings()); Hub.analyze(context,uri) }
                compose.waitUntil(15000) { !Hub.offlineBusy.value }
                val result=requireNotNull(AnalysisHistory.read(context,uri))
                assertEquals(file.length(),result.bytes)
                assertEquals(samples.size/4_000_000.0,result.durationSeconds,0.0000001)
                val rows=Hub.library!!.timeline(requireNotNull(result.collection),0)
                    .map { it.protocol to it.heard }
                assertTrue(rows.any { "Princeton" in it.first })
                if(reference==null) reference=rows else assertEquals(reference,rows)
            } finally { AnalysisHistory.remove(context,uri);file.delete() }
        }
    }
    @Test fun offlineIqUsesActualSamplesAndDoesNotClaimUsbReception(){
        val file=File(compose.activity.filesDir,"kat_433920000Hz_2000000sps_test.cs8")
        file.writeBytes(princetonIq(80000.0))
        try{
            compose.runOnIdle{Hub.configure(RadioSettings(sampleRate=4_000_000));Hub.analyze(compose.activity,android.net.Uri.fromFile(file))}
            compose.waitUntil(10000){!Hub.offlineBusy.value&&Hub.captures.value.isNotEmpty()}
            assertFalse(Hub.status.value.running);assertTrue(Hub.captures.value.all{it.source=="IQ file"})
            assertTrue(Hub.captures.value.any{it.modulation=="AM"&&it.pulses.size>=30&&it.protocol.split(" + ").contains("Princeton")})
            val result=requireNotNull(AnalysisHistory.read(compose.activity,android.net.Uri.fromFile(file)))
            val batch=requireNotNull(result.collection)
            val rows=Hub.library!!.rows(batch,"Princeton",null,false,20)
            assertTrue(rows.isNotEmpty())
            val frame=Hub.library!!.get(rows.first().id,batch)!!
            assertTrue(StateFormat.rawSub(frame).contains("RAW_Data:"))
            compose.onNodeWithText("Signals",useUnmergedTree=true).performClick();capture("06-iq-recognized")
        }finally{file.delete()}
    }
    @Test fun nativeCatalogContainsTheWholeDesktopRegistry(){
        assertTrue("Native KAT core unavailable: ${NativeDecoder.loadProblem}",NativeDecoder.available)
        assertEquals(172,NativeDecoder.protocols.size)
        assertTrue(NativeDecoder.protocols.any{it.name=="VAG"})
        assertTrue(NativeDecoder.protocols.any{it.name=="Princeton"})
        assertTrue(NativeDecoder.protocols.any{it.name=="HT680"})
        assertTrue(NativeDecoder.protocols.any{it.name=="PPA"})
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("View supported protocols"))
        compose.onNodeWithText("View supported protocols").performClick()
        capture("05-protocols");compose.onNodeWithText("KAT RX · 172").assertExists()
    }
    @Test fun nativeCoreRecognizesSyntheticIqInsteadOfOnlyListingProtocols(){
        assertTrue(NativeDecoder.available)
        val captures=mutableListOf<Capture>();val engine=ReceivePipeline(RadioSettings(modulation="AM"),captures::add)
        val raw=princetonIq(0.0)
        for(start in raw.indices step 16384)engine.process(raw.copyOfRange(start,minOf(raw.size,start+16384)));engine.flush()
        assertTrue("Native RX did not identify format: ${captures.map{it.protocol}}",captures.any{it.protocol.split(" + ").contains("Princeton")&&it.recognition.startsWith("KAT RX")})
    }
    // A rotating RF carrier with nonzero receiver noise and DC bias, rather than constant-I DC steps.
    private fun princetonIq(offset:Double):ByteArray {
        val bytes=java.io.ByteArrayOutputStream();var sample=0L;val noise=java.util.Random(1901)
        fun segment(us:Int,on:Boolean){repeat(us*2){
            val phase=2*Math.PI*offset*sample++/2_000_000
            for(v in doubleArrayOf(kotlin.math.cos(phase),kotlin.math.sin(phase))){bytes.write((4+(noise.nextDouble()-.5)*12+(if(on)v*65 else 0.0)).toInt().toByte().toInt())}
        }}
        segment(30000,false)
        repeat(4){"101001011001011010010110".forEach{bit->segment(if(bit=='1')1170 else 390,true);segment(if(bit=='1')390 else 1170,false)};segment(390,true);segment(11700,false)}
        segment(100000,false)
        return bytes.toByteArray()
    }
    /** A virtual DoorHan remote that KAT's "Add manually" creates (serial 0x1234; not a real remote). */
    private val doorhan="""{"protocol":"KeeLoq (DoorHan)","serial":4660,"button":2,"counter":3,"crc_valid":true,"data":"B910EF112C480004","bits":64,"encoder_capable":true}"""
    /** Feed IQ as the HackRF sends it (2 MS/s, the waveform 500 kHz above the LO) through KAT's receiver. */
    private fun receiveBack(iq:ByteArray):List<Capture>{
        val heard=mutableListOf<Capture>()
        ReceivePipeline(RadioSettings(),500_000.0,heard::add).use{rx->
            val silence=ByteArray(160_000)
            for(block in listOf(silence,iq,silence,silence))for(start in block.indices step 16384)rx.process(block.copyOfRange(start,minOf(block.size,start+16384)))
            rx.flush()
        }
        return heard
    }
    @Test fun transmissionsAreReceivedBackThroughKatsReceiverOnDevice(){
        assertTrue(NativeDecoder.available)
        val captures=mutableListOf<Capture>()
        ReceivePipeline(RadioSettings(modulation="AM"),captures::add).use{rx->val raw=princetonIq(0.0);for(start in raw.indices step 16384)rx.process(raw.copyOfRange(start,minOf(raw.size,start+16384)));rx.flush()}
        val c=captures.first{it.protocol.split(" + ").contains("Princeton")}
        assertTrue("decode: ${c.decode}",c.decode.contains("\"protocol\":\"Princeton\""))
        val actions=NativeTx.actions(c.decode);assertTrue("$actions",actions.encodes&&actions.gate)
        for(action in listOf("replay","next")){
            val plan=NativeTx.plan(c,action);val iq=NativeTx.iq(plan)
            assertEquals(action,4*plan.air_us,iq.size.toLong());assertFalse(plan.fsk);assertNull("a fixed code keeps its capture",plan.sent)
            val heard=receiveBack(iq)
            assertTrue("$action: ${heard.map{it.protocol}}",heard.any{it.protocol.split(" + ").contains("Princeton")})
        }
    }
    @Test fun aRollingCodeAdvancesWithEveryPressOnDevice(){
        val remote=Capture(protocol="KeeLoq",frequency=433_920_000,modulation="AM",source="Test").withDecode(doorhan)
        val actions=NativeTx.actions(remote.decode);assertTrue("$actions",actions.encodes&&actions.gate&&actions.buttons.isNotEmpty())
        compose.runOnIdle{Hub.importCapture(remote)}
        val counters=mutableListOf<Int>()
        repeat(3){press->
            val c=Hub.captures.value.single{it.id==remote.id}
            val plan=NativeTx.plan(c,"next");assertNotNull("press ${press+1}",plan.sent);assertTrue(NativeTx.iq(plan).isNotEmpty())
            // What the radio service does once the transmission went out.
            Hub.transmitted(Hub.TxRequest(c.id,"the next code",c.frequency,plan))
            counters+=Hub.captures.value.single{it.id==remote.id}.counter.toInt(16)
        }
        assertTrue("$counters",counters[0]>3&&counters.zipWithNext().all{(a,b)->b>a})
        assertTrue(Hub.txMessage.value.startsWith("Sent the next code · counter"))
        val button=NativeTx.plan(Hub.captures.value.single{it.id==remote.id},"button",actions.buttons.first().code)
        assertEquals(actions.buttons.first().code,button.button)
    }
    /** On the device: the GPU-enabled native core loads, and the "Recover key" offer follows the
     * remote — two unknown KeeLoq presses ask for one more, three offer the search over them, and
     * a remote whose key is known is not offered. (The search itself, a 2^32 sweep, is not run.) */
    @Test fun recoverKeyOfferFollowsTheRemoteOnDevice(){
        assertTrue("the native core (with the GPU backend) must load",NativeDecoder.available)
        fun unknownKeeloq(id:String,data:String,button:Int)=Capture(id=id,protocol="KeeLoq (Unknown)",frequency=433_920_000,modulation="AM",source="Test")
            .withDecode("""{"protocol":"KeeLoq (Unknown)","serial":2655750,"button":$button,"data":"$data","bits":64,"crc_valid":false,"encoder_capable":false}""")
        val p1=unknownKeeloq("kr1","DF7BFFA867C11404",2)
        val p2=unknownKeeloq("kr2","08733BB167C11402",4)
        val p3=unknownKeeloq("kr3","5A21C90467C11402",4)
        // Two presses: not enough (a wrong key fits them too often) — the details ask for another.
        assertEquals(KeyRecovery.Offer.NeedMore("KeeLoq key",2,3),KeyRecovery.offer(p1,listOf(p1,p2)))
        // Three distinct presses of the same remote: the search is offered over them.
        val offer=KeyRecovery.offer(p1,listOf(p1,p2,p3))
        assertTrue("$offer",offer is KeyRecovery.Offer.Ready)
        offer as KeyRecovery.Offer.Ready
        assertEquals("keeloq",offer.candidate.kind)
        assertEquals(setOf("kr1","kr2","kr3"),offer.candidate.captureIds)
        assertEquals(3,offer.candidate.frames.size)
        // Heard by the phone, a capture is listed under its decoder's name; the decode has the rest.
        fun listed(c:Capture,name:String)=c.copy(protocol=name)
        assertTrue(KeyRecovery.offer(listed(p1,"KeeLoq"),listOf(p1,p2,p3).map{listed(it,"KeeLoq")}) is KeyRecovery.Offer.Ready)
        // A remote whose key is known (encoder-capable) is not offered.
        val known=Capture(protocol="KeeLoq",frequency=433_920_000,source="Test").withDecode(doorhan)
        assertTrue(KeyRecovery.offer(known,listOf(known)) is KeyRecovery.Offer.None)
    }
    /** A HiTag2 remote whose key KAT does not know (two presses of a synthetic Fiat V1 remote): its decode is
     * encoder-capable, since KAT's encoder can replay it, yet the details offer "Recover key" and Replay, not the car
     * commands. 1.45.0 and 1.46.0 never offered the search for Fiat V1, Fiat V2 or Renault V1. The same remote signed
     * with a key embedded in KAT gets the car commands and no offer. */
    @Test fun aHitag2RemoteWithoutItsKeyIsOfferedRecovery(){
        assertTrue("the native core must load",NativeDecoder.available)
        fun fiatV1(id:String,serial:Int,counter:Int,data:String,extra:String)=Capture(id=id,protocol="Fiat V1",frequency=433_920_000,modulation="AM",source="Test")
            .withDecode("""{"protocol":"Fiat V1","serial":$serial,"button":8,"counter":$counter,"data":"$data","bits":104,"crc_valid":true,"encoder_capable":true,"extra":"$extra"}""")
        val p1=fiatV1("hv1",0x5EED0F51,0x101,"15EED0F518407","7AB6FBBEE7")
        val p2=fiatV1("hv2",0x5EED0F51,0x102,"15EED0F51840B","7AB6FBBEEB")
        assertTrue(KeyRecovery.offer(p1,listOf(p1)) is KeyRecovery.Offer.NeedMore)
        val offer=KeyRecovery.offer(p1,listOf(p1,p2))
        assertTrue("$offer",offer is KeyRecovery.Offer.Ready)
        offer as KeyRecovery.Offer.Ready
        assertEquals("hitag2",offer.candidate.kind)
        assertEquals(setOf("hv1","hv2"),offer.candidate.captureIds)
        val tx=NativeTx.actions(p1.decode)
        assertTrue("$tx",!tx.encodes&&tx.buttons.isEmpty()&&!tx.key_known&&tx.rebuilds_replay)
        val known=fiatV1("hv3",0x5EED0F52,0x101,"15EED0F528406","4BFB62A21C")
        assertTrue(KeyRecovery.offer(known,listOf(known)) is KeyRecovery.Offer.None)
        val sendable=NativeTx.actions(known.decode)
        assertTrue("$sendable",sendable.encodes&&sendable.key_known&&sendable.buttons.size==4)
    }
    /** A key recovery the app's last process did not finish (a phone's GPU driver can close the app
     * where desktop GPUs do not) is reported at the next start; if the GPU was searching, key searches
     * move to the CPU until Settings turn it back on. Reported once. */
    @Test fun aKeyRecoveryTheAppDidNotFinishIsReported(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=ctx.getSharedPreferences("key_recovery",android.content.Context.MODE_PRIVATE)
        fun plant(kind:String,label:String,serial:String,engine:String,gpu:String)=prefs.edit().putString("running",
            """{"kind":"$kind","label":"$label","serial":"$serial","engine":"$engine","gpu":"$gpu","started":${System.currentTimeMillis()-1000}}""").commit()
        try{
            plant("hitag2","HiTag2 key","5EED0F51","GPU","Test GPU (Vulkan)")
            compose.runOnIdle{KeyRecovery.checkLastRun(ctx)}
            assertTrue(Hub.notice.value,Hub.notice.value.contains("HiTag2 key recovery of remote 5EED0F51 on the GPU (Test GPU (Vulkan))"))
            assertTrue(Hub.notice.value,Hub.notice.value.contains("now runs on the CPU"))
            assertFalse(KeyRecovery.gpuAllowed(ctx))
            assertTrue(KeyRecovery.gpuNote(ctx),KeyRecovery.gpuNote(ctx).startsWith("Off since a key recovery on the GPU closed the app"))
            compose.runOnIdle{Hub.notice.value="";KeyRecovery.checkLastRun(ctx)}
            assertEquals("reported once","",Hub.notice.value)
            // On the CPU: reported, and the GPU setting is left as it is.
            KeyRecovery.setGpuAllowed(ctx,true)
            plant("jlr","JLR car key","ABCD","CPU","")
            compose.runOnIdle{KeyRecovery.checkLastRun(ctx)}
            assertTrue(Hub.notice.value,Hub.notice.value.contains("closed during the JLR car key recovery of remote ABCD:"))
            assertTrue(KeyRecovery.gpuAllowed(ctx))
        }finally{prefs.edit().clear().commit();compose.runOnIdle{Hub.notice.value=""}}
    }
    /** A search the user cancels ends without a notice, leaves nothing running in the core (another
     * can start) and nothing for the next start to report. */
    @Test fun aCancelledKeyRecoveryEndsQuietly(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=ctx.getSharedPreferences("key_recovery",android.content.Context.MODE_PRIVATE)
        val frames=listOf("0123456711111111","0123456722222222","0123456733333333").map{NativeRecover.Frame("FAAC SLH",it,null,64)}
        val candidate=KeyRecovery.Candidate("faac","FAAC SLH seed","0123456",emptySet(),frames)
        try{
            var error:String?="not started"
            compose.runOnIdle{error=KeyRecovery.start(ctx,candidate)}
            assertNull(error)
            assertNotNull("kept while it runs",prefs.getString("running",null))
            compose.waitUntil(10000){KeyRecovery.running.value?.progressLine?.contains("%  ·  CPU")==true}
            KeyRecovery.cancel()
            compose.waitUntil(30000){KeyRecovery.running.value==null}
            assertEquals("",Hub.notice.value)
            assertNull(prefs.getString("running",null))
            assertTrue(Hub.logs.value.last(),Hub.logs.value.last().endsWith("Seed recovery cancelled."))
            // The core is free for the next search (once the cancelled one has stopped).
            var again:String?="not started"
            val until=System.currentTimeMillis()+10000
            while(System.currentTimeMillis()<until){compose.runOnIdle{again=KeyRecovery.start(ctx,candidate)};if(again==null)break;Thread.sleep(200)}
            assertNull(again)
            KeyRecovery.cancel()
            compose.waitUntil(30000){KeyRecovery.running.value==null}
        }finally{KeyRecovery.cancel();prefs.edit().clear().commit();compose.runOnIdle{Hub.notice.value=""}}
    }
    @Test fun transmitControlsFollowTheRemoteAndNeedAHackRf(){
        // Library groups and their individual rows load asynchronously on Dispatchers.IO.
        fun openFirstRecording(protocol: String) {
            val group = "protocol-group-$protocol"
            compose.waitUntil(5000) { compose.onAllNodesWithTag(group).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(group).assert(hasText(protocol)).performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithTag("capture-row").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("capture-row").onFirst().performClick()
        }
        val gate=Capture(protocol="KeeLoq",frequency=433_920_000,modulation="AM",source="Test",pulses=listOf(Pulse(true,400),Pulse(false,800))).withDecode(doorhan)
        compose.runOnIdle{Hub.importCapture(gate)}
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        openFirstRecording("KeeLoq")
        compose.onNodeWithText("Serial: 0001234",substring=true).assertExists()
        compose.onNodeWithText("Replay").assertExists();compose.onNodeWithText("Send next code").assertExists();compose.onNodeWithText("Send button…").assertExists()
        capture("10-transmit")
        assumeRadiosDisconnected()
        compose.onNodeWithText("Send next code").performScrollTo().performClick()
        compose.waitUntil(5000){Hub.notice.value.isNotBlank()}
        compose.onNodeWithText("No HackRF or Flipper Zero to transmit with.",substring=true).assertExists()
        compose.onNodeWithText("OK").performClick()
        assertFalse(Hub.status.value.transmitting);assertNull(Hub.pendingTx.get())
        compose.onNodeWithText("Close").performClick()
        // A car remote gets the car commands (desktop KAT's TX Lock … Panic).
        val car=Capture(protocol="Ford V0",frequency=315_000_000,modulation="FM",source="Test").withDecode("""{"protocol":"Ford V0","serial":1193046,"button":1,"counter":5,"crc_valid":true,"data":"0","bits":80,"encoder_capable":true}""")
        compose.runOnIdle{Hub.importCapture(car)}
        compose.onNodeWithText("All protocols").performClick()
        openFirstRecording("Ford V0")
        for(command in listOf("TX Lock","TX Unlock","TX Trunk","TX Panic"))compose.onNodeWithText(command).assertExists()
        compose.onNodeWithText("Send next code").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
    }
    @Test fun desktopDspRecognizesNoisyOffsetPrincetonOnAndroid(){
        for(offset in listOf(-250000.0,150000.0)){
            val captures=mutableListOf<Capture>()
            ReceivePipeline(RadioSettings(),captures::add).use{rx->
                val raw=princetonIq(offset);for(start in raw.indices step 16384)rx.process(raw.copyOfRange(start,minOf(raw.size,start+16384)));rx.flush()
            }
            val recognized=captures.firstOrNull{it.protocol.split(" + ").contains("Princeton")}
            assertNotNull("No Princeton at $offset Hz: ${captures.map{it.protocol}}",recognized)
            assertTrue(recognized!!.recognition.contains("KAT DSP"))
            val highs=recognized.pulses.filter{it.level}
            assertTrue(highs.size>=24)
            assertTrue(highs.count{kotlin.math.abs(it.duration_us-390)<=24||kotlin.math.abs(it.duration_us-1170)<=24}*100/highs.size>=95)
        }
    }
    @Test fun desktopLiveOffsetAndFobExportPreserveTheWholeWaveform(){
        val captures=mutableListOf<Capture>()
        ReceivePipeline(RadioSettings(),250000.0,captures::add).use{rx->
            val raw=princetonIq(225000.0)
            for(start in raw.indices step 32768)rx.process(raw.copyOfRange(start,minOf(raw.size,start+32768)))
            rx.flush()
        }
        val c=captures.first{it.protocol.split(" + ").contains("Princeton")}
        val fob=StateFormat.fob(c);val restored=StateFormat.importFob(fob)
        assertEquals(c.pulses,restored.pulses);assertEquals(c.modulation,restored.modulation)
        // The remote was 25 kHz below the tuned frequency: the .fob (which has no offset field) says where it was heard, and the import sends it there too.
        assertEquals(-25_000.0,c.offsetHz!!,2_000.0)
        assertEquals(c.heardFrequency,restored.frequency);assertEquals(c.heardFrequency,restored.heardFrequency)
        val root=com.google.gson.JsonParser.parseString(fob).asJsonObject
        assertEquals(c.pulses.size,root["capture"].asJsonObject["raw_pair_count"].asInt)
        assertTrue(c.pulses.size>=190)
        compose.runOnIdle{Hub.importCapture(c)}
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        // The library reads group headers and entries asynchronously on Dispatchers.IO.
        compose.waitUntil(10_000){compose.onAllNodesWithTag("protocol-group-Princeton").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithTag("protocol-group-Princeton").performClick()
        compose.waitUntil(10_000){compose.onAllNodesWithTag("capture-row").fetchSemanticsNodes().isNotEmpty()}
        compose.onAllNodesWithTag("capture-row").onFirst().performClick()
        compose.waitUntil(10_000){compose.onAllNodesWithText("KAT FOB").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText("KAT FOB").assertExists();capture("07-fob-export")
    }
    @Test fun protocolsGroupManySignalsAndKeepDateAndExportAccessible(){
        val stamp=java.time.Instant.parse("2026-11-11T12:00:00Z").toEpochMilli()
        compose.runOnIdle{
            repeat(80){Hub.importCapture(Capture(time=stamp+it*1000,protocol="Nexus / TFA TH",pulses=listOf(Pulse(true,500),Pulse(false,1000))))}
            Hub.importCapture(Capture(time=stamp,protocol="Princeton",pulses=listOf(Pulse(true,390),Pulse(false,1170))))
            Hub.importCapture(Capture(time=stamp,protocol="Unknown",pulses=listOf(Pulse(true,230),Pulse(false,450))))
        }
        compose.onNodeWithText("Signals",useUnmergedTree=true).performClick()
        waitFor(hasText("80 captures",substring=true))
        waitFor(hasTestTag("protocol-group-Nexus / TFA TH"))
        waitFor(hasTestTag("protocol-group-Princeton"));capture("08-protocol-groups")
        compose.onNodeWithTag("protocol-group-Nexus / TFA TH").performClick()
        waitFor(hasTestTag("capture-row"))
        compose.onNodeWithText("Princeton").assertDoesNotExist()
        capture("09-group-records")
        compose.onAllNodesWithTag("capture-row").onFirst().performClick()
        waitFor(hasText("Received: 11.11.2026.",substring=true))
        waitFor(hasText("KAT FOB"));compose.onNodeWithText("RAW SUB").assertExists();compose.onNodeWithText("JSON",substring=false).assertExists()
        compose.onNodeWithText("Close").performClick();compose.onNodeWithText("All protocols").performClick()
        compose.onNodeWithText("Search protocols").performTextInput("Princeton")
        compose.waitUntil(10_000){compose.onAllNodesWithTag("protocol-group-Nexus / TFA TH").fetchSemanticsNodes().isEmpty()}
        waitFor(hasTestTag("protocol-group-Princeton"))
    }
    @Test fun rtlSdrSettingsAreVisibleAndEditable(){
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("rtlsdr-settings"))
        compose.onNodeWithTag("rtlsdr-settings").assertIsDisplayed()
        compose.onNodeWithText("RTL-SDR sample rate: 2000000").assertExists()
        compose.onNodeWithText("Auto tuner gain (AGC)").assertExists()
    }
    @Test fun flipperSettingsOfferTheExternalRadioAndAProbe(){
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("flipper-settings"))
        compose.onNodeWithTag("flipper-settings").assertIsDisplayed()
        compose.onNodeWithText("Prefer external CC1101 over USB").assertExists()
        compose.onNodeWithText("Probe the Flipper").assertExists()
    }
    @Test fun nativeCoreRecognizesUnsignedCu8IqForRtlSdr(){
        assertTrue(NativeDecoder.available)
        val cs8=princetonIq(225000.0)
        val cu8=ByteArray(cs8.size){i->(cs8[i].toInt()+128).coerceIn(0,255).toByte()}
        val captures=mutableListOf<Capture>()
        ReceivePipeline(RadioSettings(modulation="AM"),250000.0,IqFormat.CU8,RadioKind.RTLSDR.label,captures::add).use{rx->
            for(start in cu8.indices step 16384)rx.process(cu8.copyOfRange(start,minOf(cu8.size,start+16384)))
            rx.flush()
        }
        val recognized=captures.firstOrNull{it.protocol.split(" + ").contains("Princeton")}
        assertNotNull("No CU8 Princeton decoded: ${captures.map{it.protocol}}",recognized)
        assertEquals("RTL-SDR",recognized!!.source)
    }
    /** The RTL-SDR driver (Rust) through the JNI bridge it uses on a phone, against a simulated R820T dongle; this debuggable app runs with CheckJNI. */
    @Test fun rtlSdrDriverRunsOverJniAgainstASimulatedR820t(){
        val dongle=FakeRtlDongle(tuner=0x34)
        val h=NativeRtlSdr.open(dongle,"Realtek","RTL2838UHIDIR","00000001")
        assertNotEquals(0L,h)
        try{
            assertEquals("Rafael Micro R820T",NativeRtlSdr.tunerName(h))
            assertEquals("Settings offer the driver's gains",RtlSdrUsb.R82XX_GAINS_TENTHS_DB,NativeRtlSdr.tunerGains(h).toList())
            dongle.ops.clear()
            NativeRtlSdr.configure(h,433_670_000,2_000_000,false,402,-12,false)
            assertTrue("No RX buffer reset",dongle.ops.any{!it.input&&it.block==1&&it.value==0x2148&&it.data==listOf<Byte>(0x10,0x02)})
            assertEquals("Bias-tee (GPIO 0) on",0,dongle.gpo and 1)
            NativeRtlSdr.setCenterFreq(h,314_750_000)
            NativeRtlSdr.resetBuffer(h)
            val outOfRange=runCatching{NativeRtlSdr.setCenterFreq(h,10_000_000)}.exceptionOrNull()
            assertTrue("$outOfRange",outOfRange is IllegalStateException&&outOfRange.message.orEmpty().contains("outside the RTL-SDR tuner range"))
            NativeRtlSdr.configure(h,433_670_000,2_400_000,true,0,0,true)
            assertEquals("Bias-tee (GPIO 0) off",1,dongle.gpo and 1)
        }finally{NativeRtlSdr.close(h)}
        assertEquals("Bias-tee left on after close",0,dongle.gpo and 1)
        assertEquals("Demodulator not powered down",listOf<Byte>(0x20),dongle.lastWrite(2,0x3000))
        assertTrue(runCatching{NativeRtlSdr.tunerName(h)}.exceptionOrNull() is IllegalStateException)
        NativeRtlSdr.close(h)
    }
    @Test fun rtlSdrBlogV4IsRecognizedOverJniAndTunesHf(){
        val dongle=FakeRtlDongle(tuner=0x74)
        val h=NativeRtlSdr.open(dongle,"RTLSDRBlog","Blog V4","00000001")
        try{
            assertEquals("Rafael Micro R828D (Blog V4)",NativeRtlSdr.tunerName(h))
            NativeRtlSdr.configure(h,433_670_000,2_000_000,true,402,0,false)
            NativeRtlSdr.setCenterFreq(h,10_000_000)
        }finally{NativeRtlSdr.close(h)}
    }
    /** A dongle that does not answer, or whose USB callback throws, fails the open with an error; the app goes on. */
    @Test fun rtlSdrOpenFailuresAreErrorsNotCrashes(){
        fun openError(d:FakeRtlDongle)=runCatching{NativeRtlSdr.open(d,"Realtek","RTL2838UHIDIR","")}.exceptionOrNull()
        val noTuner=openError(FakeRtlDongle(tuner=null))
        assertTrue("$noTuner",noTuner is IllegalStateException&&noTuner.message.orEmpty().contains("No supported tuner"))
        val silent=openError(FakeRtlDongle(tuner=0x34,fail=true))
        assertTrue("$silent",silent is IllegalStateException&&silent.message.orEmpty().contains("USB control"))
        val throwing=openError(FakeRtlDongle(tuner=0x34,throws=true))
        assertTrue("$throwing",throwing is IllegalStateException&&throwing.message.orEmpty().contains("JNI USB control"))
        val h=NativeRtlSdr.open(FakeRtlDongle(tuner=0x34),"Realtek","RTL2838UHIDIR","")
        NativeRtlSdr.close(h)
    }
}

/**
 * An RTL2832U as the RTL-SDR driver sees it over JNI (the model native/tests/rtlsdr_driver.rs uses):
 * its registers read 0 and take any write, GPO keeps what was written, the EEPROM forces neither
 * bias-tee nor direct sampling, and the tuner at I2C address [tuner] (0x34 R820T, 0x74 R828D)
 * answers the probe with 0x69 and reports its PLL locked. Nothing else on the I2C bus answers.
 */
private class FakeRtlDongle(val tuner:Int?,val fail:Boolean=false,val throws:Boolean=false):RtlUsbControl{
    data class Op(val input:Boolean,val block:Int,val value:Int,val data:List<Byte>)
    val ops:MutableList<Op> = java.util.Collections.synchronizedList(mutableListOf())
    @Volatile var gpo=0
    private var tunerRegister=-1
    override fun controlTransfer(requestType:Int,request:Int,value:Int,index:Int,data:ByteArray,length:Int,timeoutMs:Int):Int{
        if(throws)throw IllegalStateException("USB device detached")
        if(fail)return -1
        assertEquals(0,request);assertTrue(length in 0..data.size);assertTrue(timeoutMs>0)
        val input=requestType==0xC0
        assertTrue("Request type $requestType",input||requestType==0x40)
        val block=index shr 8
        when{
            block==6&&value==0xA0->{assertTrue("EEPROM writes only set the read address",input||length==1);if(input)data.fill(0x16,0,length)}
            block==6&&value==tuner->if(input)data.fill((if(length==1&&tunerRegister==0)0x69 else 0x02).toByte(),0,length) else if(length>0)tunerRegister=data[0].toInt() and 255
            block==6->return -1
            block==2&&value==0x3001->if(input)data[0]=gpo.toByte() else gpo=data[0].toInt() and 255
            input->data.fill(0,0,length)
        }
        ops.add(Op(input,block,value,data.take(length)))
        return length
    }
    override fun resetInterface()=!fail
    fun lastWrite(block:Int,value:Int)=ops.lastOrNull{!it.input&&it.block==block&&it.value==value}?.data
}
