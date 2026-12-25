package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class RemoteIdTest {
    private fun location(lat: Double, lon: Double) = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN)
        .put(0, 0x12).putInt(5, (lat * 1e7).toInt()).putInt(9, (lon * 1e7).toInt()).array()

    private fun advert(body: ByteArray) = byteArrayOf(0x0D, 7) + body

    @Test
    fun readsThePositionAloneOrFromAPack() {
        val here = RemoteId.Position(52.2297, 21.0122)
        assertEquals(here, RemoteId.fromAdvert(advert(location(52.2297, 21.0122))))
        val serial = ByteArray(25).also { it[0] = 0x02 }
        val pack = byteArrayOf(0xF2.toByte(), 25, 2) + serial + location(52.2297, 21.0122)
        assertEquals(here, RemoteId.fromAdvert(advert(pack)))
    }

    @Test
    fun knowsNothingOfMessagesWithoutAPosition() {
        assertNull(RemoteId.fromAdvert(advert(ByteArray(25))))
        assertNull(RemoteId.fromAdvert(advert(location(0.0, 0.0))))
        assertNull(RemoteId.fromAdvert(byteArrayOf(0x0D, 1, 2)))
    }

    @Test
    fun survivesAnything() {
        val random = Random(1)
        repeat(200_000) {
            val bytes = random.nextBytes(random.nextInt(0, 260))
            if (bytes.size > 3 && it % 2 == 0) {
                bytes[0] = 0x0D
                bytes[2] = 0xF2.toByte()
                bytes[3] = 25
            }
            RemoteId.fromAdvert(bytes)
            RemoteId.decode(bytes)
        }
    }
}
