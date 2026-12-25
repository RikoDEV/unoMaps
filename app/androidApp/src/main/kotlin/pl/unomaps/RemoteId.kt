package pl.unomaps

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Where a drone says it is, from its Remote ID broadcast (ASTM F3411, Open Drone ID; layout follows
 * opendroneid-core-c). Parses untrusted radio data.
 *
 * The broadcast also carries the drone's serial number and where its pilot stands. Neither is read.
 */
object RemoteId {
    private const val SIZE = 25
    private const val APP_CODE = 0x0D

    data class Position(val lat: Double, val lon: Double)

    /** Bluetooth service data (UUID 0xFFFA) and Wi-Fi vendor element bodies: app code, counter, message(s). */
    fun fromAdvert(data: ByteArray): Position? =
        if (data.size < 2 + SIZE || data[0].toInt() != APP_CODE) null else decode(data.copyOfRange(2, data.size))

    /** One message, or a pack of them. */
    fun decode(bytes: ByteArray): Position? {
        if (bytes.size < 3) return null
        if (type(bytes) != 0xF) return if (bytes.size < SIZE) null else position(bytes)
        val size = bytes[1].toInt() and 0xFF
        val count = bytes[2].toInt() and 0xFF
        if (size != SIZE || count !in 1..9 || bytes.size < 3 + count * SIZE) return null
        return (0 until count).firstNotNullOfOrNull { position(bytes.copyOfRange(3 + it * SIZE, 3 + (it + 1) * SIZE)) }
    }

    private fun type(b: ByteArray) = (b[0].toInt() and 0xF0) shr 4

    private fun position(b: ByteArray): Position? {
        if (type(b) != 1) return null
        val little = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val lat = little.getInt(5) / 1e7
        val lon = little.getInt(9) / 1e7
        if ((lat == 0.0 && lon == 0.0) || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Position(lat, lon)
    }
}
