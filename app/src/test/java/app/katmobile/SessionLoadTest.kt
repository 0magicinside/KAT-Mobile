package app.katmobile

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch

/** The saved session is read off the main thread at start (Hub.startLoad): it held the first screen for seconds. */
class SessionLoadTest {
    private val gate=CountDownLatch(1)
    private val saved=Capture(id="saved",protocol="Saved",pulses=listOf(Pulse(true,400),Pulse(false,800)))
    private val live=Capture(id="live",protocol="Live",pulses=listOf(Pulse(true,600),Pulse(false,1200)))
    /** A read that ends when the test lets it. */
    private fun slowRead(state:Saved):()->Saved={gate.await();state}

    @Test fun whatArrivesWhileLoadingStaysAfterTheSavedCaptures()=runBlocking{
        Hub.restore(Saved())
        Hub.startLoad(slowRead(Saved(RadioSettings(frequency=315_000_000L),listOf(saved)))){null}
        assertTrue(Hub.loading.value)
        // Settings wait for the session: the file's would replace them.
        assertTrue(runCatching{Hub.configure(RadioSettings())}.isFailure)
        Hub.add(live)
        gate.countDown();Hub.awaitLoaded()
        assertFalse(Hub.loading.value)
        assertEquals(listOf("saved","live"),Hub.captures.value.map{it.id})
        assertEquals(315_000_000L,Hub.settings.value.frequency)
        Hub.restore(Saved())
    }

    @Test fun aRestoreWhileLoadingWinsOverTheFile()=runBlocking{
        Hub.restore(Saved())
        Hub.startLoad(slowRead(Saved(captures=listOf(saved)))){null}
        Hub.restore(Saved(captures=listOf(live)))
        gate.countDown();Hub.awaitLoaded()
        assertEquals(listOf("live"),Hub.captures.value.map{it.id})
        Hub.restore(Saved())
    }

    @Test fun anUnreadableSessionIsKeptAsideAndTheCapturesStay()=runBlocking{
        Hub.restore(Saved());Hub.notice.value=""
        var keptAside=false
        Hub.startLoad({gate.await();error("bad tag")}){keptAside=true;"session-unreadable-test.enc"}
        Hub.add(live)
        gate.countDown();Hub.awaitLoaded()
        assertTrue(keptAside)
        assertTrue(Hub.notice.value,Hub.notice.value.contains("kept as session-unreadable-test.enc"))
        assertEquals(listOf("live"),Hub.captures.value.map{it.id})
        Hub.restore(Saved());Hub.notice.value=""
    }
}
