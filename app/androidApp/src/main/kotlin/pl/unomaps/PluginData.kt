package pl.unomaps

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
import pl.unomaps.plugin.PluginContract
import uniffi.unomaps_core.Geo
import uniffi.unomaps_core.Section
import uniffi.unomaps_core.Spot

/*
 * What a plugin sends, made fit to show (docs/wiki/Writing-a-Plugin.md). It is another app's word: bounded, checked, and marked as
 * the plugin's by its ids.
 */

private const val SPOTS = 500
private const val SECTIONS = 50
private const val SHAPE = 2_000

/** The id a plugin's marker goes by here. */
fun pluginId(plugin: String, id: String) = "p:$plugin:$id"

/** The package of the plugin that brought the thing with this id; null for what a node or the map did. */
fun pluginOf(id: String): String? =
    if (id.startsWith("p:")) id.substring(2).substringBefore(':') else null

/** The id the plugin itself knows its marker by. */
fun idAtPlugin(id: String): String = id.substring(2).substringAfter(':')

/** The names of the plugins switched on, to say whose a warning is. */
object PluginNames {
    private val names = ConcurrentHashMap<String, String>()

    fun put(plugin: String, name: String) {
        names[plugin] = name
    }

    fun of(id: String): String? = pluginOf(id)?.let(names::get)
}

/** Text of another app's, on one short line. */
fun pluginText(text: String) = text.filterNot { it.isISOControl() }.trim().take(40)

private fun placed(at: Geo) = at.lat in -90.0..90.0 && at.lon in -180.0..180.0

private fun own(id: String) = id.isNotEmpty() && id.length <= 100 && id.none { it.isISOControl() }

/** What `plugin` answered about the area, or null if it is not an answer. `road` hashes a road's name. */
fun pluginArea(plugin: String, answer: String, road: (String) -> String): Area? {
    if (answer.length > PluginContract.LARGEST) return null
    val said = runCatching { parseArea(answer) }.getOrNull() ?: return null
    fun bearing(degrees: Double?) = degrees?.takeIf { it.isFinite() }?.let { ((it % 360) + 360) % 360 }
    fun limit(kmh: UInt?) = kmh?.takeIf { it in 5u..200u }
    val spots = said.spots.asSequence().filter { own(it.id) && it.kind.length <= 40 && placed(it.at) }
        .distinctBy { it.id }.take(SPOTS)
        .map { spot: Spot ->
            spot.copy(
                id = pluginId(plugin, spot.id), bearing = bearing(spot.bearing), limit = limit(spot.limit), size = null,
                road = spot.road?.let { road(it.take(100)) },
            )
        }.toList()
    val sections = said.sections.asSequence()
        .filter { own(it.id) && it.length > 0 && it.length.isFinite() && it.shape.size in 2..SHAPE && it.shape.all(::placed) }
        .distinctBy { it.id }.take(SECTIONS)
        .map { section: Section -> section.copy(id = pluginId(plugin, section.id), limit = limit(section.limit)) }.toList()
    val kept = spots.associateBy { it.id }
    val ends = said.ends.mapKeys { pluginId(plugin, it.key) }
        .filter { it.key in kept && placed(Geo(it.value.lat, it.value.lon)) }
    return Area(spots, sections, ends = ends)
}

/** What a plugin says of itself. */
data class PluginSays(val reports: Boolean, val votes: Boolean, val settings: String?)

fun pluginSays(answer: String): PluginSays? = runCatching {
    val said = JSONObject(answer)
    require(said.getInt("version") >= 1)
    PluginSays(
        said.optBoolean("reports"), said.optBoolean("votes"),
        said.optString("settings").takeIf { !said.isNull("settings") && it.isNotEmpty() && it.length <= 200 },
    )
}.getOrNull()
