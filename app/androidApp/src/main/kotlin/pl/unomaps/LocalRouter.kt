package pl.unomaps

import android.content.Context
import android.util.Log
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.config.ValhallaConfigFactory
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * The routing server's two questions, a route and the road under a line, answered on the phone from the tiles of the
 * downloaded areas. Asked only when no server answers: it knows no traffic, and its tiles are as old as the download.
 */
object LocalRouter {
    private var context: Context? = null
    private var tiles: File? = null
    private var engine: Valhalla? = null

    fun init(context: Context, tiles: File) {
        this.context = context
        this.tiles = tiles
    }

    /** The tiles have changed: what was read of them is dropped. */
    @Synchronized
    fun changed() {
        engine?.close()
        engine = null
    }

    /** The answer in the server's own words; fails like the server not answering where it cannot say. */
    suspend fun answer(path: String, body: String): String = withContext(Dispatchers.Default) { ask(path, body) }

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
