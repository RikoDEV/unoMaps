package pl.unomaps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.compose.expressions.dsl.and
import org.maplibre.compose.expressions.dsl.or
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.coalesce
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.sources.VectorTileSource
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.interaction.ClickResult

/** `i` is the place's place in the list, to know which one was tapped; `look` which mark it wears. */
private fun pins(places: List<Place>, looks: List<PlaceLook>) = GeoJsonData.JsonString(
    JSONObject().put("type", "FeatureCollection").put(
        "features",
        JSONArray(
            places.mapIndexed { i, place ->
                JSONObject().put("type", "Feature")
                    .put("properties", JSONObject().put("i", i).put("name", place.name).put("look", looks[i].name))
                    .put(
                        "geometry",
                        JSONObject().put("type", "Point").put("coordinates", JSONArray(listOf(place.point.lon, place.point.lat))),
                    )
            },
        ),
    ).toString(),
)

/**
 * Places as pins that say what they are, with their names where there is room. Call inside the map's content.
 * `look` overrides what a place's own kind would give.
 */
@Composable
fun PlaceLayers(
    id: String,
    places: List<Place>,
    dark: Boolean,
    size: Dp = 30.dp,
    named: Boolean = true,
    look: (Place) -> PlaceLook = { lookOf(it.kind) },
    onPick: ((Place) -> Unit)? = null,
) {
    // One layer whatever there is of it: a layer to each kind of mark is felt as every screen opens.
    val looks = places.map(look)
    val source = rememberGeoJsonSource(remember(places, looks) { pins(places, looks) })
    val marks = looks.distinct().map { case(it.name, image(pinPainter(it, dark), DpSize(size, size))) }
    SymbolLayer(
        id = id,
        source = source,
        iconImage = if (marks.isEmpty()) const("").cast()
        else switch(feature["look"].asString(), *marks.toTypedArray(), fallback = const("").cast()),
        iconAllowOverlap = const(true),
        textField = if (named) format(span(feature["name"].asString())) else const(""),
        textFont = const(listOf("Noto Sans Regular")),
        textSize = const(12.sp),
        textColor = const(if (dark) Color(0xFFE8EAED) else Color(0xFF202124)),
        textHaloColor = const(if (dark) Color(0xFF101414) else Color.White),
        textHaloWidth = const(1.5.dp),
        textAnchor = const(SymbolAnchor.Top),
        textOffset = textOffset(0.em, 1.4.em),
        // A name that does not fit is left out; its pin is not.
        textOptional = const(true),
        onClick = onPick?.let { pick ->
            { features ->
                val i = features.firstOrNull()?.properties?.get("i")?.toString()?.toIntOrNull()
                i?.let(places::getOrNull)?.let(pick)
                ClickResult.Consume
            }
        },
    )
}

/** The place a tap on the map's own mark stands for. */
private fun tapped(feature: Feature<Geometry, JsonObject?>): Place? {
    val at = (feature.geometry as? org.maplibre.spatialk.geojson.Point)?.coordinates ?: return null
    fun text(key: String) = (feature.properties?.get(key) as? JsonPrimitive)?.content
    val name = text("name:pl") ?: text("name") ?: return null
    val kind = text("subclass")?.let { "amenity=$it" }.orEmpty()
    return Place(name, "", Point(at.latitude, at.longitude), kind = kind)
}

/** The kinds of the map's tiles that have a mark; `subclass` is the finer of the two and goes first. */
private val FINER = mapOf(
    PlaceLook.Charging to listOf("charging_station"), PlaceLook.Money to listOf("atm"),
    // The tiles file bookshops with the libraries.
    PlaceLook.Shop to listOf("books"),
)

private val COARSE = mapOf(
    PlaceLook.Fuel to listOf("fuel"),
    PlaceLook.Parking to listOf("parking"),
    PlaceLook.Food to listOf("restaurant", "fast_food", "bar", "beer"),
    PlaceLook.Cafe to listOf("cafe", "bakery", "ice_cream"),
    PlaceLook.Shop to listOf("shop", "grocery", "clothing_store", "alcohol_shop", "butcher", "hairdresser", "bicycle"),
    PlaceLook.Money to listOf("bank"),
    PlaceLook.Pharmacy to listOf("pharmacy"),
    PlaceLook.Health to listOf("hospital", "doctors", "dentist", "veterinary"),
    PlaceLook.Workshop to listOf("car"),
    PlaceLook.Stay to listOf("lodging", "campsite"),
    PlaceLook.Sight to listOf("attraction", "museum", "monument", "art_gallery", "castle", "theatre", "cinema", "zoo"),
    PlaceLook.Park to listOf("park", "garden", "playground", "pitch"),
    PlaceLook.School to listOf("school", "college"),
    PlaceLook.Transit to listOf("railway", "bus", "ferry_terminal", "entrance"),
)

/**
 * What stands in the tiles among the places without being one to go to: gates above all, one to every other house, then
 * bins, boards and the like. By `subclass`.
 */
internal val FURNITURE = listOf(
    "gate", "lift_gate", "swing_gate", "bollard", "cycle_barrier", "stile", "waste_basket", "recycling", "bicycle_parking",
    "shelter", "drinking_water", "post_box", "brownfield", "board", "map", "route_marker", "guidepost",
)

/** Kinds that are worth a mark even without a name: the mark says all there is to know. Of the rest it says nothing. */
internal val TELLING = (FINER.values + (COARSE - PlaceLook.Park).values).flatten()

/**
 * The shops, stations and sights of the map itself, each with the mark of its kind, where the style would only write
 * their names. Does nothing for a style that draws its own marks or leaves places out. `style` must come from
 * `rememberStyle` with `marked` set. Call inside the map's content.
 */
@Composable
fun BasePlaces(style: String, dark: Boolean, onPick: ((Place) -> Unit)? = null) {
    val definition = remember(style) { unmarkedSource(style) } ?: return
    // The style's own tiles once more, under another name: a layer of ours cannot name a source of the style's.
    val source = remember(definition) {
        val url = definition["url"]?.jsonPrimitive?.content
        if (url != null) {
            VectorTileSource("places-tiles", url)
        } else {
            VectorTileSource("places-tiles", definition.getValue("tiles").jsonArray.map { it.jsonPrimitive.content }) {
                maxZoom = OFFLINE_ZOOM
            }
        }
    }
    val grey = dark && Appearance.black
    val pins = PlaceLook.entries.associateWith { image(pinPainter(it, dark, grey), DpSize(22.dp, 22.dp)) }
    // Names in the colour of their mark, paler on the dark map so that they can be read.
    val inks = PlaceLook.entries.associateWith {
        const(if (grey) GreyInk else if (dark) lerp(it.colour, Color.White, 0.5f) else lerp(it.colour, Color.Black, 0.15f))
    }
    Anchor.Below({ it.id == "water-name" }) {
        SymbolLayer(
            id = "places",
            source = source,
            sourceLayer = "poi",
            minZoom = 15f,
            filter = (feature["rank"].asNumber() lte const(20)) and switch(
                coalesce(feature["subclass"], const("")).asString(),
                case(FURNITURE, const(false)),
                fallback = switch(
                    feature["class"].asString(),
                    case(TELLING, const(true)),
                    fallback = feature.has("name") or feature.has("name:pl"),
                ),
            ),
            iconImage = switch(
                feature["subclass"].asString(),
                *FINER.map { (look, names) -> case(names, pins.getValue(look)) }.toTypedArray(),
                fallback = switch(
                    feature["class"].asString(),
                    *COARSE.map { (look, names) -> case(names, pins.getValue(look)) }.toTypedArray(),
                    fallback = pins.getValue(PlaceLook.Town),
                ),
            ),
            textField = format(span(coalesce(feature["name:pl"], feature["name"]).asString())),
            textFont = const(listOf("Noto Sans Regular")),
            textSize = const(11.sp),
            textColor = switch(
                feature["class"].asString(),
                *COARSE.map { (look, names) -> case(names, inks.getValue(look)) }.toTypedArray(),
                fallback = inks.getValue(PlaceLook.Town),
            ),
            textHaloColor = const(if (grey) Color.Black else if (dark) Color(0xFF17191D) else Color.White),
            textHaloWidth = const(1.4.dp),
            textAnchor = const(SymbolAnchor.Top),
            textOffset = textOffset(0.em, 1.1.em),
            textOptional = const(true),
            onClick = onPick?.let { pick ->
                { features ->
                    features.firstOrNull()?.let(::tapped)?.let(pick)
                    ClickResult.Consume
                }
            },
        )
    }
}
