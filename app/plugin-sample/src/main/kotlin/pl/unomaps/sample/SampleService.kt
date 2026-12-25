package pl.unomaps.sample

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject
import pl.unomaps.plugin.AreaRequest
import pl.unomaps.plugin.DriverReport
import pl.unomaps.plugin.DriverVote
import pl.unomaps.plugin.PluginDescription
import pl.unomaps.plugin.UnoPluginService

private const val TAG = "unoSample"

/** Made-up warnings: police and a camera ahead of where it first saw the phone, or by the nearest cell's middle. */
class SampleService : UnoPluginService() {
    private var start: Triple<Double, Double, Double>? = null

    override fun describe() =
        PluginDescription("Sample", reports = true, votes = true, settings = SampleSettings::class.java.name)

    @Synchronized
    override fun area(request: AreaRequest): String {
        val at = request.position?.let { start ?: Triple(it.lat, it.lon, it.course).also { first -> start = first } }
            ?: request.cells.firstOrNull()?.let { Triple(it.lat, it.lon, 0.0) }
            ?: return "{}"
        Log.i(TAG, "asked about ${request.cells.size} cells, position ${request.position != null}")
        fun ahead(metres: Double): Pair<Double, Double> {
            val angle = Math.toRadians(at.third)
            return at.first + metres * cos(angle) / 111_320.0 to
                at.second + metres * sin(angle) / (111_320.0 * cos(Math.toRadians(at.first)))
        }
        val (policeLat, policeLon) = ahead(400.0)
        val (cameraLat, cameraLon) = ahead(1_200.0)
        val police = JSONObject().put("id", "police-1").put("kind", "police").put("lat", policeLat)
            .put("lon", policeLon).put("confirmed", true)
        val camera = JSONObject().put("id", "camera-1").put("lat", cameraLat).put("lon", cameraLon).put("limit", 50)
        return JSONObject().put("markers", JSONArray().put(police)).put("cameras", JSONArray().put(camera)).toString()
    }

    // What a real plugin would send on, this one only writes down. Not the place: logs are read by others.
    override fun report(report: DriverReport): Boolean {
        Log.i(TAG, "reported: ${report.kind}")
        return true
    }

    override fun vote(vote: DriverVote): Boolean {
        Log.i(TAG, "vote on ${vote.id}: ${vote.stillThere}")
        return true
    }
}

/** Where a real plugin would have its login and settings. */
class SampleSettings : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(TextView(this).apply {
            text = "Sample plugin: its markers are made up."
            textSize = 20f
            setPadding(48, 200, 48, 48)
        })
    }
}
