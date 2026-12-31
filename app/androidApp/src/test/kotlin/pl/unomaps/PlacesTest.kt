package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlacesTest {
    private val warsaw = Point(52.2297, 21.0122)

    @Test fun photonUsesNameAndAddress() {
        val places = parsePhoton(
            """{"features":[
              {"geometry":{"coordinates":[21.006,52.2318]},"properties":{"name":"Pałac Kultury","street":"Plac Defilad","housenumber":"1","city":"Warszawa"}},
              {"geometry":{"coordinates":[21.0,52.2]},"properties":{"street":"Złota","housenumber":"44","city":"Warszawa","country":"Polska"}},
              {"properties":{"name":"no geometry"}},
              {"geometry":{"coordinates":[21.0,52.2]},"properties":{}}
            ]}""",
        )
        assertEquals(listOf("Pałac Kultury", "Złota 44, Warszawa"), places.map { it.name })
        assertEquals("Plac Defilad 1, Warszawa", places[0].detail)
        assertEquals(Point(52.2318, 21.006), places[0].point)
    }

    @Test fun photonDropsRepeats() {
        val one = """{"geometry":{"coordinates":[21.0,52.2]},"properties":{"name":"Same","city":"Warszawa"}}"""
        assertEquals(1, parsePhoton("""{"features":[$one,$one]}""").size)
    }

    @Test fun overpassSortsByDistanceAndReadsWays() {
        val places = parseOverpass(
            """{"elements":[
              {"type":"node","lat":52.30,"lon":21.01,"tags":{"name":"Far"}},
              {"type":"way","center":{"lat":52.2300,"lon":21.0125},"tags":{"brand":"Orlen","opening_hours":"24/7"}},
              {"type":"way","tags":{"name":"no position"}}
            ]}""",
            "Fuel",
            warsaw,
        )
        assertEquals(listOf("Orlen", "Far"), places.map { it.name })
        assertEquals("24/7", places[0].hours)
        assertNull(places[0].phone)
    }

    @Test fun aHouseNumberIsNeverAloneInTheDetail() {
        fun detail(tags: String) =
            parseOverpass("""{"elements":[{"type":"node","lat":52.0,"lon":21.0,"tags":{$tags}}]}""", "Fuel", warsaw)[0].detail
        assertEquals("", detail(""" "addr:housenumber":"1" """))
        assertEquals("Zabierzów 1", detail(""" "addr:housenumber":"1","addr:place":"Zabierzów" """))
        assertEquals("Zabierzów 1", detail(""" "addr:housenumber":"1","addr:city":"Zabierzów" """))
        assertEquals("Zabierzów 1, Bochnia", detail(""" "addr:housenumber":"1","addr:place":"Zabierzów","addr:city":"Bochnia" """))
    }

    @Test fun distances() {
        assertEquals(111_195.0, distanceMetres(Point(0.0, 0.0), Point(1.0, 0.0)), 1.0)
        assertEquals("40 m", formatDistance(42.0))
        assertEquals("1.5 km", formatDistance(1500.0, java.util.Locale.ROOT))
        assertEquals("1,5 km", formatDistance(1500.0, java.util.Locale.forLanguageTag("pl")))
        assertEquals("12 km", formatDistance(12_345.0))
    }
}
