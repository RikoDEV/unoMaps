package pl.unomaps

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComingMarkTest {
    private val car = Offset(500f, 1500f)
    private val free = Rect(50f, 300f, 950f, 2400f)
    private val pill = Rect(0f, 300f, 300f, 500f)
    private val card = Rect(0f, 300f, 1000f, 500f)

    private fun assertAt(x: Float, y: Float, held: Offset?) {
        assertEquals(x, held!!.x, 0.5f)
        assertEquals(y, held.y, 0.5f)
    }

    @Test
    fun whatIsInSightIsLeftToTheMap() {
        assertNull(heldAt(Offset(500f, 900f), car, free, card))
        // Beside the pill, not under it.
        assertNull(heldAt(Offset(600f, 400f), car, free, pill))
    }

    @Test
    fun whatIsOffTheMapWaitsAtItsEdge() {
        assertAt(500f, 300f, heldAt(Offset(500f, -9000f), car, free, pill))
        assertAt(950f, 1200f, heldAt(Offset(2300f, 300f), car, free, pill))
    }

    @Test
    fun whatIsUnderACardWaitsBelowIt() {
        assertAt(500f, 500f, heldAt(Offset(500f, 400f), car, free, card))
        assertAt(500f, 500f, heldAt(Offset(500f, -9000f), car, free, card))
    }

    @Test
    fun withTheCarOutOfSightThereIsNoTelling() = assertNull(heldAt(Offset(500f, -10f), Offset(500f, 5000f), free, card))

    @Test
    fun aMarkThatShowsIsNotShownTwice() {
        val open = Rect(0f, 0f, 1000f, 2000f)
        val small = Rect(30f, 300f, 500f, 500f)
        fun seen(x: Float, y: Float) = inSight(Offset(x, y), open, listOf(small, Rect.Zero), 20f)
        // Beside the card, just below it, half under it, and close to the edges of the screen.
        for ((x, y) in listOf(560f to 400f, 300f to 510f, 300f to 485f, 970f to 900f, 600f to 25f)) assertTrue("$x $y", seen(x, y))
        for ((x, y) in listOf(300f to 400f, 995f to 900f, 600f to -50f)) assertFalse("$x $y", seen(x, y))
    }
}
