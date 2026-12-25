// SPDX-License-Identifier: Apache-2.0
package pl.unomaps.plugin

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** The names both sides go by. */
object PluginContract {
    /** The action a plugin's service answers to. */
    const val ACTION = "pl.unomaps.PLUGIN"
    const val VERSION = 1
    const val HOST = "pl.unomaps"

    /** The longest answer that gets through, in characters: a binder call carries little. */
    const val LARGEST = 200_000
}

/** What a plugin says of itself. `settings` is the class name of an activity of the plugin's, if it has one. */
data class PluginDescription(
    val name: String,
    /** Takes the driver's reports, if the driver lets it. */
    val reports: Boolean = false,
    /** Takes "still there" and "gone" about its own markers. */
    val votes: Boolean = false,
    val settings: String? = null,
)

data class Place(val lat: Double, val lon: Double)

/** The position, sent only to a plugin the driver has allowed it. */
data class Position(val lat: Double, val lon: Double, val course: Double)

/** A map cell around the phone and its middle. */
data class Cell(val id: String, val lat: Double, val lon: Double)

data class AreaRequest(val cells: List<Cell>, val position: Position?)

/** Something the driver reported. `kind` is a wire name, such as "police" or "crash". */
data class DriverReport(val kind: String, val at: Place, val bearing: Double?)

/** The driver's word on a marker of this plugin, by the id the plugin gave it. */
data class DriverVote(val id: String, val stillThere: Boolean)

/**
 * The service a plugin is. Declare it exported, with an intent filter for [PluginContract.ACTION]. Its methods are
 * called off the main thread, so they may use the network.
 *
 * [area] answers in the form of a unoMaps node's `/v1/cells`:
 *
 *     {"markers": [{"id", "kind", "lat", "lon", "bearing"?, "road"?, "confirmed"?, "end"?: [lat, lon]}],
 *      "cameras": [{"id", "lat", "lon", "bearing"?, "limit"?, "red_light"?}],
 *      "sections": [{"id", "limit"?, "length", "shape": [[lat, lon], …]}]}
 *
 * Unlike a node, `road` is the road's name as written.
 */
abstract class UnoPluginService : Service() {
    abstract fun describe(): PluginDescription

    abstract fun area(request: AreaRequest): String

    open fun report(report: DriverReport): Boolean = false

    open fun vote(vote: DriverVote): Boolean = false

    /** Who may ask. Only unoMaps, unless a plugin says otherwise. */
    open val hosts: Set<String> get() = setOf(PluginContract.HOST)

    private val work = Executors.newCachedThreadPool()

    private fun answer(result: IUnoPluginResult, make: () -> String) {
        // Read on the calling thread: it is gone once the work moves on.
        val caller = packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        if (caller.none { it in hosts }) return
        work.execute {
            try {
                val text = make()
                if (text.length <= PluginContract.LARGEST) result.done(text)
            } catch (failed: Exception) {
                // No answer: unoMaps waits a while and goes on without one.
                android.util.Log.w("unoPlugin", "no answer", failed)
            }
        }
    }

    private val binder = object : IUnoPlugin.Stub() {
        override fun describe(result: IUnoPluginResult) = answer(result) {
            val said = this@UnoPluginService.describe()
            JSONObject().put("version", PluginContract.VERSION).put("name", said.name)
                .put("reports", said.reports).put("votes", said.votes).put("settings", said.settings).toString()
        }

        override fun area(request: String, result: IUnoPluginResult) = answer(result) {
            val asked = JSONObject(request)
            val cells = asked.getJSONArray("cells").objects().map {
                Cell(it.getString("id"), it.getDouble("lat"), it.getDouble("lon"))
            }
            val position = asked.optJSONObject("position")?.let {
                Position(it.getDouble("lat"), it.getDouble("lon"), it.getDouble("course"))
            }
            this@UnoPluginService.area(AreaRequest(cells, position))
        }

        override fun report(report: String, result: IUnoPluginResult) = answer(result) {
            val said = JSONObject(report)
            val at = Place(said.getDouble("lat"), said.getDouble("lon"))
            val bearing = said.optDouble("bearing").takeUnless(Double::isNaN)
            JSONObject().put("taken", this@UnoPluginService.report(DriverReport(said.getString("kind"), at, bearing)))
                .toString()
        }

        override fun vote(vote: String, result: IUnoPluginResult) = answer(result) {
            val said = JSONObject(vote)
            val taken = this@UnoPluginService.vote(DriverVote(said.getString("id"), said.getBoolean("still_there")))
            JSONObject().put("taken", taken).toString()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        work.shutdown()
        super.onDestroy()
    }
}

private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
