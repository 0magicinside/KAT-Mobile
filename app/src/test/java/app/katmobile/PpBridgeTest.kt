package app.katmobile

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PpBridgeTest {

    /**
     * Faithful simulation of `pp_bridge_app.c` enforcing its exact C limits:
     * - `char* argv[8]` in `pp_dispatch_line` (1 command + max 7 arguments)
     * - `PP_LINE_BUF_CAP = 1024`
     * - `PP_MAX_TX_PULSES = 4096`
     * - Interleaved `P ...` and `R ...` lines during RX
     */
    private class FakePpBridgeFlipper(private val bridgeAppOpen:Boolean=true):FlipperSerial {
        private val rxToHost=ByteQueue()
        private val cmdBuf=ByteArrayOutputStream()
        private var inSession=false
        private var rxActive=false
        private var currentFreq=0L
        private val ramTxPulses=ArrayList<Int>()
        private var uploadBytes=ByteArrayOutputStream()
        val commandsSeen=ArrayList<String>()
        val committedRamPulses=ArrayList<Int>()
        var lastUploadedSub=""
        var closed=false

        init {
            sendHost("Welcome to Flipper Zero!\r\n>: ")
        }

        fun sendHost(text:String){
            val b=text.toByteArray(Charsets.UTF_8)
            rxToHost.put(b,b.size)
        }

        override fun read(buf:ByteArray,timeoutMs:Int):Int=rxToHost.read(buf,timeoutMs)

        @Synchronized override fun write(data:ByteArray,length:Int):Int {
            if(closed)return -1
            for(i in 0 until length){
                val c=data[i].toInt() and 0xFF
                if(c==0x03){
                    inSession=false;rxActive=false;cmdBuf.reset()
                    sendHost("\r\n>: ")
                }else if(c=='\r'.code||c=='\n'.code){
                    val line=cmdBuf.toString("UTF-8").trim()
                    cmdBuf.reset()
                    if(line.isEmpty()){
                        if(!inSession)sendHost("\r\n>: ")
                    }else{
                        handleLine(line)
                    }
                }else{
                    cmdBuf.write(c)
                    // Enforce `PP_LINE_BUF_CAP = 1024` exactly like pp_bridge_app.c line 1358!
                    assertTrue("Line exceeded PP_LINE_BUF_CAP (1024): ${cmdBuf.size()}",cmdBuf.size()<1024)
                }
            }
            return length
        }

        private fun handleLine(line:String){
            commandsSeen.add(line)
            if(!inSession){
                if(line=="pp_bridge session"){
                    if(bridgeAppOpen){
                        inSession=true
                        sendHost("pp_bridge session\r\nOK SESSION 2\r\n")
                    }else{
                        sendHost("pp_bridge session\r\npp_bridge: command not found\r\n>: ")
                    }
                }else{
                    sendHost("\r\n>: ")
                }
                return
            }
            val tokens=line.split(Regex("\\s+")).filter{it.isNotEmpty()}
            // Enforce `char* argv[8]` in `pp_dispatch_line`!
            assertTrue("Command had ${tokens.size} tokens (> argv[8]): $line",tokens.size<=8)
            when(tokens[0]){
                "PING" -> sendHost("PONG pp_bridge 2 ks=furi\r\n")
                "QUIT" -> { inSession=false; rxActive=false; sendHost("OK BYE\r\n") }
                "RX_START" -> {
                    currentFreq=tokens[1].toLong()
                    rxActive=true
                    sendHost("OK RX $currentFreq ${tokens[3]} ${tokens[2]}\r\n")
                }
                "RX_TUNE" -> {
                    // Simulate buffered P and R lines arriving right BEFORE `OK TUNE`!
                    sendHost("P 390 -1170 . 1170 -390\r\nR -725\r\n")
                    currentFreq=tokens[1].toLong()
                    sendHost("OK TUNE $currentFreq\r\n")
                }
                "RX_STOP" -> { rxActive=false; sendHost("OK RX_STOP\r\n") }
                "TX_BEGIN" -> { ramTxPulses.clear(); sendHost("OK TX_READY\r\n") }
                "TX_DATA" -> {
                    for(i in 1 until tokens.size){
                        assertTrue("RAM TX overflow > 4096",ramTxPulses.size<4096)
                        ramTxPulses.add(tokens[i].toInt())
                    }
                    sendHost("OK TX_CHUNK ${ramTxPulses.size}\r\n")
                }
                "TX_COMMIT" -> {
                    committedRamPulses.clear(); committedRamPulses.addAll(ramTxPulses)
                    sendHost("OK TX_DONE ${ramTxPulses.size} 1\r\n")
                }
                "UPLOAD_BEGIN" -> { uploadBytes=ByteArrayOutputStream(); sendHost("OK UPLOAD_READY\r\n") }
                "UPLOAD_HEX" -> {
                    val hex=tokens[1]
                    assertTrue("UPLOAD_HEX chunk > 512 bytes",hex.length<=1024&&hex.length%2==0)
                    for(i in hex.indices step 2){
                        uploadBytes.write(hex.substring(i,i+2).toInt(16))
                    }
                    sendHost("OK UPLOAD_CHUNK ${uploadBytes.size()}\r\n")
                }
                "TX_FILE_TMP" -> {
                    lastUploadedSub=uploadBytes.toString("UTF-8")
                    sendHost("OK TX_DONE file ${tokens[1]}\r\n")
                }
                else -> sendHost("ERR Unknown cmd: ${tokens[0]}\r\n")
            }
        }

        override fun close(){ closed=true; rxToHost.close() }
    }

    @Test fun sessionHandshakeFailsClearlyWhenBridgeAppIsNotOpen(){
        val fake=FakePpBridgeFlipper(bridgeAppOpen=false)
        PpBridgeSession(fake).use{session->
            val ex=runCatching{session.openSession()}.exceptionOrNull()
            assertNotNull(ex)
            assertTrue("Expected clear hint to open FAP, got: ${ex!!.message}",ex.message!!.contains("ProtoPirate Bridge",ignoreCase=true))
        }
    }

    @Test fun rxStartStreamsPulsesOverrunsRssiAndInterleavedRetune(){
        val fake=FakePpBridgeFlipper()
        PpBridgeSession(fake).use{session->
            assertEquals(2,session.openSession())
            assertTrue(session.ping().startsWith("PONG pp_bridge 2"))
            assertEquals(433_920_000L,session.startRx(433_920_000L,false,FlipperPreset.FM476))

            val pulsesCollected=ArrayList<Int>()
            var sawOverrun=false
            val rssiSeen=ArrayList<Float>()
            val stop=AtomicBoolean(false)
            val rxReady=CountDownLatch(1)
            val streamErr=AtomicReference<Throwable?>(null)

            val rxThread=Thread{
                try{
                    session.streamRx(
                        shouldStop={stop.get()},
                        onPulses={p,ov->synchronized(pulsesCollected){pulsesCollected.addAll(p.toList())};if(ov)sawOverrun=true},
                        onRssi={r->synchronized(rssiSeen){rssiSeen.add(r)}},
                        onStarted={rxReady.countDown()}
                    )
                }catch(t:Throwable){streamErr.set(t)}
            }.apply{start()}

            assertTrue("RX thread did not start in time",rxReady.await(2,TimeUnit.SECONDS))
            // Push live pulses and RSSI from Flipper while RX streams
            fake.sendHost("P 400 -800 400 -800\r\nR -845\r\n")
            // Trigger concurrent RX_TUNE (simulating Hopper thread!) which interleaves P/R before OK TUNE
            val newFreq=session.tuneRx(868_350_000L)
            assertEquals(868_350_000L,newFreq)
            Thread.sleep(80)
            stop.set(true)
            rxThread.join(2000)

            assertNull("Unexpected RX stream error: ${streamErr.get()}",streamErr.get())
            assertTrue(sawOverrun)
            assertEquals(listOf(400,-800,400,-800,390,-1170,1170,-390),pulsesCollected)
            assertEquals(listOf(-84.5f,-72.5f),rssiSeen)
            session.stopRx()
        }
        assertTrue(fake.commandsSeen.any{it=="RX_START 433920000 0 FM476"})
        assertTrue(fake.commandsSeen.any{it=="RX_TUNE 868350000"})
        assertTrue(fake.commandsSeen.any{it=="QUIT"})
    }

    @Test fun ramTransmitRespectsArgv8LimitOfSevenPulsesPerTxDataLine(){
        val fake=FakePpBridgeFlipper()
        val pulses=IntArray(25){i->if(i%2==0)400 else -800}
        PpBridgeSession(fake).use{session->
            session.openSession()
            session.transmitPulses(433_920_000L,true,2,FlipperPreset.FM238,pulses)
        }
        assertArrayEquals(pulses,fake.committedRamPulses.toIntArray())
        val txDataCmds=fake.commandsSeen.filter{it.startsWith("TX_DATA ")}
        assertEquals(4,txDataCmds.size) // 7 + 7 + 7 + 4 = 25
        assertTrue(txDataCmds.all{it.split(' ').size<=8})
        assertTrue(fake.commandsSeen.any{it=="TX_BEGIN 433920000 1 2 FM238"})
    }

    @Test fun longTransmitOver4096PulsesFallsBackToHexSubUploadAndRespectsLineCap(){
        val fake=FakePpBridgeFlipper()
        val pulses=IntArray(5000){i->if(i%2==0)350 else -700}
        PpBridgeSession(fake).use{session->
            session.openSession()
            session.transmitPulses(868_350_000L,false,1,FlipperPreset.FM476,pulses)
        }
        assertTrue(fake.commandsSeen.any{it=="UPLOAD_BEGIN txsub"})
        assertTrue(fake.commandsSeen.any{it=="TX_FILE_TMP 1 0"})
        assertTrue(fake.lastUploadedSub.contains("Frequency: 868350000"))
        assertTrue(fake.lastUploadedSub.contains("Preset: FuriHalSubGhzPreset2FSKDev476Async"))
        assertTrue(fake.lastUploadedSub.contains("Protocol: RAW"))
        val parsed=StateFormat.importRawSub(fake.lastUploadedSub)
        assertEquals(5000,parsed.pulses.size)
        assertEquals("FM",parsed.modulation)
    }

    @Test fun customPresetValidationMatchesBridgeCImplementation(){
        // Valid: 1 register pair (02 0D) + terminator (00 00) + 8-byte PA table = 12 bytes = 24 hex chars
        val valid="020D0000C000000000000000"
        assertTrue(PpBridgeWire.isValidCustomPresetHex(valid))
        // Invalid: missing 00 00 terminator
        assertFalse(PpBridgeWire.isValidCustomPresetHex("020D1122C000000000000000"))
        // Invalid: trailing bytes after 8-byte PA table
        assertFalse(PpBridgeWire.isValidCustomPresetHex("020D0000C000000000000000AA"))
        // Invalid: non-hex
        assertFalse(PpBridgeWire.isValidCustomPresetHex("020Z0000C000000000000000"))
    }

    @Test fun byteQueuePreservesAllBytesAcrossPartialReadsAndWakesOnClose(){
        val q=ByteQueue()
        q.put("hello ".toByteArray(),6)
        q.put("world!".toByteArray(),6)
        val a=ByteArray(4)
        assertEquals(4,q.read(a,100))
        assertEquals("hell",String(a))
        val b=ByteArray(16)
        assertEquals(8,q.read(b,100))
        assertEquals("o world!",String(b,0,8))
        q.close()
        assertEquals(-1,q.read(b,100))
    }

    @Test fun txPresetMappingAndFlipperUsbIdsWork(){
        assertEquals(FlipperPreset.AM650,FlipperPreset.fromTxPlan(TxPlan(fsk=false)))
        assertEquals(FlipperPreset.AM270,FlipperPreset.fromTxPlan(TxPlan(fsk=false,preset="FuriHalSubGhzPresetOok270Async")))
        assertEquals(FlipperPreset.FM238,FlipperPreset.fromTxPlan(TxPlan(fsk=true,deviation_hz=2380.0)))
        assertEquals(FlipperPreset.FM12K,FlipperPreset.fromTxPlan(TxPlan(fsk=true,deviation_hz=12000.0)))
        assertEquals(FlipperPreset.FM476,FlipperPreset.fromTxPlan(TxPlan(fsk=true,deviation_hz=47607.0)))
        assertTrue(FlipperUsb.supported(0x0483,0x5740,null,null))
        assertTrue(FlipperUsb.supported(0x0000,0x0000,"Flipper Devices Inc.","Flipper Test"))
        assertFalse(FlipperUsb.supported(0x0bda,0x2838,"Realtek","RTL2838UHIDIR"))
    }
}
