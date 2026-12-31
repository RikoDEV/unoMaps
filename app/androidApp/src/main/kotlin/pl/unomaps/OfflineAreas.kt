package pl.unomaps

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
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

/** A map tile takes about this much on the phone. */
const val BYTES_PER_TILE = 32_000L

/** Room left free beside what a download needs. */
private const val SPARE_BYTES = 200_000_000L

/** Areas are renewed this many days before they would be called old. */
private const val RENEW_AHEAD_DAYS = 5

const val OFFLINE_JOB = 3

/** Why a download did not finish. */
enum class Why(val label: Int) {
    NoNetwork(R.string.offline_why_network),
    NoSpace(R.string.offline_why_space),
    Server(R.string.offline_why_server),
}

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

    /** The areas whose last download could not be finished, and why. */
    var failed by mutableStateOf<Map<String, Why>>(emptyMap())
        private set

    /** The areas waiting for a network that is not paid by the byte. */
    var waiting by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Renewing them all waits for such a network too. */
    var updateWaiting by mutableStateOf(false)
        private set

    /** The map server or the node has something newer than what is held. */
    var newer by mutableStateOf(false)
        private set
    private var lookedAt = 0L

    /** Asks whether there is anything newer, at most once an hour; no answer leaves what was known. */
    suspend fun look() {
        val held = pin ?: return
        val box = regions.firstOrNull()?.box ?: return
        val now = SystemClock.elapsedRealtime()
        if (lookedAt != 0L && now - lookedAt < DateUtils.HOUR_IN_MILLIS) return
        try {
            newer = withContext(Dispatchers.IO) { newest() } != held || Held.entries.any { kind ->
                val build = store.build(kind)
                build != null && listed(kind, box)?.first.let { it != null && it != build }
            }
            lookedAt = now
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unreachable: Exception) {
            Log.i("unoMaps", "not known whether there are newer maps", unreachable)
        }
    }

    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var wifiOnly by mutableStateOf(prefs.getBoolean("offlineWifi", true))
        private set

    var autoUpdate by mutableStateOf(prefs.getBoolean("offlineAuto", true))
        private set

    /** Told by the driver to use mobile data all the same: these areas, this time. */
    private val anyway = HashSet<String>()
    private val succeeded = HashSet<String>()
    private var updating: Job? = null
    private val networks = app.getSystemService(ConnectivityManager::class.java)

    private fun metered() = networks.isActiveNetworkMetered

    private fun allowed(id: String) = !wifiOnly || id in anyway || !metered()

    /** Watches for the network the waiting downloads are waiting for. */
    fun watch() {
        networks.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, has: NetworkCapabilities) {
                scope.launch { networkChanged() }
            }
        })
        schedule()
    }

    private fun networkChanged() {
        if (networks.activeNetwork == null) return
        // Gone over to mobile data in the middle of a download.
        regions.filter { it.id in progress && !allowed(it.id) }.forEach {
            stop(it)
            waiting += it.id
        }
        if (updateWaiting && (!wifiOnly || !metered())) return update()
        regions.filter { it.id in waiting && allowed(it.id) || failed[it.id] == Why.NoNetwork }.forEach { fetch(it) }
    }

    fun wifiOnly(on: Boolean) {
        wifiOnly = on
        prefs.edit().putBoolean("offlineWifi", on).apply()
        schedule()
        networkChanged()
    }

    fun autoUpdate(on: Boolean) {
        autoUpdate = on
        prefs.edit().putBoolean("offlineAuto", on).apply()
        schedule()
    }

    /** Asks Android to look in once a day, so that areas are renewed with the app closed. */
    private fun schedule() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (!autoUpdate || regions.isEmpty()) return jobs.cancel(OFFLINE_JOB)
        val network = if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        jobs.schedule(
            JobInfo.Builder(OFFLINE_JOB, ComponentName(app, OfflineJob::class.java)).setPeriodic(DateUtils.DAY_IN_MILLIS)
                .setRequiredNetworkType(network).setRequiresBatteryNotLow(true).build(),
        )
    }

    /** Renews the areas before they grow old, if the driver wants that; returns once it is over. */
    suspend fun renewDue() {
        val old = System.currentTimeMillis() - (OLD_DAYS - RENEW_AHEAD_DAYS) * DateUtils.DAY_IN_MILLIS
        // The app starting and the daily job may both get here: one renewal is enough.
        updating?.takeIf { it.isActive }?.let { return it.join() }
        // A paused one is left alone, and with it the map address they all share.
        if (!autoUpdate || progress.isNotEmpty() || regions.any { it.paused }) return
        if (regions.none { it.saved in 1..<old } || wifiOnly && metered()) return
        update()
        updating?.join()
    }

    /** What the areas take on the phone. */
    suspend fun used(): Long = withContext(Dispatchers.IO) {
        val all = regions
        // An area from before the map was counted apart: the sum of what each says, shared files and all.
        if (all.any { it.saved > 0 && it.mapBytes == 0L }) all.sumOf { it.bytes }
        else all.sumOf { it.mapBytes } + store.size()
    }

    fun free(): Long = app.filesDir.usableSpace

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

    fun download(name: String, box: Box, replaces: String? = null, mobile: Boolean = false) {
        val region = Region(
            UUID.randomUUID().toString(), name, box, cellsIn(box.south, box.west, box.north, box.east),
            replaces = replaces,
        )
        keep(region)
        if (mobile) anyway += region.id
        fetch(region)
        schedule()
    }

    fun delete(region: Region) {
        stop(region)
        LocalRouter.changed()
        PlaceIndex.changed()
        fetching -= region.id
        store.delete(region.id, fetching.values.flatten().toSet())
        regions = store.regions()
        failed -= region.id
        waiting -= region.id
        anyway -= region.id
        if (regions.isEmpty()) {
            hold(null)
            updateWaiting = false
        }
        schedule()
        scope.launch { removePacks { it.first == region.id } }
    }

    fun rename(region: Region, name: String) = keep(current(region).copy(name = name))

    /** Goes on with a download that failed, was paused or is waiting; `mobile` lets it use mobile data. */
    fun retry(region: Region, mobile: Boolean = false) {
        if (mobile) anyway += region.id
        if (region.paused) keep(current(region).copy(paused = false))
        fetch(current(region))
    }

    fun pause(region: Region) {
        stop(region)
        waiting -= region.id
        keep(current(region).copy(paused = true))
    }

    /** Ends the download under way, keeping what has come. */
    private fun stop(region: Region) {
        jobs.remove(region.id)?.cancel()
        progress -= region.id
        scope.launch {
            try {
                val storage = storage()
                storage.packs().filter { it.id == region.id }.forEach(storage::pause)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Log.w("unoMaps", "map download not paused", failed)
            }
        }
    }

    private fun current(region: Region) = regions.firstOrNull { it.id == region.id } ?: region

    /**
     * Takes the newest map and warnings, for every area: they share one map address. The old map stays in use until every
     * area has the new one, so that losing the connection half way loses nothing.
     */
    fun update(mobile: Boolean = false) {
        if (mobile) anyway += regions.map { it.id }
        if (wifiOnly && !mobile && metered()) {
            updateWaiting = true
            return
        }
        updateWaiting = false
        updating?.cancel()
        updating = scope.launch {
            val template = try {
                withContext(Dispatchers.IO) { newest() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unreachable: Exception) {
                Log.w("unoMaps", "no newer map to take", unreachable)
                failed = regions.associate { it.id to why(unreachable) }
                return@launch
            }
            val asked = regions.map { it.id }
            succeeded.removeAll(asked.toSet())
            regions.filter { it.paused }.forEach { keep(it.copy(paused = false)) }
            regions.map { fetch(it, template) }.joinAll()
            // One that failed, was stopped or was deleted on the way: the old address goes on being drawn.
            if (regions.isEmpty() || !regions.all { it.id in succeeded }) {
                if (waiting.isNotEmpty()) updateWaiting = true
                return@launch
            }
            hold(template)
            newer = false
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
                regions.filter { it.saved == 0L && !it.paused }.forEach { fetch(it) }
                renewDue()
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

    private fun why(broken: Exception) = when {
        networks.activeNetwork == null -> Why.NoNetwork
        free() < SPARE_BYTES || broken.message.orEmpty().contains("ENOSPC") -> Why.NoSpace
        else -> Why.Server
    }

    private fun fetch(region: Region, template: String? = null): Job {
        jobs.remove(region.id)?.cancel()
        failed -= region.id
        succeeded -= region.id
        if (!allowed(region.id)) {
            progress -= region.id
            waiting += region.id
            return Job().apply { complete() }
        }
        waiting -= region.id
        // A new area needs its room found before anything is fetched.
        if (region.saved == 0L && free() < tileCount(region.box) * BYTES_PER_TILE + SPARE_BYTES) {
            failed += region.id to Why.NoSpace
            return Job().apply { complete() }
        }
        progress += region.id to 0f
        DownloadService.start(app)
        return scope.launch {
            try {
                warnings(region)
                val routes = files(region, Held.Tiles, WARNINGS_SHARE, ROUTES_SHARE)
                val places = files(region, Held.Places, WARNINGS_SHARE + ROUTES_SHARE, PLACES_SHARE)
                // The first area takes the newest address and holds it at once.
                val from = template ?: pin ?: withContext(Dispatchers.IO) { newest() }.also(::hold)
                val mapBytes = map(region, from)
                val whole = current(region).copy(
                    saved = System.currentTimeMillis(),
                    bytes = mapBytes + routes.sumOf { it.second } + withContext(Dispatchers.IO) {
                        store.size(region.id) + places.sumOf { (name, size) ->
                            size + indexFile(store.file(Held.Places, name)!!).length()
                        }
                    },
                    tiles = routes.map { it.first },
                    places = places.map { it.first },
                    mapBytes = mapBytes,
                )
                keep(whole.copy(replaces = null))
                fetching -= region.id
                anyway -= region.id
                succeeded += region.id
                whole.replaces?.let { old -> regions.firstOrNull { it.id == old }?.let(::delete) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (broken: Exception) {
                Log.w("unoMaps", "area not downloaded", broken)
                failed += region.id to why(broken)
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

    /** What routing and search in this box would still have to fetch, and which of them the node hands out. */
    class Offer(val bytes: Long, val routes: Boolean, val places: Boolean)

    /** Null where the node cannot say. */
    suspend fun offer(box: Box): Offer? = try {
        val found = Held.entries.associateWith { listed(it, box)?.second }
        Offer(
            found.entries.sumOf { (held, files) ->
                files.orEmpty().sumOf { (name, size) -> if (store.file(held, name)?.length() == size) 0 else size }
            },
            routes = found[Held.Tiles] != null,
            places = found[Held.Places] != null,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unknown: Exception) {
        null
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
            val listing = listed(held, region.box)
            // A node that hands none out, perhaps another than before: what the area has of them is still good.
            if (listing == null) return@withLock region.of(held).mapNotNull { name ->
                store.file(held, name)?.takeIf { it.exists() }?.let { name to it.length() }
            }
            val (build, names) = listing
            val old = store.build(held)
            if (old != null && old != build) {
                // Built anew since: none of the old go with them, so every other area fetches its own again.
                changed(held)
                withContext(Dispatchers.IO) { store.root(held).deleteRecursively() }
                regions.filter { it.id != region.id && it.of(held).isNotEmpty() }.forEach {
                    keep(it.copy(saved = 0, tiles = emptyList(), places = emptyList()))
                    // Not one the driver has stopped, nor one deleted before its turn comes.
                    if (!it.paused) scope.launch { regions.firstOrNull { now -> now.id == it.id && !now.paused }?.let(::fetch) }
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
