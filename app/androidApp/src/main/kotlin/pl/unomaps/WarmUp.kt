package pl.unomaps

import android.content.Context
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import uniffi.unomaps_core.cellsIn

/** The files of settings, each read from disk the first time it is asked for, on whoever asks. */
private val SETTINGS = listOf("settings", "community", "map", "reviews", "trips", "trucks")

/**
 * What the first screen and the first request would otherwise wait for, got ready beside them: the settings, the map's
 * styles, the shared core's native library and the phone's TLS.
 */
fun warmUp(context: Context) {
    // Asking is enough: each is then read in the background.
    SETTINGS.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE) }
    thread(name = "warm") {
        warmStyles(context)
        // Loads the library and its bindings.
        cellsIn(0.0, 0.0, 0.0, 0.0)
        runCatching { SSLContext.getDefault().socketFactory }
    }
}
