package pl.unomaps

import java.time.DayOfWeek
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchTest {
    // The resource arrays, in the order of PLACE_TYPES.
    private val names = listOf(
        "sushi",
        "pizza",
        "kebab",
        "burger",
        "ramen",
        "chinese",
        "italian",
        "indian",
        "thai",
        "vietnamese",
        "asian",
        "ice_cream",
        "restaurant",
        "cafe",
        "bar",
        "fast_food",
        "pharmacy",
        "atm",
        "bank",
        "fuel",
        "parking",
        "charging",
        "hospital",
        "car_wash",
        "supermarket",
        "bakery",
        "mechanic",
        "hotel",
        "museum",
        "park",
    )
    private val english: (PlaceType) -> String = { strings("values", "place_" + names[PLACE_TYPES.indexOf(it)]).first() }
    private val polish: (PlaceType) -> String = { strings("values-pl", "place_" + names[PLACE_TYPES.indexOf(it)]).first() }
    private val known = PLACE_TYPES.zip(names).associate { (type, name) ->
        type to strings("values", "place_$name") + strings("values-pl", "place_$name")
    }

    // A Tuesday that is no holiday.
    private val noon = LocalDateTime.of(2026, 11, 17, 12, 0)

    private fun place(name: String, lat: Double = 52.0, hours: String? = null, vararg extras: Pair<String, String>) =
        Place(name, "", Point(lat, 21.0), hours = hours, extras = extras.toMap())

    @Test
    fun aQueryForAKindIsReadInEitherLanguage() {
        assertEquals("cuisine" to "", readQuery("Sushi", known)?.let { it.type.key to it.where })
        assertEquals("wieliczka", readQuery("sushi Wieliczka", known)?.where)
        assertEquals(listOf("pharmacy"), readQuery("apteka", known)?.type?.values)
        assertEquals(listOf("chinese"), readQuery("chinska", known)?.type?.values)
        assertEquals(listOf("fuel"), readQuery("gas station", known)?.type?.values)
        assertNull(readQuery("Marszałkowska 10", known))
        assertNull(readQuery("sushimaster", known))
        assertEquals("[\"cuisine\"~\"sushi\"]", readQuery("sushi", known)?.type?.filter)
    }

    @Test
    fun wordsAreCompletedToKinds() {
        assertEquals(listOf("sushi"), typesBeginning("sus", english).map(english))
        assertEquals(listOf("apteka"), typesBeginning("apt", polish).map(polish))
        assertEquals(emptyList<PlaceType>(), typesBeginning("s", english))
    }

    @Test
    fun whenItClosesAndOpens() {
        assertEquals(Opening(true, noon.withHour(21)), opening("Mo-Su 10:00-21:00", noon))
        assertEquals(Opening(false, noon.withHour(16)), opening("Mo-Su 16:00-21:00", noon))
        // Past midnight is one stretch, not two.
        assertEquals(Opening(true, noon.plusDays(1).withHour(2)), opening("Mo-Su 12:00-02:00", noon))
        assertEquals(Opening(true, null), opening("24/7", noon))
        assertNull(opening("sunrise-sunset", noon))
        assertEquals(DayOfWeek.SUNDAY to "", week("Mo-Sa 09:00-17:00")?.last())
        assertEquals("09:00–17:00", week("Mo-Sa 09:00-17:00")?.first()?.second)
    }

    @Test
    fun resultsAreNarrowedAndOrdered() {
        val near = place("near", 52.001, "Mo-Su 10:00-21:00", "takeaway" to "yes")
        val far = place("far", 52.1, "Mo-Su 16:00-21:00", "takeaway" to "no")
        val unknown = place("unknown", 52.2)
        val all = listOf(far, unknown, near)
        val from = Point(52.0, 21.0)
        assertEquals(all, shown(all, emptySet(), ResultOrder.Relevance, from, noon))
        assertEquals(listOf(near, far, unknown), shown(all, emptySet(), ResultOrder.Distance, from, noon))
        assertEquals(listOf(near), shown(all, setOf(ResultFilter.OpenNow), ResultOrder.Relevance, from, noon))
        assertEquals(listOf(near), shown(all, setOf(ResultFilter.Takeaway), ResultOrder.Relevance, from, noon))
        assertEquals(false, ResultFilter.Delivery.worthOffering(all, noon))
    }

    @Test
    fun homeHoldsOnePlaceAndAPlaceIsOnOneList() {
        val a = place("a")
        val b = place("b", 52.5)
        var saved = putOnList(emptyList(), a, SavedList.Home)
        saved = putOnList(saved, b, SavedList.Home)
        assertEquals(listOf("b" to SavedList.Home), saved.map { it.name to it.list })
        saved = putOnList(saved, b, SavedList.WantToGo)
        assertEquals(listOf("b" to SavedList.WantToGo), saved.map { it.name to it.list })
        assertEquals(SavedList.WantToGo, placesFromJson(placesToJson(saved)).single().list)
        assertEquals(emptyList<Place>(), putOnList(saved, b, null))
        assertEquals(SavedList.Starred, a.list)
    }

    @Test
    fun theTagsOfAPlaceAreReadFromEachSource() {
        val answer = """{"elements":[{"type":"node","id":7,"lat":52,"lon":21,
            "tags":{"amenity":"restaurant","cuisine":"sushi;ramen","contact:menu":"https://m.example"}}]}"""
        val tagged = parseOverpass(answer, "?", Point(52.0, 21.0)).single()
        assertEquals("node/7", tagged.extras["osm"])
        assertEquals("https://m.example", tagged.extras["menu"])
        assertEquals("Sushi, ramen", cuisineWords(tagged.extras.getValue("cuisine"), english))
        val listed = parseListed("A\tamenity=restaurant\t\t\t\t52\t21\t\t\t\t\tcuisine=sushi\u001ftakeaway=yes")!!
        assertEquals(mapOf("cuisine" to "sushi", "takeaway" to "yes"), listed.place().extras)
    }

    @Test
    fun wordsHeard() {
        assertEquals("Dworzec Centralny", heardWords(listOf(" ", null, " Dworzec Centralny ")))
        assertEquals(null, heardWords(emptyList()))
        assertEquals(null, heardWords(null))
    }
}
