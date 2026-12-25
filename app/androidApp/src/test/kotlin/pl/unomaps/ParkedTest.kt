package pl.unomaps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkedTest {
    @Test
    fun wanderingInACarParkIsStillParked() {
        val standing = Standing().apply { reset(0) }
        standing.fix(Point(52.0, 21.0), 0)
        standing.fix(Point(52.0003, 21.0), PARKED_AFTER - 1_000)
        assertFalse(standing.parked(PARKED_AFTER - 1_000))
        assertTrue(standing.parked(PARKED_AFTER))
    }

    @Test
    fun drivingOnStartsTheCountAgain() {
        val standing = Standing().apply { reset(0) }
        standing.fix(Point(52.0, 21.0), 0)
        standing.fix(Point(52.002, 21.0), PARKED_AFTER - 1_000)
        assertFalse(standing.parked(PARKED_AFTER))
    }

    @Test
    fun noPositionAtAllIsStandingToo() {
        assertTrue(Standing().apply { reset(1_000) }.parked(1_000 + PARKED_AFTER))
    }
}
