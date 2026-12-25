package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceIndexTest {
    private fun listed(name: String, kind: String, lat: Double, street: String = "", number: String = "", town: String = "") =
        Listed(name, kind, street, number, town, lat, 21.0)

    @Test
    fun aLineOfTheImportersList() {
        val p = parseListed("Orlen\tamenity=fuel\tNasielska\t1\tZąbki\t52.24424\t21.09618\t24/7\t\t\thgv")!!
        assertEquals("Orlen" to true, p.name to p.hgv)
        assertEquals(Place("Orlen", "Nasielska 1, Ząbki", Point(52.24424, 21.09618), "24/7", kind = "amenity=fuel"), p.place())
        assertNull(parseListed("too\tshort"))
    }

    @Test
    fun anAddressIsCalledByItsStreetAndATownOnlyOnce() {
        val house = listed("", "", 52.0, "Długa", "5", "Wólka").place()
        assertEquals("Długa 5" to "Wólka", house.name to house.detail)
        assertEquals("", listed("Łódź", "place=city", 52.0, town = "Łódź").place().detail)
    }

    @Test
    fun polishLettersNeedNotBeTyped() {
        assertEquals("lodz zaba", fold("Łódź Żaba"))
        assertEquals("body:marsz* body:12a*", matching(" Marsz.  12a"))
        assertNull(matching(" - "))
        assertEquals("amenityfuel", tagWord("amenity:fuel"))
        assertEquals(tagWord("amenity=fuel"), tagWord("amenity:fuel"))
    }

    @Test
    fun aHouseNumberIsTakenWholeBeforeItIsTakenAsABeginning() {
        assertEquals("body:dluga* body:10", matching("Długa 10", wholeNumbers = true))
        val near = Point(52.0, 21.0)
        val found = listOf(
            listed("Bank", "amenity=bank", 52.0, "Długa", "100"),
            listed("Kiosk", "shop=kiosk", 52.001, "Długa", "10"),
            listed("", "", 52.01, "Długa", "10", "Łódź"),
        )
        assertEquals(listOf("Kiosk", "", "Bank"), ranked(found, "długa 10", near).map { it.name })
        assertEquals("", ranked(found, "dluga 10 lodz", near).first().name)
        val both = found + listed("", "", 51.9995, "Długa", "10/16")
        assertEquals("10/16", ranked(both, "dluga 10", near).first().number)
    }

    @Test
    fun theTownComesBeforeWhatIsNamedAfterIt() {
        val near = Point(52.0, 21.0)
        val found = listOf(
            listed("Pub Radom", "amenity=pub", 52.0),
            listed("Radomska", "street", 52.001),
            listed("Radom", "place=city", 51.4),
        )
        assertEquals(listOf("Radom", "Radomska", "Pub Radom"), ranked(found, "radom", near).map { it.name })
    }
}
