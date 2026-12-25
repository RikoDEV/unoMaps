package pl.unomaps

/** Metres of wander that still count as standing: satellite positions drift in a car park. */
private const val WANDER = 100.0

/** Standing this long ends a drive. Longer than a red light, a level crossing or most jams that do not creep. */
const val PARKED_AFTER = 15 * 60_000L

/** Since when the car has been standing. */
class Standing {
    private var at: Point? = null
    private var since = 0L

    fun reset(now: Long) {
        at = null
        since = now
    }

    fun fix(where: Point, now: Long) {
        val last = at
        if (last == null || distanceMetres(last, where) > WANDER) {
            at = where
            since = now
        }
    }

    fun parked(now: Long): Boolean = now - since >= PARKED_AFTER
}
