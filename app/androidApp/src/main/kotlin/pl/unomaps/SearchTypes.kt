package pl.unomaps

import android.content.Context
import android.content.res.Configuration
import java.time.LocalDateTime
import java.util.Locale

/*
 * What people type to find a kind of thing and not one thing by its name ("sushi", "apteka"), and what narrows and
 * orders what was found.
 */

/**
 * A kind of place that can be asked for by a word. `key` and `values` say which OpenStreetMap tags are of it; `words`
 * is the string array of what is typed for it, in each language the app has.
 */
class PlaceType(val key: String, val values: List<String>, val words: Int) {
    /** The Overpass filter that asks for it. A cuisine tag may hold several, so it is looked for within. */
    val filter: String = if (key == "cuisine") "[\"cuisine\"~\"${values.joinToString("|")}\"]"
    else "[\"$key\"~\"^(${values.joinToString("|")})$\"]"
}

private fun cuisine(value: String, words: Int) = PlaceType("cuisine", listOf(value), words)

private fun amenity(values: String, words: Int) = PlaceType("amenity", values.split('|'), words)

private fun shop(values: String, words: Int) = PlaceType("shop", values.split('|'), words)

val PLACE_TYPES = listOf(
    cuisine("sushi", R.array.place_sushi),
    cuisine("pizza", R.array.place_pizza),
    cuisine("kebab", R.array.place_kebab),
    cuisine("burger", R.array.place_burger),
    cuisine("ramen", R.array.place_ramen),
    cuisine("chinese", R.array.place_chinese),
    cuisine("italian", R.array.place_italian),
    cuisine("indian", R.array.place_indian),
    cuisine("thai", R.array.place_thai),
    cuisine("vietnamese", R.array.place_vietnamese),
    cuisine("asian", R.array.place_asian),
    cuisine("ice_cream", R.array.place_ice_cream),
    amenity("restaurant", R.array.place_restaurant),
    amenity("cafe", R.array.place_cafe),
    amenity("bar|pub", R.array.place_bar),
    amenity("fast_food", R.array.place_fast_food),
    amenity("pharmacy", R.array.place_pharmacy),
    amenity("atm", R.array.place_atm),
    amenity("bank", R.array.place_bank),
    amenity("fuel", R.array.place_fuel),
    amenity("parking", R.array.place_parking),
    amenity("charging_station", R.array.place_charging),
    amenity("hospital", R.array.place_hospital),
    amenity("car_wash", R.array.place_car_wash),
    shop("supermarket|convenience", R.array.place_supermarket),
    shop("bakery", R.array.place_bakery),
    shop("car_repair", R.array.place_mechanic),
    PlaceType("tourism", listOf("hotel", "motel", "hostel", "guest_house"), R.array.place_hotel),
    PlaceType("tourism", listOf("museum"), R.array.place_museum),
    PlaceType("leisure", listOf("park"), R.array.place_park),
)

/** The app's languages, as in its resources: a kind of place is recognised in any of them, whatever the phone's. */
private val LANGUAGES = listOf("en", "pl")

/** The words each kind is recognised by. */
object PlaceWords {
    var all: Map<PlaceType, List<String>> = emptyMap()
        private set

    fun load(context: Context) {
        val read = LANGUAGES.map { language ->
            val configuration = Configuration(context.resources.configuration)
            configuration.setLocale(Locale.forLanguageTag(language))
            context.createConfigurationContext(configuration).resources
        }
        all = PLACE_TYPES.associateWith { type -> read.flatMap { it.getStringArray(type.words).asList() }.distinct() }
    }
}

/** A query that asks for a kind of place, and where if it goes on to say: "sushi łódź". */
data class TypeQuery(val type: PlaceType, val where: String)

/** Null for a query that is not about a kind of place. */
fun readQuery(query: String, known: Map<PlaceType, List<String>> = PlaceWords.all): TypeQuery? {
    val typed = words(query)
    if (typed.isEmpty()) return null
    // The longest word for a type first, so that "gas station" is not read as "gas" somewhere called "station".
    for (length in typed.size downTo 1) {
        val start = typed.take(length).joinToString(" ")
        val type = PLACE_TYPES.firstOrNull { type -> known[type].orEmpty().any { fold(it) == start } } ?: continue
        return TypeQuery(type, typed.drop(length).joinToString(" "))
    }
    return null
}

/** The kinds whose word in this language begins with what has been typed. */
fun typesBeginning(typed: String, word: (PlaceType) -> String, limit: Int = 3): List<PlaceType> {
    val start = fold(typed.trim())
    if (start.length < 2) return emptyList()
    return PLACE_TYPES.filter { fold(word(it)).startsWith(start) && fold(word(it)) != start }.take(limit)
}

/** What a list of results can be narrowed by. Each asks for something the map may or may not say of a place. */
enum class ResultFilter(val label: Int, private val test: (Place, LocalDateTime) -> Boolean) {
    OpenNow(R.string.filter_open, { place, now -> place.hours?.let { isOpen(it, now) } == true }),
    Takeaway(R.string.filter_takeaway, { place, _ -> place.extras["takeaway"] in YES_OR_ONLY }),
    Delivery(R.string.filter_delivery, { place, _ -> place.extras["delivery"] in YES_OR_ONLY }),
    Outdoor(R.string.filter_outdoor, { place, _ -> place.extras["outdoor_seating"]?.let { it != "no" } == true }),
    Wheelchair(R.string.filter_wheelchair, { place, _ -> place.extras["wheelchair"] == "yes" }),
    ;

    fun passes(place: Place, now: LocalDateTime) = test(place, now)

    /** Offered only where the map says it of at least one of them, so that no filter is certain to empty the list. */
    fun worthOffering(places: List<Place>, now: LocalDateTime) =
        if (this == OpenNow) places.any { it.hours != null } else places.any { passes(it, now) }
}

private val YES_OR_ONLY = setOf("yes", "only")

enum class ResultOrder(val label: Int) { Relevance(R.string.order_relevance), Distance(R.string.order_distance) }

/** The results as asked for: narrowed by every filter that is on, and in the chosen order. */
fun shown(
    places: List<Place>, filters: Set<ResultFilter>, order: ResultOrder, from: Point?, now: LocalDateTime,
): List<Place> {
    val kept = places.filter { place -> filters.all { it.passes(place, now) } }
    return if (order == ResultOrder.Distance && from != null) kept.sortedBy { distanceMetres(from, it.point) } else kept
}

/** A cuisine tag as words: "sushi;japanese_curry" reads "Sushi, japanese curry". */
fun cuisineWords(tag: String, word: (PlaceType) -> String): String = tag.split(';').map(String::trim).filter(String::isNotEmpty)
    .take(3)
    .joinToString(", ") { value ->
        PLACE_TYPES.firstOrNull { it.key == "cuisine" && value in it.values }?.let(word) ?: value.replace('_', ' ')
    }
    .replaceFirstChar(Char::uppercase)
