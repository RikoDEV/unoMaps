package pl.unomaps

import android.app.Application
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapRuntimeOptions

private const val TILE_CACHE = 256L shl 20

class App : Application() {
    /** Held here, not by a screen, because navigation goes on with the screen closed. */
    val navigator by lazy { Navigator(this) }

    val offline by lazy { OfflineAreas(this) }

    val backups by lazy { Backups(this) }

    override fun onCreate() {
        super.onCreate()
        // Room for a city's worth of streets, so that where the user has been is drawn without the network. Before
        // anything touches the map library.
        DefaultMapRuntime.configure(MapRuntimeOptions.Standard) { maximumCacheSizeBytes = TILE_CACHE }
        Appearance.load(this)
        Answers.init(cacheDir.resolve("answers"))
        warmUp(this)
        Backend.init(this)
        Connection.init(this)
        PlaceWords.load(this)
        LocalRouter.init(this, offline.store.root(Held.Tiles), offline::routable)
        PlaceIndex.init(offline.store.root(Held.Places))
        offline.watch()
        offline.resume()
        backups.begin()
    }
}
