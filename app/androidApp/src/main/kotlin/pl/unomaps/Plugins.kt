package pl.unomaps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import pl.unomaps.plugin.IUnoPlugin
import pl.unomaps.plugin.IUnoPluginResult
import pl.unomaps.plugin.PluginContract
import uniffi.unomaps_core.cellCentre
import uniffi.unomaps_core.cellsAround
import uniffi.unomaps_core.roadKey
import uniffi.unomaps_core.withOutside
import uniffi.unomaps_core.withOutsideSections

/** A plugin that is installed, switched on or not. */
class InstalledPlugin(val id: String, val service: ComponentName, val name: String, val certificate: String)

/** What the driver allows a plugin that is on. */
data class PluginChoice(val certificate: String, val position: Boolean = false, val reports: Boolean = false)

/** How long a plugin has for one answer. */
private const val PATIENCE = 5_000L
/** How often one is asked what is around, and for how long its last answer stands. */
private const val EVERY = 10_000L
private const val STANDS = 120_000L

/** `outside` added to what the nodes and the map said, without telling anything twice. */
fun Area.with(outside: Area): Area {
    if (outside.spots.isEmpty() && outside.sections.isEmpty()) return this
    val all = withOutside(spots, outside.spots)
    val added = all.drop(spots.size).map { it.id }.toSet()
    val farEnds = outside.ends.filterKeys { it in added }
    val stretches = all.filter { it.id in farEnds }.map { Point(it.at.lat, it.at.lon) to farEnds.getValue(it.id) }
    return copy(
        spots = all, sections = withOutsideSections(sections, outside.sections), jams = jams + stretches,
        ends = ends + farEnds,
    )
}

/**
 * The plugins: other apps that bring warnings from elsewhere. Used on the main thread. Nothing here is waited for by the
 * warnings from the nodes: what is around comes from each plugin's last answer.
 */
class Plugins(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("plugins", Context.MODE_PRIVATE)

    /** Counts the changes of the driver's choices, so that the settings show them. */
    var changes by mutableIntStateOf(0)
        private set

    private class Bound(val connection: ServiceConnection, val plugin: CompletableDeferred<IUnoPlugin?>) {
        var says: PluginSays? = null
    }

    private val bound = HashMap<String, Bound>()
    private val latest = HashMap<String, Pair<Long, Area>>()
    private val asked = HashMap<String, Long>()
    private val busy = HashSet<String>()
    private var known: Pair<Long, List<InstalledPlugin>>? = null

    private fun certificate(id: String): String? = try {
        val info = context.packageManager.getPackageInfo(id, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        info?.apkContentsSigners?.map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }?.sorted()?.joinToString(",")
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun installed(): List<InstalledPlugin> {
        val manager = context.packageManager
        return manager.queryIntentServices(Intent(PluginContract.ACTION), 0).mapNotNull { found ->
            val service = found.serviceInfo
            if (!service.exported) return@mapNotNull null
            val certificate = certificate(service.packageName) ?: return@mapNotNull null
            val name = pluginText(service.applicationInfo.loadLabel(manager).toString())
            InstalledPlugin(
                service.packageName, ComponentName(service.packageName, service.name),
                name.ifEmpty { service.packageName }, certificate,
            )
        }.distinctBy { it.id }.sortedBy { it.name }
    }

    /** What the driver chose for this plugin; null while it is off, as it is again when someone else signed it. */
    fun choice(plugin: InstalledPlugin): PluginChoice? {
        val kept = prefs.getString(plugin.id, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        return PluginChoice(kept.optString("certificate"), kept.optBoolean("position"), kept.optBoolean("reports"))
            .takeIf { it.certificate == plugin.certificate }
    }

    /** Null switches it off. */
    fun choose(plugin: InstalledPlugin, choice: PluginChoice?) {
        if (choice == null) {
            prefs.edit().remove(plugin.id).apply()
            drop(plugin.id)
        } else {
            val kept = JSONObject().put("certificate", choice.certificate).put("position", choice.position)
                .put("reports", choice.reports)
            prefs.edit().putString(plugin.id, kept.toString()).apply()
            // Asked again at once: with or without the position may give another answer.
            asked.remove(plugin.id)
            latest.remove(plugin.id)
        }
        known = null
        changes++
    }

    private fun on(): List<Pair<InstalledPlugin, PluginChoice>> {
        if (prefs.all.isEmpty()) return emptyList()
        val now = SystemClock.elapsedRealtime()
        val all = known?.takeIf { now - it.first < 30_000 }?.second ?: installed().also { known = now to it }
        return all.mapNotNull { plugin -> choice(plugin)?.let { PluginNames.put(plugin.id, plugin.name); plugin to it } }
    }

    /** Lets the binding go. What the plugin last said still stands, until it is too old. */
    private fun unbind(id: String) {
        bound.remove(id)?.let {
            it.plugin.complete(null)
            runCatching { context.unbindService(it.connection) }
        }
    }

    private fun drop(id: String) {
        unbind(id)
        latest.remove(id)
        asked.remove(id)
    }

    /** Lets go of every plugin, as when a drive ends. */
    fun stop() {
        (bound.keys + latest.keys).toList().forEach(::drop)
    }

    private fun bind(plugin: InstalledPlugin): Bound = bound[plugin.id] ?: run {
        val ready = CompletableDeferred<IUnoPlugin?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                ready.complete(IUnoPlugin.Stub.asInterface(service))
            }

            // Its process died. Bound again the next time it is wanted.
            override fun onServiceDisconnected(name: ComponentName) = unbind(plugin.id)

            override fun onBindingDied(name: ComponentName) = unbind(plugin.id)

            override fun onNullBinding(name: ComponentName) {
                ready.complete(null)
            }
        }
        val made = Bound(connection, ready)
        bound[plugin.id] = made
        val asking = Intent(PluginContract.ACTION).setComponent(plugin.service)
        val begun = runCatching { context.bindService(asking, connection, Context.BIND_AUTO_CREATE) }
        if (begun.getOrDefault(false) != true) ready.complete(null)
        made
    }

    /** One question to a plugin, which must still be signed as it was when switched on. */
    private suspend fun ask(plugin: InstalledPlugin, question: (IUnoPlugin, IUnoPluginResult) -> Unit): String? {
        if (certificate(plugin.id) != plugin.certificate) return null
        val answer = withTimeoutOrNull(PATIENCE) {
            val service = bind(plugin).plugin.await() ?: return@withTimeoutOrNull null
            suspendCancellableCoroutine<String?> { waiting ->
                val result = object : IUnoPluginResult.Stub() {
                    override fun done(json: String?) {
                        if (waiting.isActive) waiting.resume(json)
                    }
                }
                try {
                    question(service, result)
                } catch (failed: RemoteException) {
                    waiting.resume(null)
                }
            }
        }
        // A binding that brought nothing is not kept: the next try starts afresh.
        if (answer == null) unbind(plugin.id)
        return answer
    }

    /** What the plugin says of itself, asked once a binding. */
    suspend fun says(plugin: InstalledPlugin): PluginSays? = bound[plugin.id]?.says
        ?: ask(plugin) { service, result -> service.describe(result) }?.let(::pluginSays)
            ?.also { bound[plugin.id]?.says = it }

    private fun cells(ids: Collection<String>) = JSONArray(
        ids.mapNotNull { id -> cellCentre(id)?.let { JSONObject().put("id", id).put("lat", it.lat).put("lon", it.lon) } },
    )

    private suspend fun fetch(plugin: InstalledPlugin, request: JSONObject): Area? {
        says(plugin) ?: return null
        val answer = ask(plugin) { service, result -> service.area(request.toString(), result) } ?: return null
        return pluginArea(plugin.id, answer) { roadKey(it) }
    }

    private fun joined(areas: List<Area>) = Area(
        spots = areas.flatMap { it.spots }, sections = areas.flatMap { it.sections },
        ends = areas.fold(emptyMap()) { all, area -> all + area.ends },
    )

    /**
     * What the plugins say is around, as of their last answers; those due are asked again, for the next time. The
     * position goes only to a plugin allowed it.
     */
    fun around(point: Point, course: Double?): Area {
        val now = SystemClock.elapsedRealtime()
        val plugins = on()
        for ((plugin, choice) in plugins) {
            if (plugin.id in busy || now - (asked[plugin.id] ?: -EVERY) < EVERY) continue
            busy += plugin.id
            asked[plugin.id] = now
            val request = JSONObject().put("cells", cells(cellsAround(point.lat, point.lon)))
            if (choice.position && course != null) {
                request.put("position", JSONObject().put("lat", point.lat).put("lon", point.lon).put("course", course))
            }
            scope.launch {
                try {
                    val area = fetch(plugin, request)
                    // Not one switched off or changed meanwhile.
                    if (area != null && choice(plugin) == choice) latest[plugin.id] = SystemClock.elapsedRealtime() to area
                } finally {
                    busy -= plugin.id
                }
            }
        }
        return joined(plugins.mapNotNull { (plugin, _) -> latest[plugin.id]?.takeIf { now - it.first < STANDS }?.second })
    }

    /** What the plugins say is in these cells, for a whole route. Never with the position. */
    suspend fun inCells(cells: Collection<String>): Area = coroutineScope {
        val parts = cells.sorted().chunked(19).take(20)
        val answers = on().map { (plugin, _) ->
            async {
                // One after another, and no more once it does not answer.
                val found = mutableListOf<Area>()
                for (part in parts) found += fetch(plugin, JSONObject().put("cells", cells(part))) ?: break
                found
            }
        }.awaitAll().flatten()
        joined(answers).let { all -> Area(all.spots.distinctBy { it.id }, ends = all.ends) }
    }

    /** The driver's report, to the plugins allowed them. Its failing is theirs alone. */
    fun report(kind: String, at: Point, bearing: Double) {
        val said = JSONObject().put("kind", kind).put("lat", at.lat).put("lon", at.lon).put("bearing", bearing).toString()
        for ((plugin, choice) in on()) {
            if (!choice.reports) continue
            scope.launch {
                if (says(plugin)?.reports != true) return@launch
                val answer = ask(plugin) { service, result -> service.report(said, result) }
                if (answer == null) Log.w("unoMaps", "report not taken by ${plugin.id}")
            }
        }
    }

    /** Whether "still there?" can be answered about this plugin's marker. */
    fun takesVotes(id: String): Boolean = pluginOf(id)?.let { bound[it]?.says?.votes } == true

    suspend fun vote(id: String, stillThere: Boolean) {
        val plugin = on().firstOrNull { it.first.id == pluginOf(id) }?.first
        checkNotNull(plugin) { "no such plugin" }
        val said = JSONObject().put("id", idAtPlugin(id)).put("still_there", stillThere).toString()
        val answer = ask(plugin) { service, result -> service.vote(said, result) }
        check(answer != null && JSONObject(answer).optBoolean("taken")) { "not taken" }
    }
}
