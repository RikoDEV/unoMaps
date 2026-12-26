package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionTest {
    @Test
    fun aShortGapInTheNetworkIsNotTold() {
        val reach = Reach()
        reach.network(there = false, proven = false, now = 0)
        assertNull(reach.trouble(OFF_AFTER - 1))
        assertEquals(Trouble.NoInternet, reach.trouble(OFF_AFTER))
        reach.network(there = true, proven = true, now = OFF_AFTER)
        assertNull(reach.trouble(OFF_AFTER))
        assertTrue(reach.unsure(OFF_AFTER))
    }

    @Test
    fun aServerIsGoneAfterMoreThanOneMiss() {
        val reach = Reach().apply { answered(0) }
        assertFalse(reach.unsure(HEARD_FOR - 1))
        assertTrue(reach.unsure(HEARD_FOR))
        reach.missed(0)
        assertNull(reach.trouble(SILENT_AFTER * 5))
        assertTrue(reach.unsure(0))
        reach.missed(2_000)
        assertNull(reach.trouble(2_000))
        assertEquals(SILENT_AFTER, reach.lookAgainAt())
        assertEquals(Trouble.NoServer, reach.trouble(SILENT_AFTER))
        reach.answered(SILENT_AFTER)
        assertNull(reach.trouble(SILENT_AFTER))
    }

    @Test
    fun withoutANetworkTheServerIsNotBlamed() {
        val reach = Reach()
        reach.network(there = false, proven = false, now = 0)
        reach.missed(1_000)
        reach.missed(20_000)
        assertEquals(Trouble.NoInternet, reach.trouble(20_000))
        reach.network(there = true, proven = true, now = 21_000)
        assertNull(reach.trouble(60_000))
    }

    @Test
    fun aNetworkThatLeadsNowhereIsNoInternet() {
        val reach = Reach()
        reach.network(there = true, proven = false, now = 0)
        reach.missed(0)
        reach.missed(SILENT_AFTER)
        assertEquals(Trouble.NoInternet, reach.trouble(SILENT_AFTER))
    }
}
