package pl.unomaps

import org.maplibre.compose.layers.Anchor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import java.net.URL
import java.io.File
import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The maps to choose from, each with a light and a dark one. Ours comes with the app, and the minimal one is ours with
 * layers left out; the detailed one is fetched from the same server as the tiles.
 */
enum class MapLook(
    val label: Int, private val light: String? = null, private val dark: String? = null,
    val without: Set<String> = emptySet(), val note: Int? = null,
) {
    Standard(R.string.map_standard, note = R.string.map_standard_note),
    Detailed(R.string.map_detailed, "liberty", "fiord", note = R.string.map_detailed_note),
    Minimal(R.string.map_minimal, without = setOf("poi", "house", "building"), note = R.string.map_minimal_note),
    // Last, since the choice is stored by its place in this list.
    Addresses(R.string.map_addresses, without = setOf("poi"), note = R.string.map_addresses_note),
    ;

    fun hosted(night: Boolean) = (if (night) dark else light)?.let { "${BuildConfig.TILES_URL}/styles/$it" }
}

/** A style's addresses, moved to the map server this build uses. The styles are written for OpenFreeMap. */
internal fun ours(style: String) = style.replace("https://tiles.openfreemap.org", BuildConfig.TILES_URL)

/**
 * The style with its tiles taken from one dated address of the map server rather than whatever is newest: what the
 * downloaded areas were fetched from, so that they are what is drawn.
 */
internal fun pinned(style: String, template: String): String {
    val all = Json.parseToJsonElement(style).jsonObject
    val sources = all.getValue("sources").jsonObject.mapValues { (_, source) ->
        val fields = source.jsonObject
        if (fields["url"]?.jsonPrimitive?.content?.endsWith("/planet") != true) return@mapValues source
        JsonObject(
            fields - "url" + ("tiles" to JsonArray(listOf(JsonPrimitive(template)))) +
                ("maxzoom" to JsonPrimitive(OFFLINE_ZOOM)),
        )
    }
    return JsonObject(all + ("sources" to JsonObject(sources))).toString()
}

private val fetched = ConcurrentHashMap<String, String>()

/** Styles already worked out: taking one apart and putting it together again is felt, if done on every screen. */
private val made = ConcurrentHashMap<List<Any?>, String>()
private val own = ConcurrentHashMap<Boolean, String>()

private fun bundled(context: Context, dark: Boolean) = own.getOrPut(dark) {
    context.assets.open("style-${if (dark) "dark" else "light"}.json").bufferedReader().use { it.readText() }
}

private fun style(drawn: String, pin: String?, look: MapLook, buildings: Boolean, marked: Boolean) =
    made.getOrPut(listOf(drawn, pin, look, buildings, marked)) {
        val pointed = ours(drawn).let { if (pin == null) it else pinned(it, pin) }
        val kept = if (buildings && look.without.isEmpty()) pointed else thin(pointed, look, buildings)
        if (marked) unnamed(kept) else kept
    }

/** Both of our own styles, worked out before the first screen asks for one. */
internal fun warmStyles(context: Context) {
    for (dark in listOf(false, true)) {
        style(bundled(context, dark), null, MapLook.Standard, buildings = true, marked = true)
    }
}

/** A fetched style as it was last fetched, so that it is drawn at once and without a connection. */
private fun keptFile(context: Context, url: String) = File(context.filesDir, "styles/" + url.hashCode().toUInt())

/** The map's style for the theme. Until a fetched one has arrived, and without a connection, ours is drawn. */
@Composable
fun rememberStyle(dark: Boolean, look: MapLook, buildings: Boolean, marked: Boolean = false): String {
    val context = LocalContext.current.applicationContext
    val url = look.hosted(dark)
    val hosted by produceState(url?.let { fetched[it] }, url) {
        value = url?.let {
            fetched[it] ?: withContext(Dispatchers.IO) {
                val file = keptFile(context, it)
                if (file.isFile) value = file.readText()
                runCatching { URL(it).readText() }.getOrNull()
                    ?.also { style ->
                        fetched[it] = style
                        runCatching { file.parentFile?.mkdirs(); file.writeText(style) }
                    } ?: value
            }
        }
    }
    val pin = (context as App).offline.pin
    return remember(hosted, dark, pin, look, buildings, marked) {
        style(hosted ?: bundled(context, dark), pin, look, buildings, marked)
    }
}

private const val PLACES = "poi"

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

/** The style with its text-only places put out of sight, for the app to draw them with marks instead. */
internal fun unnamed(style: String): String {
    val all = Json.parseToJsonElement(style).jsonObject
    val layers = all.getValue("layers").jsonArray.map { layer ->
        val fields = layer.jsonObject
        val layout = fields["layout"]?.jsonObject ?: JsonObject(emptyMap())
        // A style with marks of its own draws its places itself.
        if (fields.text("id") != PLACES || "icon-image" in layout) layer
        else JsonObject(fields + ("layout" to JsonObject(layout + ("visibility" to JsonPrimitive("none")))))
    }
    return JsonObject(all + ("layers" to JsonArray(layers))).toString()
}

/** Where the places of a style put out of sight by `unnamed` come from; null for any other style. */
internal fun unmarkedSource(style: String): JsonObject? {
    val all = Json.parseToJsonElement(style).jsonObject
    val places = all.getValue("layers").jsonArray.map { it.jsonObject }.firstOrNull { it.text("id") == PLACES } ?: return null
    if (places["layout"]?.jsonObject?.text("visibility") != "none") return null
    return all.getValue("sources").jsonObject[places.text("source")]?.jsonObject
}

/** The style without what the look leaves out, and without standing buildings if they are off. */
private fun thin(style: String, look: MapLook, buildings: Boolean): String {
    val all = Json.parseToJsonElement(style).jsonObject
    val layers = all.getValue("layers").jsonArray.filterNot {
        it.jsonObject["id"]?.jsonPrimitive?.content in look.without ||
            !buildings && it.jsonObject["type"]?.jsonPrimitive?.content == "fill-extrusion"
    }
    return JsonObject(all + ("layers" to JsonArray(layers))).toString()
}

/** Puts our lines on the road under its name, whichever map is drawn: under the first layer that writes road names. */
@Composable
fun BelowRoadNames(lines: @Composable () -> Unit) {
    Anchor.Below({ it.type == "symbol" && it.sourceLayer == "transportation_name" }, lines)
}
