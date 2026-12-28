package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReportsTest {
    @Test
    fun readsTheNodesAnswer() {
        val area = parseArea(
            """{"markers":[{"id":"m","kind":"jam","lat":52.0,"lon":21.0,"bearing":90.0,"road":null,"confirmed":false,
            "end":[52.01,21.0]}],
            "cameras":[{"id":"n5","red_light":false,"lat":52.1,"lon":21.0,"bearing":null,"limit":70}],
            "sections":[{"id":"r1","limit":100,"length":2000.0,"shape":[[52.0,21.0],[52.018,21.0]]}]}""",
        )
        assertEquals(listOf("jam", "camera"), area.spots.map { it.kind })
        assertNull(area.spots[1].bearing)
        assertEquals(70u, area.spots[1].limit)
        assertEquals(Point(52.01, 21.0), area.jams.single().second)
        assertEquals(2, area.sections.single().shape.size)
    }

    @Test
    fun ownServersReplaceTheBuiltInOnes() {
        assertEquals(listOf("a", "b"), addresses(" ", "a,b"))
        assertEquals(listOf("c", "d"), addresses("c\n d ,", "a"))
    }

    @Test
    fun aCameraTheAuthorityDoesNotListIsOnlyPossibleUntilDriversSeeIt() {
        fun camera(rest: String) = parseArea(
            """{"cameras":[{"id":"n5","red_light":false,"lat":52.1,"lon":21.0,"bearing":null,"limit":70$rest}]}""",
        ).spots.single().confirmed
        assertEquals(true, camera(""))
        assertEquals(false, camera(""","doubtful":true,"reports":0"""))
        assertEquals(true, camera(""","doubtful":true,"reports":2"""))
    }
}
