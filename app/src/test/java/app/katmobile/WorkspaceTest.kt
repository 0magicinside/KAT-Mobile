package app.katmobile

import org.junit.Assert.*
import org.junit.Test

class WorkspaceTest {
    @Test fun roundTripAndGuardControls() {
        for (flipper in listOf(false,true)) for (focus in listOf(false,true)) {
            val base = Deck.initial(flipper, focus)
            val changed = base.move(Tile.Radio, 99).toggle(Tile.Latest).copy(sizes = mapOf(Tile.Latest to 120))
            assertEquals(Tile.Radio, changed.order.last())
            assertEquals(changed, changed.toggle(Tile.Radio))
            assertEquals(changed, Deck.decode(changed.encode(),base))
            val locked = changed.copy(locked=true)
            assertEquals(locked, locked.move(Tile.Radio,-1).toggle(Tile.Latest))
            assertEquals(base, Deck.decode("broken",base))
            assertEquals(base, Deck.decode(Deck.initial(!flipper,focus).encode(),base))
        }
    }
}
