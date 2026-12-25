package pl.unomaps

import java.time.LocalDateTime

/*
 * What people type to find a kind of thing and not one thing by its name ("sushi", "apteka"), and what narrows and
 * orders what was found.
 */

/**
 * A kind of place that can be asked for by a word. `key` and `values` say which OpenStreetMap tags are of it;
 * `words` are what is typed for it, the English one first and the Polish one second.
 */
class PlaceType(val key: String, val values: List<String>, val words: List<String>) {
    /** The Overpass filter that asks for it. A cuisine tag may hold several, so it is looked for within. */
    val filter: String = if (key == "cuisine") "[\"cuisine\"~\"${values.joinToString("|")}\"]"
    else "[\"$key\"~\"^(${values.joinToString("|")})$\"]"

    /** The word for it in the reader's language. */
    fun word(polish: Boolean) = words[if (polish) 1 else 0]
}

private fun cuisine(value: String, english: String, polish: String, vararg also: String) =
    PlaceType("cuisine", listOf(value), listOf(english, polish, *also))

private fun amenity(values: String, english: String, polish: String, vararg also: String) =
    PlaceType("amenity", values.split('|'), listOf(english, polish, *also))

private fun shop(values: String, english: String, polish: String, vararg also: String) =
    PlaceType("shop", values.split('|'), listOf(english, polish, *also))

val PLACE_TYPES = listOf(
    cuisine("sushi", "sushi", "sushi"),
    cuisine("pizza", "pizza", "pizza", "pizzeria"),
    cuisine("kebab", "kebab", "kebab"),
    cuisine("burger", "burger", "burgery", "burgers"),
    cuisine("ramen", "ramen", "ramen"),
    cuisine("chinese", "chinese", "chińska"),
    cuisine("italian", "italian", "włoska"),
    cuisine("indian", "indian", "indyjska"),
    cuisine("thai", "thai", "tajska"),
    cuisine("vietnamese", "vietnamese", "wietnamska"),
    cuisine("asian", "asian", "azjatycka"),
    cuisine("ice_cream", "ice cream", "lody"),
    amenity("restaurant", "restaurant", "restauracja", "restaurants", "restauracje"),
    amenity("cafe", "cafe", "kawiarnia", "coffee", "kawa"),
    amenity("bar|pub", "bar", "bar", "pub"),
    amenity("fast_food", "fast food", "fast food"),
    amenity("pharmacy", "pharmacy", "apteka"),
    amenity("atm", "atm", "bankomat"),
    amenity("bank", "bank", "bank"),
    amenity("fuel", "fuel", "paliwo", "petrol", "gas station", "stacja paliw"),
    amenity("parking", "parking", "parking"),
    amenity("charging_station", "charging", "ładowarka", "ev charging"),
    amenity("hospital", "hospital", "szpital"),
    amenity("car_wash", "car wash", "myjnia"),
    shop("supermarket|convenience", "supermarket", "sklep spożywczy", "groceries", "sklep"),
    shop("bakery", "bakery", "piekarnia"),
    shop("car_repair", "mechanic", "mechanik", "warsztat"),
    PlaceType("tourism", listOf("hotel", "motel", "hostel", "guest_house"), listOf("hotel", "hotel", "nocleg")),
    PlaceType("tourism", listOf("museum"), listOf("museum", "muzeum")),
    PlaceType("leisure", listOf("park"), listOf("park", "park")),
)

/** A query that asks for a kind of place, and where if it goes on to say: "sushi łódź". */
data class TypeQuery(val type: PlaceType, val where: String)

/** Null for a query that is not about a kind of place. */
fun readQuery(query: String): TypeQuery? {
    val typed = words(query)
    if (typed.isEmpty()) return null
    // The longest word for a type first, so that "gas station" is not read as "gas" somewhere called "station".
    for (length in typed.size downTo 1) {
        val start = typed.take(length).joinToString(" ")
        val type = PLACE_TYPES.firstOrNull { type -> type.words.any { fold(it) == start } } ?: continue
        return TypeQuery(type, typed.drop(length).joinToString(" "))
    }
    return null
}

/** The kinds whose word in this language begins with what has been typed. */
fun typesBeginning(typed: String, polish: Boolean, limit: Int = 3): List<PlaceType> {
    val start = fold(typed.trim())
    if (start.length < 2) return emptyList()
    return PLACE_TYPES.filter { fold(it.word(polish)).startsWith(start) && fold(it.word(polish)) != start }.take(limit)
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
fun cuisineWords(tag: String, polish: Boolean): String = tag.split(';').map(String::trim).filter(String::isNotEmpty)
    .take(3)
    .joinToString(", ") { value ->
        PLACE_TYPES.firstOrNull { it.key == "cuisine" && value in it.values }?.word(polish) ?: value.replace('_', ' ')
    }
    .replaceFirstChar(Char::uppercase)
