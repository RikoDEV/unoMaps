package pl.unomaps

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
