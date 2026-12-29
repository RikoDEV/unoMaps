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
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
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

    /** Whether it has the numbers of buildings on it. */
    val numbered get() = light == null && HOUSES !in without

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

private fun style(
    drawn: String, pin: String?, look: MapLook, buildings: Boolean, marked: Boolean, black: Boolean = false,
    numbers: NumberSize = NumberSize.Normal,
) =
    made.getOrPut(listOf(drawn, pin, look, buildings, marked, black, numbers)) {
        val pointed = ours(drawn).let { if (pin == null) it else pinned(it, pin) }
        val kept = if (buildings && look.without.isEmpty()) pointed else thin(pointed, look, buildings)
        val named = if (marked) unnamed(kept) else kept
        val sized = if (numbers == NumberSize.Normal) named else numbered(named, numbers.times)
        if (black) blackened(sized) else sized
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
    val black = dark && Appearance.black
    val numbers = Appearance.numbers
    return remember(hosted, dark, pin, look, buildings, marked, black, numbers) {
        style(hosted ?: bundled(context, dark), pin, look, buildings, marked, black, numbers)
    }
}

private const val PLACES = "poi"
private const val HOUSES = "house"

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

private val Hex = Regex("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})")
private val Function = Regex("(rgb|hsl)a?\\(([^)]*)\\)")

/** How bright a colour of a style looks, from 0 to 1, and how solid it is; null for what is no colour. */
internal fun brightness(colour: String): Pair<Double, Double>? {
    fun of(r: Double, g: Double, b: Double) = 0.2126 * r + 0.7152 * g + 0.0722 * b
    Hex.matchEntire(colour)?.groupValues?.get(1)?.let { digits ->
        val each = digits.length / 3
        val (r, g, b) = digits.chunked(each).map { (if (each == 1) it + it else it).toInt(16) / 255.0 }
        return of(r, g, b) to 1.0
    }
    val (kind, inside) = Function.matchEntire(colour)?.destructured ?: return null
    val parts = inside.split(',', ' ', '/').filter { it.isNotBlank() }
        .map { (it.trim().trimEnd('%').toDoubleOrNull() ?: return null) / if (it.trim().endsWith("%")) 100 else 1 }
    if (parts.size < 3) return null
    val solid = parts.getOrElse(3) { 1.0 }
    if (kind == "rgb") return of(parts[0] / 255, parts[1] / 255, parts[2] / 255) to solid
    val (hue, saturation, light) = parts
    fun channel(n: Int): Double {
        val k = (n + hue / 30).mod(12.0)
        return light - saturation * minOf(light, 1 - light) * maxOf(-1.0, minOf(k - 3, 9 - k, 1.0))
    }
    return of(channel(0), channel(8), channel(4)) to solid
}

/** The least a road is lit, of 255: some styles draw theirs darker than the ground. */
private const val ROAD = 0x38

/** Water, which by its brightness alone could not be told from a park. */
private const val WATER = "#1f1f1f"

/**
 * The style in greys on true black: what was as dark as its ground is off, and the rest is as much brighter than black
 * as it was than the ground. Whatever is in colour on such a map is ours: the route, traffic and warnings.
 */
internal fun blackened(style: String): String {
    val all = Json.parseToJsonElement(style).jsonObject
    val layers = all.getValue("layers").jsonArray.map { it.jsonObject }
    val ground = layers.firstOrNull { it.text("type") == "background" }?.get("paint")?.jsonObject
        ?.text("background-color")?.let(::brightness)?.first ?: 0.0
    fun grey(value: JsonElement, least: Int): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { grey(it, least) })
        is JsonObject -> JsonObject(value.mapValues { grey(it.value, least) })
        is JsonPrimitive -> value.takeIf { it.isString }?.let { brightness(it.content) }?.let { (bright, solid) ->
            val level = (((bright - ground) / (1 - ground)).coerceIn(0.0, 1.0) * 255).roundToInt().coerceAtLeast(least)
            JsonPrimitive(
                if (solid < 1) "rgba($level,$level,$level,$solid)" else "#" + level.toString(16).padStart(2, '0').repeat(3),
            )
        } ?: value
    }
    return JsonObject(
        all + ("layers" to JsonArray(
            layers.map { layer ->
                val paint = layer["paint"]?.jsonObject ?: return@map layer
                val water = layer.text("source-layer") in setOf("water", "waterway") && layer.text("type") != "symbol"
                val road = layer.text("source-layer") == "transportation" && layer.text("type") == "line" &&
                    layer.text("id")?.contains("casing") != true
                JsonObject(
                    layer + ("paint" to JsonObject(
                        paint.mapValues { (name, value) ->
                            if (!name.endsWith("-color")) value else if (water) JsonPrimitive(WATER) else grey(value, if (road) ROAD else 0)
                        },
                    )),
                )
            },
        )),
    ).toString()
}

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

/** The style with the numbers of buildings written `times` as large. */
internal fun numbered(style: String, times: Double): String {
    val all = Json.parseToJsonElement(style).jsonObject
    val layers = all.getValue("layers").jsonArray.map { layer ->
        val fields = layer.jsonObject
        val layout = fields["layout"]?.jsonObject
        val size = (layout?.get("text-size") as? JsonPrimitive)?.doubleOrNull
        if (fields.text("id") != HOUSES || size == null) layer
        else JsonObject(fields + ("layout" to JsonObject(layout + ("text-size" to JsonPrimitive(size * times)))))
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
