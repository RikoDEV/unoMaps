package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePlansTest {
    @Test fun everyVoivodeshipFitsOneDownload() {
        assertEquals(16, VOIVODESHIPS.size)
        VOIVODESHIPS.forEach { (name, box) -> assertTrue(name, tileCount(box) <= OFFLINE_TILES) }
    }

    @Test fun aCorridorCoversTheWholeLine() {
        // Warsaw to Gdańsk, with only its ends and one point between.
        val line = listOf(Point(52.23, 21.01), Point(53.1, 19.4), Point(54.35, 18.65))
        val pieces = corridor(line)
        assertTrue(pieces.size > 1)
        line.zipWithNext().forEach { (a, b) ->
            for (i in 0..100) {
                val at = Point(a.lat + (b.lat - a.lat) * i / 100, a.lon + (b.lon - a.lon) * i / 100)
                assertTrue("$at", pieces.any { at in it })
            }
        }
        assertEquals(emptyList<Box>(), corridor(emptyList()))
    }

    @Test fun aPlaceIsFrequentAfterThreeDrives() {
        val work = Point(52.2, 21.0)
        val once = Point(50.0, 19.9)
        assertEquals(listOf(work), frequentEnds(listOf(work, once, work, Point(52.201, 21.001))))
        assertEquals(emptyList<Point>(), frequentEnds(listOf(work, work)))
    }
}
