package app.katmobile

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var context: Context
    private val saved = mutableListOf<() -> Unit>()
    private fun keep(store: String, key: String, reset: Boolean = false) {
        val prefs = context.getSharedPreferences(store,0)
        val value = prefs.getString(key,null)
        saved += { prefs.edit().putString(key,value).commit() }
        if (reset) prefs.edit().remove(key).commit()
    }
    @Before fun setup() {
        context = ui.activity.applicationContext
        check(context.packageName.endsWith(".qa"))
        keep("instrument","appearance")
        keep("kat_visual_style","finish")
        keep("workspace_layouts","HackRF/false/false",true)
        ui.activityRule.scenario.recreate()
    }
    @After fun restore() { saved.forEach { it() } }
    private fun open() = ui.onNodeWithContentDescription("Display and alerts").performClick()
    private fun press(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()

    @Test fun directMoveAndResize() {
        ui.onNodeWithText("v"+BuildConfig.VERSION_NAME.substringBefore('-')).assertIsDisplayed()
        val radio = ui.onNodeWithTag("card-Radio")
        val destination = ui.onNodeWithTag("card-Power")
        val dy = destination.fetchSemanticsNode().boundsInRoot.top - radio.fetchSemanticsNode().boundsInRoot.top
        radio.performTouchInput {
            val header = center.copy(y = 45f)
            down(header)
            advanceEventTime(800)
            moveTo(header)
            for (step in 1..20) moveTo(header.copy(y = header.y + (dy + 35f) * step / 20f), 20)
            up()
        }
        ui.waitForIdle()
        fun deck() = Workspace(context,"HackRF",false,false).deck
        Assert.assertEquals(Tile.Power,deck().order.first())
        ui.onNodeWithText("BATTERY / DISPLAY").assertIsDisplayed()
        ui.onNodeWithContentDescription("Resize Battery & saver card").performTouchInput {
            swipe(center, center.copy(y = center.y + 110f), 450)
        }
        ui.waitForIdle()
        Assert.assertTrue((deck().sizes[Tile.Power] ?: 100) > 100)
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("BATTERY / DISPLAY").assertIsDisplayed()
        open()
        press("Cards")
        press("Reset layout")
        ui.onNodeWithText("Reset").performClick()
        ui.onNodeWithText("Done").performClick()
        Assert.assertEquals(Deck.initial(false,false),deck())
    }

    @Test fun enlargedCardCornersStayAligned() {
        keep("workspace_layouts","Flipper/false/false")
        fun checkCards(tiles: List<Tile>) {
            for (tile in tiles) {
                val card = hasTestTag("card-" + tile.name)
                val handle = ui.onNodeWithContentDescription("Resize ${tile.title} card")
                val feed = if (ui.onAllNodesWithTag("receiver-feed").fetchSemanticsNodes().isEmpty()) "flipper-feed" else "receiver-feed"
                ui.onNodeWithTag(feed).performScrollToNode(card)
                handle.performScrollTo().assertIsDisplayed()
                val corner = handle.fetchSemanticsNode().boundsInRoot
                val surface = if (tile.hasFrame) {
                    (hasTestTag("live-frame") or hasTestTag("latest-reception")) and hasAnyAncestor(card)
                } else card
                val bounds = ui.onNode(surface).fetchSemanticsNode().boundsInRoot
                if (tile == Tile.Shortcuts)
                    Assert.assertEquals(tile.name, bounds.center.y, corner.center.y, 1f)
                else Assert.assertEquals(tile.name, bounds.bottom, corner.bottom, 0.5f)
                Assert.assertEquals(tile.name, bounds.right, corner.right, 0.5f)
            }
        }
        for (size in listOf(130, 140)) {
            for (receiver in listOf("HackRF", "Flipper")) {
                val work = Workspace(context,receiver,false,false)
                work.save(work.default.copy(sizes = work.default.order.associateWith { size }))
            }
            ui.activityRule.scenario.recreate()
            ui.onNodeWithContentDescription("HackRF",useUnmergedTree=true).performClick()
            checkCards(Deck.initial(false,false).order)
            ui.onNodeWithContentDescription("Flipper",useUnmergedTree=true).performClick()
            checkCards(Deck.initial(true,false).order - Tile.Review)
            ui.onNodeWithTag("flipper-feed").performScrollToIndex(0)
            ui.onNodeWithText("Bluetooth").performScrollTo().performClick()
            checkCards(listOf(Tile.Review))
            ui.onNodeWithTag("flipper-feed").performScrollToIndex(0)
            ui.onNodeWithText("USB cable").performScrollTo().performClick()
            ui.onNodeWithContentDescription("HackRF",useUnmergedTree=true).performClick()
        }
    }

    @Test fun signalColorsFitsAboveNavigation() {
        val visible = android.graphics.Rect()
        ui.runOnIdle { ui.activity.window.decorView.getWindowVisibleDisplayFrame(visible) }
        open()
        press("Look & feel")
        press("Fine tune")
        val button = ui.onNodeWithText("Signal colors").performScrollTo().assertIsDisplayed()
        val panel = ui.onNode(isDialog()).fetchSemanticsNode()
        Assert.assertTrue("Dialog taller than usable screen", panel.size.height <= visible.height())
        button.performTouchInput { click() }
        ui.onNodeWithText("Recognized").assertIsDisplayed()
        press("Unknown")
        press("Hex code")
        ui.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Close").performClick()
        ui.onNodeWithText("Signal colors").assertDoesNotExist()
    }

    @Test fun lowerCardHandlesResizeWithoutOpeningContent() {
        val feed = ui.onNodeWithTag("receiver-feed")
        for (tile in listOf(Tile.Shortcuts, Tile.Latest, Tile.History)) {
            feed.performScrollToNode(hasTestTag("card-" + tile.name))
            val handle = ui.onNodeWithContentDescription("Resize ${tile.title} card")
            handle.performScrollTo().performTouchInput { swipe(center, center.copy(y = center.y + 110f), 350) }
            ui.waitForIdle()
            Assert.assertTrue(tile.name, (Workspace(context,"HackRF",false,false).deck.sizes[tile] ?: 100) > 100)
            ui.onNode(isDialog()).assertDoesNotExist()
        }
        ui.onNodeWithText("View all").performScrollTo().performTouchInput { click() }
        ui.onNodeWithContentDescription("Signals").assertIsSelected()
    }

    @Test fun menuBottomControlsStayReachable() {
        val visible = android.graphics.Rect()
        ui.runOnIdle { ui.activity.window.decorView.getWindowVisibleDisplayFrame(visible) }
        fun checkDialog(label: String) {
            val panel = ui.onNode(isDialog()).fetchSemanticsNode()
            Assert.assertTrue("$label exceeds visible height", panel.size.height <= visible.height())
        }
        open()
        press("Cards")
        for (name in listOf("Visible cards","Shortcuts","Signal lists")) {
            ui.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick()
        }
        val limit = ui.onNode(hasText("Signals limit:",substring = true))
        limit.performScrollTo().assertIsDisplayed()
        checkDialog("Cards")
        limit.performTouchInput { click() }
        ui.onNodeWithText("500").assertIsDisplayed()
        ui.onNodeWithText(ConnectedRx.appearance(ui.activity).signals.toString()).performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        press("Alerts")
        ui.onNodeWithText("Test alert").performScrollTo().assertIsDisplayed()
        checkDialog("Alerts")
        ui.onNodeWithText("Done").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Settings",useUnmergedTree=true).performClick()
        val settings = ui.onNodeWithTag("settings-list")
        for (category in listOf("General","Display","Privacy","Storage","Other","All")) {
            settings.performScrollToIndex(0)
            ui.onNodeWithText(category).performScrollTo().performClick()
            settings.performScrollToNode(hasText("Save settings"))
            val bottom = ui.onNodeWithText("Import KAT config.ini / RAW / FOB").performScrollTo()
            bottom.assertIsDisplayed()
            Assert.assertTrue(category, bottom.fetchSemanticsNode().boundsInRoot.bottom <=
                ui.onNodeWithContentDescription("Settings").fetchSemanticsNode().boundsInRoot.top)
        }
        settings.performScrollToNode(hasText("View supported protocols"))
        press("View supported protocols")
        checkDialog("Protocols")
        ui.onNodeWithText("Close").assertIsDisplayed().performClick()
        settings.performScrollToNode(hasText("Backup & Restore Settings"))
        press("Backup & Restore Settings")
        checkDialog("Profiles")
        ui.onNodeWithText("Done").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("About",useUnmergedTree=true).performClick()
        press("Changes")
        checkDialog("Changes")
        ui.onNodeWithText("Close").assertIsDisplayed().performClick()
        press("Report a bug")
        checkDialog("Report")
        ui.onNodeWithText("Close").assertIsDisplayed().performClick()
    }

    @Test fun themedNavigation() {
        open()
        press("Look & feel")
        ui.onNodeWithTag("preview-Orbit").performScrollTo().performClick()
        ui.onNodeWithText("Done").performClick()
        for (tab in listOf("Flipper","Long RX","Signals","Archive","Settings","About","HackRF")) {
            ui.onNodeWithContentDescription(tab,useUnmergedTree=true).performClick()
            val nav = ui.onNodeWithContentDescription(tab).assertIsSelected().fetchSemanticsNode().boundsInRoot
            val visible = android.graphics.Rect()
            ui.runOnIdle { ui.activity.window.decorView.getWindowVisibleDisplayFrame(visible) }
            Assert.assertTrue("$tab navigation bar", nav.bottom <= visible.bottom)
            val scrollers = ui.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
            for (node in scrollers) {
                val area = node.boundsInRoot
                if (area.height > 0 && area.top < nav.top)
                    Assert.assertTrue("$tab content overlaps navigation", area.bottom <= nav.top + 1)
            }
            ui.onNodeWithText("v"+BuildConfig.VERSION_NAME.substringBefore('-')).assertIsDisplayed()
        }
    }
    @Test fun quickSwipeScrollsWithoutMovingCards() {
        val power = ui.onNodeWithTag("card-Power")
        val oldTop = power.fetchSemanticsNode().boundsInRoot.top
        power.performTouchInput {
            val header = center.copy(y = 45f)
            swipe(header, header.copy(y = -220f), 190)
        }
        ui.waitForIdle()
        Assert.assertTrue(power.fetchSemanticsNode().boundsInRoot.top < oldTop)
        Assert.assertEquals(Tile.Radio, Workspace(context,"HackRF",false,false).deck.order.first())
    }

    @Test fun focusAndGuard() {
        open()
        press("Focus")
        ui.onNodeWithText("Exit focus").assertIsDisplayed()
        ui.onNodeWithText("Touch lock").performClick()
        ui.onNodeWithText("Hold to unlock").performTouchInput { longClick() }
        ui.onNodeWithText("Hold to unlock").assertDoesNotExist()
        ui.onNodeWithText("Exit focus").performClick()
        ui.onNodeWithContentDescription("HackRF").assertExists()
    }

    @Test fun onePickerAndAlerts() {
        open()
        ui.onNodeWithText("Interface style").assertDoesNotExist()
        ui.onNodeWithText("Edit dashboard").assertDoesNotExist()
        press("Look & feel")
        for (name in studioThemes.map { it.name } + listOf("Original","Classic","Nightveil")) {
            ui.onNodeWithTag("preview-$name").performScrollTo().performClick()
            ui.onNodeWithTag("preview-$name").assertIsSelected()
            ui.onNodeWithText(name).assertIsDisplayed()
        }
        ui.onNodeWithTag("preview-Custom").performScrollTo().performClick()
        ui.onNodeWithText("Custom colors").assertIsDisplayed()
        press("Saved colors & sharing")
        ui.onNodeWithText("Share colors").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag("preview-Custom").assertIsSelected()
        ui.onNodeWithContentDescription("Back").performClick()
        press("Alerts")
        ui.onNodeWithText("Detection sound").assertExists()
        ui.onNodeWithText("Done").performClick()
        ui.onNodeWithContentDescription("Display and alerts").assertExists()
    }
}
