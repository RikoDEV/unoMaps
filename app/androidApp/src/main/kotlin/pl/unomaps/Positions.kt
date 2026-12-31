package pl.unomaps

import android.os.Looper
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.SystemClock
import com.stadiamaps.ferrostar.core.location.AndroidLocationProvider
import com.stadiamaps.ferrostar.core.location.NavigationLocationProviding
import java.util.concurrent.Executor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A fix vaguer than this, in metres, could be on any of several roads. */
const val VAGUE = 50f

/** Whether the car can be put on a road by this fix. */
fun precise(accuracy: Float?) = accuracy == null || accuracy <= VAGUE

/**
 * Positions good enough to drive by. Android's fused source has to be asked for them: left to itself it saves the
 * battery and goes by Wi-Fi and masts, a hundred metres off, with GPS never turned on.
 */
@SuppressLint("MissingPermission")
fun LocationManager.precisely(every: Long, on: Executor, listener: LocationListener) {
    if (Build.VERSION.SDK_INT >= 31 && hasProvider(LocationManager.FUSED_PROVIDER)) {
        val request = LocationRequest.Builder(every).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, on, listener)
    } else if (Build.VERSION.SDK_INT >= 30) {
        requestLocationUpdates(LocationManager.GPS_PROVIDER, every, 0f, on, listener)
    } else {
        // Android 10 takes no executor; the thread it is told on is the one everyone here asks for.
        requestLocationUpdates(LocationManager.GPS_PROVIDER, every, 0f, listener, Looper.getMainLooper())
    }
}

/** Where the phone was at most `within` milliseconds ago, if anything has asked for its position since. */
@SuppressLint("MissingPermission")
fun LocationManager.recent(within: Long): Location? {
    val fused = Build.VERSION.SDK_INT >= 31 && hasProvider(LocationManager.FUSED_PROVIDER)
    return getLastKnownLocation(if (fused) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER)
        ?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < within * 1_000_000 }
}

/** The library's own source of positions, but for asking for precise ones along a route. */
class Positions(private val context: Context) : NavigationLocationProviding {
    private val library = AndroidLocationProvider(context)

    override suspend fun lastLocation(): Location? = library.lastLocation()

    override fun locationUpdates(intervalMillis: Long): Flow<Location> = callbackFlow {
        val manager = context.getSystemService(LocationManager::class.java)
        val listener = LocationListener { trySend(it) }
        library.lastLocation()?.let { trySend(it) }
        manager.precisely(intervalMillis, context.mainExecutor, listener)
        awaitClose { manager.removeUpdates(listener) }
    }
}
