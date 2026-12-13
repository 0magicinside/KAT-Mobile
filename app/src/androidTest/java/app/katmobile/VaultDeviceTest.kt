package app.katmobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import java.io.File

class VaultDeviceTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val pin="391286"
    private fun waitFor(test:()->Boolean) = compose.waitUntil(30000,test)
    private fun text(label:String)=compose.onNodeWithText(label)
    private fun tap(label:String){
        if(label=="Set PIN" || label=="Save settings") text(label).assertIsDisplayed().performClick()
        else text(label).performScrollTo().performClick()
    }
    @Test fun footerRemainsVisible(){
        Assume.assumeTrue(ctx.packageName.endsWith(".cookie.qa"))
        waitFor{!Hub.loading.value}
        check(!AppLock.enabled)
        settings()
        tap("How it works")
        text("Hide details").assertExists()
        tap("Hide details")
        fun rect(tag:String)=compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
        waitFor { compose.onAllNodesWithTag("vault-cancel").fetchSemanticsNodes().isNotEmpty() }
        val cancel=rect("vault-cancel")
        val primary=rect("vault-primary")
        assertEquals(cancel.top,primary.top)
        assertEquals(cancel.bottom,primary.bottom)
        assertTrue(cancel.right < primary.left)
        text("Private notifications").performScrollTo().assertIsDisplayed()
        assertEquals(cancel,rect("vault-cancel"))
        assertEquals(primary,rect("vault-primary"))
        tap("Set PIN")
        text("Create PIN").assertExists()
        tap("Cancel")
        settings()
        compose.onNodeWithTag("vault-cancel").performClick()
        text("Set PIN").assertDoesNotExist()
        text("Security & Privacy").assertIsDisplayed()
        compose.onNodeWithTag("settings-list").assertIsDisplayed()
        assertFalse(AppLock.enabled)
    }
    private fun enter(value:String){
        for(d in value) compose.onNodeWithTag("pad-$d").performScrollTo().performClick()
    }
    private fun settings(){
        compose.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("Security & Privacy"))
        text("Security & Privacy").performClick()
    }
    private fun lock(){
        compose.onNodeWithContentDescription("Lock now").performClick()
        waitFor { AppLock.locked && !AppLock.busy }
        assertEquals("",AppLock.message)
        compose.onNodeWithContentDescription("Signals",useUnmergedTree=true).assertDoesNotExist()
    }
    // Two invocations separated by a real process stop. Use only the disposable preview.
    @Test fun beforeRestart(){
        Assume.assumeTrue(ctx.packageName.endsWith(".cookie.qa") && InstrumentationRegistry.getArguments().getString("restart")=="yes")
        waitFor{!Hub.loading.value}
        check(!AppLock.enabled)
        settings()
        tap("4 digits")
        tap("Set PIN")
        enter("4357");enter("4357")
        tap("I saved it · Enable lock")
        waitFor{AppLock.enabled && !AppLock.busy}
        compose.runOnIdle{Hub.importCapture(Capture(id="restart-case",protocol="UI check",pulses=listOf(Pulse(true,177))))}
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        waitFor{AppLock.locked && !AppLock.busy}
        assertEquals("",AppLock.message)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        for(i in 1..3){
            enter("8888")
            waitFor{!AppLock.busy && AppLock.attempts==i}
        }
        assertTrue(AppLock.waitSeconds()>0)
    }

    @Test fun afterRestart(){
        Assume.assumeTrue(ctx.packageName.endsWith(".cookie.qa") && InstrumentationRegistry.getArguments().getString("restart")=="yes")
        assertTrue(AppLock.locked)
        assertEquals(3,AppLock.attempts)
        assertNull(Hub.library)
        assertTrue(Hub.captures.value.isEmpty())
        assertTrue(compose.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        compose.waitUntil(40000){AppLock.waitSeconds()==0L}
        compose.waitUntil(3000){compose.onAllNodesWithText("Enter your PIN to unlock").fetchSemanticsNodes().isNotEmpty()}
        enter("4357")
        waitFor{!AppLock.locked && !Hub.loading.value}
        assertNotNull(Hub.library!!.get("restart-case"))
        compose.runOnIdle{AppLock.background(screenOff=true)}
        waitFor{AppLock.locked && !AppLock.busy}
        compose.runOnIdle{AppLock.foreground()}
        enter("4357")
        waitFor{!AppLock.locked && !Hub.loading.value}
        settings()
        enter("4357")
        waitFor{!AppLock.busy}
        tap("30s")
        tap("Save settings")
        assertEquals(30,AppLock.seconds)
        compose.runOnIdle { AppLock.background() }
        assertFalse(AppLock.locked)
        compose.runOnIdle { AppLock.foreground() }
        settings()
        enter("4357")
        waitFor{!AppLock.busy}
        tap("Disable lock")
        tap("Remove PIN")
        waitFor{!AppLock.enabled}
        assertNotNull(Hub.library!!.get("restart-case"))
    }

    @Test fun fullCycle(){
        Assume.assumeTrue(ctx.packageName.endsWith(".cookie.qa"))
        waitFor{!Hub.loading.value && !AppLock.busy}
        if(AppLock.locked){enter(pin);waitFor{!AppLock.locked}}
        check(!AppLock.enabled)
        val sample=Capture(protocol="QA test",pulses=listOf(Pulse(true,240)))
        compose.runOnIdle{Hub.importCapture(sample)}
        val prefs=ctx.getSharedPreferences("command_names",0)
        prefs.edit().putString("test","private-note").commit()
        val recording=File(ctx.getExternalFilesDir(null),"recordings/vault-test.bin")
        recording.parentFile!!.mkdirs()
        val original=PinEnvelope.random(600000)
        // Buffered synthetic data only. No radio, external source or transmit operation.
        val stream=recording.outputStream().buffered(1024*1024)
        stream.write(original)
        val service=RadioService()
        fun setField(name:String,value:Any) {
            RadioService::class.java.getDeclaredField(name).apply{isAccessible=true}.set(service,value)
        }
        setField("recordFile",recording)
        setField("recording",stream)
        setField("recorded",original.size.toLong())
        Hub.status.value=Hub.status.value.copy(recording=recording.name)
        settings()
        tap("Set PIN")
        enter(pin)
        enter(pin)
        waitFor{compose.onAllNodesWithText("Save this recovery code").fetchSemanticsNodes().isNotEmpty()}
        val recovery=compose.onNode(hasText("-",substring=true) and hasText("\n",substring=true))
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text.filter{it in "0123456789ABCDEF"}
        assertEquals(32,recovery.length)
        tap("I saved it · Enable lock")
        waitFor{AppLock.enabled && !AppLock.busy}
        compose.onNodeWithContentDescription("Lock now").performClick()
        waitFor{AppLock.locked && AppLock.busy}
        assertTrue(recording.isFile)
        compose.runOnIdle { service.onDestroy() }
        waitFor{AppLock.locked && !AppLock.busy}
        assertEquals("",AppLock.message)
        assertNull(Hub.library)
        assertFalse(ctx.getDatabasePath("signals.db").exists())
        assertTrue(ctx.getDatabasePath("signals.db.kat-vault-v1").isFile)
        assertFalse(recording.exists())
        assertFalse(prefs.contains("test"))
        val sealed=File(recording.path+".kat-vault-v1")
        val encrypted=sealed.readBytes()
        check(!original.contentEquals(encrypted))
        sealed.writeBytes(encrypted.copyOf(encrypted.size-1))
        enter(pin)
        waitFor{!AppLock.busy}
        assertTrue(AppLock.locked)
        assertTrue(AppLock.message.contains("incomplete"))
        assertFalse(recording.exists())
        sealed.writeBytes(encrypted)
        assertTrue(AppLock.incomplete)
        tap("Retry encryption")
        enter(pin)
        waitFor{!AppLock.busy && !AppLock.incomplete}
        assertTrue(AppLock.locked)
        assertFalse(recording.exists())
        enter("000000")
        waitFor{!AppLock.busy && AppLock.attempts==1}
        assertTrue(AppLock.locked)
        enter(pin)
        waitFor{!AppLock.locked && !Hub.loading.value}
        assertEquals(0,AppLock.attempts)
        assertEquals("private-note",prefs.getString("test",null))
        assertEquals("QA test",Hub.library!!.get(sample.id)?.protocol)
        assertArrayEquals(original,recording.readBytes())
        assertTrue(Hub.captures.value.any{it.id==sample.id})
        settings()
        enter(pin)
        waitFor{!AppLock.busy}
        tap("8 digits")
        tap("Change PIN")
        enter("78569421");enter("78569421")
        waitFor{AppLock.length==8 && !AppLock.busy}
        lock()
        enter("78569421")
        waitFor{!AppLock.locked && !Hub.loading.value}
        lock()
        tap("Use recovery code")
        compose.onNode(hasSetTextAction()).performTextInput(recovery)
        tap("Recover and remove PIN")
        waitFor{!AppLock.enabled && !Hub.loading.value}
        assertFalse(AppLock.recoverable)
        assertArrayEquals(original,recording.readBytes())
        assertEquals("QA test",Hub.library!!.get(sample.id)?.protocol)
        recording.delete()
        prefs.edit().remove("test").commit()
    }
}
