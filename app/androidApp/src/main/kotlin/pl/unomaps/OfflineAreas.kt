package pl.unomaps

import android.content.Context
import android.text.format.DateUtils
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.offline.DownloadProgress
import org.maplibre.compose.offline.DownloadStatus
import org.maplibre.compose.offline.OfflinePack
import org.maplibre.compose.offline.OfflinePackDefinition
import org.maplibre.compose.offline.OfflineStorage
import org.maplibre.compose.offline.OfflineStorageState
import org.maplibre.compose.offline.offlineStorage
import org.maplibre.spatialk.geojson.BoundingBox
import uniffi.unomaps_core.cellsIn

/** The shares of a download's progress bar: the warnings, the router's tiles, the places, then the map for the rest. */
private const val WARNINGS_SHARE = 0.05f
private const val ROUTES_SHARE = 0.45f
private const val PLACES_SHARE = 0.1f

/**
 * Downloads, renews and deletes the areas kept for driving without a connection. An area is the map, held by the map
 * library, and the road's warnings, held by [OfflineStore]; it is whole only when both are.
 */
class OfflineAreas(private val app: Context) {
    val store = OfflineStore(File(app.filesDir, "offline"))
    private val scope = MainScope()
    private val jobs = HashMap<String, Job>()

    var regions by mutableStateOf(store.regions())
        private set

    /** How far each download under way has come, from 0 to 1. */
    var progress by mutableStateOf<Map<String, Float>>(emptyMap())
        private set

    /** The areas whose last download could not be finished. */
    var failed by mutableStateOf<Set<String>>(emptySet())
        private set

    private var checked: Pair<List<Region>, List<Region>>? = null

    /** Where the phone routes as well as the server: areas with every tile there, that are not old nor being renewed. */
    fun routable(): List<Box> {
        val now = regions
        // The files are looked at once for each change of the areas, not for each question.
        val whole = checked?.takeIf { it.first === now }?.second ?: now.filter { region ->
            region.saved > 0 && region.tiles.isNotEmpty() &&
                region.tiles.all { store.file(Held.Tiles, it)?.isFile == true }
        }.also { checked = now to it }
        val since = System.currentTimeMillis() - OLD_DAYS * DateUtils.DAY_IN_MILLIS
        return whole.filter { it.saved > since && it.id !in progress && it.id !in failed }.map { it.box }
    }

    /** The map's address the areas answer to; null to draw from the map server's newest. */
    var pin by mutableStateOf(store.pin)
        private set

    fun download(name: String, box: Box) {
        val region = Region(
            UUID.randomUUID().toString(), name, box, cellsIn(box.south, box.west, box.north, box.east),
        )
        keep(region)
        fetch(region)
    }

    fun delete(region: Region) {
        jobs.remove(region.id)?.cancel()
        LocalRouter.changed()
        PlaceIndex.changed()
        fetching -= region.id
        store.delete(region.id, fetching.values.flatten().toSet())
        regions = store.regions()
        progress -= region.id
        failed -= region.id
        if (regions.isEmpty()) hold(null)
        scope.launch { removePacks { it.first == region.id } }
    }

    /** Goes on with a download that failed. */
    fun retry(region: Region) {
        fetch(region)
    }

    /**
     * Takes the newest map and warnings, for every area: they share one map address. The old map stays in use until every
     * area has the new one, so that losing the connection half way loses nothing.
     */
    fun update() {
        scope.launch {
            val template = try {
                withContext(Dispatchers.IO) { newest() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unreachable: Exception) {
                Log.w("unoMaps", "no newer map to take", unreachable)
                failed = regions.map { it.id }.toSet()
                return@launch
            }
            val all = regions.map { fetch(it, template) }
            all.joinAll()
            // One that failed or was deleted on the way: the old address goes on being drawn.
            if (regions.isEmpty() || failed.isNotEmpty()) return@launch
            hold(template)
            val url = "file://${withContext(Dispatchers.IO) { styleFile(template) }.absolutePath}"
            removePacks { it.second != url }
        }
    }

    /** At the app's start: goes on with what was cut short, and lets go of a map address the server has dropped. */
    fun resume() {
        if (regions.isEmpty()) return
        scope.launch {
            val gone = pin?.let { dropped(it) } == true
            if (gone) {
                // Until the areas are had again, draw from whatever the server has.
                hold(null)
                update()
            } else {
                regions.filter { it.saved == 0L }.forEach { fetch(it) }
            }
        }
    }

    private fun keep(region: Region) {
        store.save(region)
        regions = store.regions()
    }

    private fun hold(template: String?) {
        store.pin = template
        pin = template
    }

    private fun fetch(region: Region, template: String? = null): Job {
        jobs.remove(region.id)?.cancel()
        failed -= region.id
        progress += region.id to 0f
        return scope.launch {
            try {
                warnings(region)
                val routes = files(region, Held.Tiles, WARNINGS_SHARE, ROUTES_SHARE)
                val places = files(region, Held.Places, WARNINGS_SHARE + ROUTES_SHARE, PLACES_SHARE)
                // The first area takes the newest address and holds it at once.
                val from = template ?: pin ?: withContext(Dispatchers.IO) { newest() }.also(::hold)
                val mapBytes = map(region, from)
                keep(
                    region.copy(
                        saved = System.currentTimeMillis(),
                        bytes = mapBytes + routes.sumOf { it.second } + withContext(Dispatchers.IO) {
                            store.size(region.id) + places.sumOf { (name, size) ->
                                size + indexFile(store.file(Held.Places, name)!!).length()
                            }
                        },
                        tiles = routes.map { it.first },
                        places = places.map { it.first },
                    ),
                )
                fetching -= region.id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (broken: Exception) {
                Log.w("unoMaps", "area not downloaded", broken)
                failed += region.id
            }
            progress -= region.id
        }.also { jobs[region.id] = it }
    }

    /** Cameras, section control and truck limits, from a node. Without one there is no whole area. */
    private suspend fun warnings(region: Region) {
        val asked = region.cells.chunked(CELLS_ASKED)
        asked.forEachIndexed { n, cells ->
            val list = cells.joinToString(",")
            val none: suspend () -> String = { throw IOException("no node") }
            val cameras = Backend.ask("/v1/cells?c=$list", direct = none)
            val limits = Backend.ask("/v1/restrictions?c=$list", direct = none)
            withContext(Dispatchers.IO) {
                store.keep(region.id, Kept.Cameras, n, cameras)
                store.keep(region.id, Kept.Limits, n, limits)
            }
            progress += region.id to WARNINGS_SHARE * (n + 1) / asked.size
        }
    }

    /** What routing and search in this box would still have to fetch; 0 where the node cannot say. */
    suspend fun extraBytes(box: Box): Long = try {
        Held.entries.sumOf { held ->
            listed(held, box)?.second.orEmpty()
                .sumOf { (name, size) -> if (store.file(held, name)?.length() == size) 0 else size }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unknown: Exception) {
        0
    }

    private val Held.listing get() = if (this == Held.Tiles) "/v1/route-tiles" else "/v1/place-lists"
    private val Held.piece get() = if (this == Held.Tiles) "/v1/route-tile" else "/v1/place-list"
    private fun Region.of(held: Held) = if (held == Held.Tiles) tiles else places
    private fun changed(held: Held) = if (held == Held.Tiles) LocalRouter.changed() else PlaceIndex.changed()

    /** The build of one kind and its files touching a box, as names and sizes; null from a node that has none. */
    private suspend fun listed(held: Held, box: Box): Pair<String, List<Pair<String, Long>>>? {
        val answer = Backend.fetch("${held.listing}?s=${box.south}&w=${box.west}&n=${box.north}&e=${box.east}")
        if (answer.status == 404 || answer.status == 501) return null
        if (answer.status != 200) throw IOException("node said ${answer.status}")
        val listing = JSONObject(answer.body.decodeToString())
        val wanted = listing.getJSONArray("tiles")
        return listing.getString("version") to
            List(wanted.length()) { wanted.getJSONObject(it).let { file -> file.getString("p") to file.getLong("n") } }
    }

    /** The files of areas not yet saved, by area: deleting another area must leave them. */
    private val fetching = mutableMapOf<String, List<String>>()

    /** One download of the node's files at a time: areas share them. */
    private val shared = Mutex()

    /** Fetches what of one kind touches the area, as names and sizes. None from a node that hands none out. */
    private suspend fun files(region: Region, held: Held, from: Float, share: Float): List<Pair<String, Long>> =
        shared.withLock {
            val (build, names) = listed(held, region.box) ?: return@withLock emptyList()
            val old = store.build(held)
            if (old != null && old != build) {
                // Built anew since: none of the old go with them, so every other area fetches its own again.
                changed(held)
                withContext(Dispatchers.IO) { store.root(held).deleteRecursively() }
                regions.filter { it.id != region.id && it.of(held).isNotEmpty() }.forEach {
                    keep(it.copy(saved = 0, tiles = emptyList(), places = emptyList()))
                    scope.launch { fetch(store.regions().first { now -> now.id == it.id }) }
                }
            }
            store.setBuild(held, build)
            fetching[region.id] = fetching[region.id].orEmpty() + names.map { it.first }
            val total = names.sumOf { it.second }.coerceAtLeast(1)
            var done = 0L
            for ((name, size) in names) {
                val file = store.file(held, name) ?: throw IOException("not a name: $name")
                if (file.length() != size) {
                    withContext(Dispatchers.IO) {
                        file.parentFile?.mkdirs()
                        // Pieces are added to a file beside, which a later try goes on from.
                        val part = File(file.path + ".new")
                        if (part.length() > size) part.delete()
                        while (part.length() < size) {
                            val piece = Backend.fetch("${held.piece}?p=$name&at=${part.length()}")
                            if (piece.status != 200 || piece.body.isEmpty()) throw IOException("no $name: ${piece.status}")
                            part.appendBytes(piece.body)
                            val had = (done + part.length()).toFloat() / total
                            withContext(Dispatchers.Main) { progress += region.id to from + share * had.coerceAtMost(1f) }
                        }
                        file.delete()
                        if (held == Held.Places) indexFile(file).delete()
                        if (part.length() != size || !part.renameTo(file)) throw IOException("$name not whole")
                    }
                    changed(held)
                }
                if (held == Held.Places) withContext(Dispatchers.IO) { PlaceIndex.build(file) }
                done += size
            }
            names
        }

    /** The map part; returns what it takes on the phone. */
    private suspend fun map(region: Region, template: String): Long {
        val style = withContext(Dispatchers.IO) { styleFile(template) }
        val storage = storage()
        val url = "file://${style.absolutePath}"
        val pack = storage.packs().firstOrNull { it.id == region.id && it.definition.styleUrl == url } ?: storage.create(
            OfflinePackDefinition.TilePyramid(
                url,
                BoundingBox(region.box.west, region.box.south, region.box.east, region.box.north),
                app.resources.displayMetrics.density, 0.0, OFFLINE_ZOOM.toDouble(),
            ),
            region.id.encodeToByteArray(),
        )
        storage.resume(pack)
        val done = pack.downloadProgress.first { now ->
            if (now is DownloadProgress.Healthy && now.requiredResourceCount > 0) {
                val part = now.completedResourceCount.toFloat() / now.requiredResourceCount
                val before = WARNINGS_SHARE + ROUTES_SHARE + PLACES_SHARE
                progress += region.id to before + (1 - before) * part.coerceIn(0f, 1f)
            }
            // A tile that fails is tried again by the library, so an error on its way is not the end.
            now is DownloadProgress.TileLimitExceeded || now is DownloadProgress.Deleted ||
                now is DownloadProgress.Healthy && now.status == DownloadStatus.Complete
        }
        return (done as? DownloadProgress.Healthy)?.completedResourceBytes ?: throw IOException("map: $done")
    }

    /** The library's storage, once it has read what it holds. */
    private suspend fun storage(): OfflineStorage = DefaultMapRuntime.instance.offlineStorage.also { storage ->
        val state = storage.state.first { it !is OfflineStorageState.Loading }
        if (state !is OfflineStorageState.Ready) throw IOException("no map storage: $state")
    }

    private fun OfflineStorage.packs(): Collection<OfflinePack> = (state.value as? OfflineStorageState.Ready)?.packs.orEmpty()

    /** The area a pack belongs to. */
    private val OfflinePack.id get() = metadata.value?.decodeToString()

    /** Removes the maps chosen by their area and style. This is tidying: a failure leaves only tiles behind. */
    private suspend fun removePacks(chosen: (Pair<String?, String>) -> Boolean) {
        try {
            val storage = storage()
            storage.packs().filter { chosen(it.id to it.definition.styleUrl) }.forEach { storage.delete(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            Log.w("unoMaps", "old map not removed", failed)
        }
    }

    /** Our map's style, drawing from this address, as a file the library can download by. */
    private fun styleFile(template: String): File {
        val own = app.assets.open("style-light.json").bufferedReader().use { it.readText() }
        return File(app.filesDir, "offline/style-${template.hashCode().toUInt()}.json").apply {
            parentFile?.mkdirs()
            writeText(pinned(ours(own), template))
        }
    }

    /** The newest address of the map's tiles. */
    private fun newest(): String =
        JSONObject(URL("${BuildConfig.TILES_URL}/planet").readText()).getJSONArray("tiles").getString(0)

    /** Whether the server says it no longer has this address. No answer at all says nothing. */
    private suspend fun dropped(template: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val tile = URL(template.replace("{z}", "0").replace("{x}", "0").replace("{y}", "0"))
            val connection = tile.openConnection() as HttpURLConnection
            try {
                connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND
            } finally {
                connection.disconnect()
            }
        } catch (offline: IOException) {
            false
        }
    }
}
