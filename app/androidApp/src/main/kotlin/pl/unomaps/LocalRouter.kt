package pl.unomaps

import android.content.Context
import android.util.Log
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.config.ValhallaConfigFactory
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.cos
import org.json.JSONException
import org.json.JSONObject

/**
 * The routing server's two questions, a route and the road under a line, answered on the phone from the tiles of the
 * downloaded areas. Asked first about what those cover, which spares the server and tells nobody where the drive goes;
 * about the rest only when no server answers. It knows no traffic, and its tiles are as old as the download.
 */
object LocalRouter {
    private var context: Context? = null
    private var tiles: File? = null
    private var engine: Valhalla? = null
    private var areas: () -> List<Box> = { emptyList() }

    /** `areas` are those whose tiles are whole and not old. */
    fun init(context: Context, tiles: File, areas: () -> List<Box>) {
        this.context = context
        this.tiles = tiles
        this.areas = areas
    }

    /** Whether the phone can answer this as well as the server would, but for traffic. */
    fun covers(path: String, body: String): Boolean = when (path) {
        "/v1/route" -> coversDrive(areas(), pointsIn(body, "locations"))
        "/v1/match" -> coversPoints(areas(), pointsIn(body, "shape"))
        else -> false
    }

    /** The tiles have changed: what was read of them is dropped. */
    @Synchronized
    fun changed() {
        engine?.close()
        engine = null
    }

    /** The answer in the server's own words; fails like the server not answering where it cannot say. */
    suspend fun answer(path: String, body: String): String = withContext(Dispatchers.Default) {
        val from = System.nanoTime()
        ask(path, body).also { Log.d("unoMaps", "$path answered on the phone in ${(System.nanoTime() - from) / 1_000_000} ms") }
    }

    @Synchronized
    private fun ask(path: String, body: String): String {
        val folder = tiles?.takeIf { it.isDirectory && it.walk().any(File::isFile) } ?: throw IOException("no tiles held")
        val answer = try {
            val ready = engine ?: Valhalla(context!!, ValhallaConfigFactory.usingTilesDir(folder.path)).also { engine = it }
            when (path) {
                "/v1/route" -> ready.routeRaw(body)
                "/v1/match" -> ready.traceAttributesRaw(body)
                else -> throw IOException("not a question for a router")
            }
        } catch (failed: IOException) {
            throw failed
        } catch (failed: Exception) {
            // Most often a start or an end outside the downloaded areas.
            Log.w("unoMaps", "the phone's router could not answer", failed)
            throw IOException("no answer on the phone", failed)
        }
        // An error comes back as an answer of its own shape.
        val told = try {
            JSONObject(answer)
        } catch (broken: JSONException) {
            throw IOException("no answer on the phone", broken)
        }
        if (told.has("error_code")) throw IOException("the phone's router: ${told.optString("error")}")
        return answer
    }
}

/** The points a router is asked about; none if they cannot be told. */
internal fun pointsIn(body: String, name: String): List<Point> = try {
    val list = JSONObject(body).getJSONArray(name)
    List(list.length()) { list.getJSONObject(it).let { at -> Point(at.getDouble("lat"), at.getDouble("lon")) } }
} catch (_: JSONException) {
    emptyList()
}

private fun Box.holds(lat: Double, lon: Double) = lat in south..north && lon in west..east

internal fun coversPoints(areas: List<Box>, points: List<Point>): Boolean =
    points.isNotEmpty() && points.all { at -> areas.any { it.holds(at.lat, at.lon) } }

/** The best way seldom keeps to the box its ends make: this much more on each side, of the box's own size. */
private const val ASIDE = 0.15
private const val LEAST_ASIDE_KM = 3.0

/** Finer than the smallest tiles of the router, which are a quarter of a degree. */
private const val LOOK_EACH = 0.1

/**
 * Whether the areas together hold the country a drive through these points may lead through. Without the room around, the
 * phone would send the driver a long way over what it knows, where a better road lies just outside.
 */
internal fun coversDrive(areas: List<Box>, points: List<Point>): Boolean {
    if (areas.isEmpty() || points.size < 2) return false
    val south = points.minOf { it.lat }
    val north = points.maxOf { it.lat }
    val west = points.minOf { it.lon }
    val east = points.maxOf { it.lon }
    val wide = cos(Math.toRadians((south + north) / 2)).coerceAtLeast(0.1)
    val aside = maxOf(LEAST_ASIDE_KM / 111, ASIDE * maxOf(north - south, (east - west) * wide))
    fun steps(from: Double, to: Double): List<Double> {
        val n = ceil((to - from) / LOOK_EACH).toInt().coerceAtLeast(1)
        return (0..n).map { from + (to - from) * it / n }
    }
    val lons = steps(west - aside / wide, east + aside / wide)
    return steps(south - aside, north + aside).all { lat -> lons.all { lon -> areas.any { it.holds(lat, lon) } } }
}
