package pl.unomaps

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/** Whether the sun is below the horizon, to within a few minutes (NOAA's simplified formulas). */
fun isNight(at: Instant, place: Point): Boolean {
    val time = at.atOffset(ZoneOffset.UTC)
    val minutes = time.hour * 60 + time.minute
    val year = 2 * PI / 365 * (time.dayOfYear - 1 + (time.hour - 12) / 24.0)
    val equationOfTime = 229.18 * (
        0.000075 + 0.001868 * cos(year) - 0.032077 * sin(year) -
            0.014615 * cos(2 * year) - 0.040849 * sin(2 * year)
        )
    val declination = 0.006918 - 0.399912 * cos(year) + 0.070257 * sin(year) - 0.006758 * cos(2 * year) +
        0.000907 * sin(2 * year) - 0.002697 * cos(3 * year) + 0.00148 * sin(3 * year)
    val hourAngle = Math.toRadians((minutes + equationOfTime + 4 * place.lon) / 4 - 180)
    val latitude = Math.toRadians(place.lat)
    val elevation = asin(sin(latitude) * sin(declination) + cos(latitude) * cos(declination) * cos(hourAngle))
    // -0.833 degrees: the top edge of the sun at the horizon, allowing for refraction.
    return Math.toDegrees(elevation) < -0.833
}
