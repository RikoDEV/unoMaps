package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    /** A position this many metres north of the start. */
    private fun north(metres: Double) = Pose(52.0 + metres / 111_320.0, 21.0, 0.0)
    private fun gone(pose: Pose) = (pose.lat - 52.0) * 111_320.0

    /** Fixes of a car at 20 m/s, coming at these times; the drawn way every 16 ms. */
    private fun drive(times: List<Long>): List<Double> {
        val motion = Motion()
        val due = times.toMutableList()
        return (0L..times.last() step 16).map { now ->
            while (due.isNotEmpty() && due.first() <= now) {
                motion.fix(north(due.removeAt(0) * 0.02), 20.0, emptyList(), now)
            }
            gone(motion.at(now)!!)
        }
    }

    @Test
    fun unevenFixesNeitherStopNorThrowTheCar() {
        val steps = drive(listOf(0, 1000, 1700, 3100, 3900, 5200, 6000)).zipWithNext { a, b -> b - a }
        // 0.32 m a frame at an even pace.
        assertTrue("stops or goes back: ${steps.min()}", steps.min() > 0.05)
        assertTrue("jumps: ${steps.max()}", steps.max() < 0.8)
    }

    @Test
    fun aChangeOfSpeedAloneDoesNotSetTheCarBack() {
        val motion = Motion()
        motion.fix(north(0.0), 20.0, emptyList(), 0)
        val before = gone(motion.at(900)!!)
        motion.fix(north(0.0), 19.0, emptyList(), 900)
        assertEquals(before, gone(motion.at(900)!!), 0.01)
        assertTrue(gone(motion.at(1000)!!) > before)
    }

    @Test
    fun itWaitsWhenNothingMoreComesAndStandsWithTheCar() {
        val motion = Motion()
        assertNull(motion.at(0))
        motion.fix(north(0.0), 20.0, emptyList(), 0)
        assertEquals(50.0, gone(motion.at(10_000)!!), 0.1)
        motion.fix(north(40.0), 0.0, emptyList(), 10_000)
        assertEquals(40.0, gone(motion.at(10_000 + SETTLED_MS)!!), 0.1)
    }

    @Test
    fun aLostSignalComingBackIsNotGlidedTo() {
        val motion = Motion()
        motion.fix(north(0.0), 0.0, emptyList(), 0)
        motion.fix(north(500.0), 0.0, emptyList(), 1000)
        assertEquals(500.0, gone(motion.at(1000)!!), 0.1)
    }
}
