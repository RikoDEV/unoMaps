package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetSettleTest {
    private fun to(height: Float, velocity: Float = 0f, canFull: Boolean = true, canClose: Boolean = true, large: Float? = 1500f) =
        settle(height, 800f, large, velocity, canFull, canClose, fling = 1000f, step = 100f)

    @Test
    fun letGoSlowlyItGoesToTheNearestHeight() {
        assertEquals(SheetRest.Small, to(900f))
        assertEquals(SheetRest.Full, to(1200f))
        assertEquals(SheetRest.Small, to(600f))
        assertEquals(SheetRest.Closed, to(400f))
        assertEquals(SheetRest.Full, to(950f, large = null))
    }

    @Test
    fun aFlickGoesOneHeightOn() {
        assertEquals(SheetRest.Full, to(850f, velocity = -2000f))
        assertEquals(SheetRest.Small, to(1400f, velocity = 2000f))
        assertEquals(SheetRest.Closed, to(780f, velocity = 2000f))
    }

    @Test
    fun itStaysWhereItCannotGo() {
        assertEquals(SheetRest.Small, to(100f, canClose = false))
        assertEquals(SheetRest.Small, to(1400f, velocity = -2000f, canFull = false))
    }
}
