package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListedDetailsTest {
    private val line = "Café Łódka\tamenity=cafe\tWidok\t4\tWarszawa\t52.2300\t21.0100\tMo-Su 10:00-18:00\t+48 1\t\t\tcuisine=coffee_shop"
    private val cafe = Place("Cafe Lodka", "", Point(52.23003, 21.01004), kind = "amenity=cafe")

    @Test
    fun `a place takes what the list says of the same name close by`() {
        val filled = fill(listOf(cafe), listOfNotNull(parseListed(line))).single()
        assertEquals("Mo-Su 10:00-18:00", filled.hours)
        assertEquals("+48 1", filled.phone)
        assertEquals("coffee_shop", filled.extras["cuisine"])
        assertEquals("Widok 4, Warszawa", filled.detail)
    }

    @Test
    fun `another name, or the same one far off, gives nothing`() {
        val listed = listOfNotNull(parseListed(line))
        assertNull(fill(listOf(cafe.copy(name = "Other")), listed).single().hours)
        assertNull(fill(listOf(cafe.copy(point = Point(52.235, 21.01))), listed).single().hours)
    }
}
