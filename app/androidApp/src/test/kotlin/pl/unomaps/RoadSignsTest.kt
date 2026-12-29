package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoadSignsTest {
    private fun plate(name: String, country: String?, roadClass: String = "primary") = plateOf(name, country, roadClass)

    @Test
    fun polishRoads() {
        for (red in listOf("A2", "S7", "49", "8")) assertEquals(red, Plate.Red, plate(red, "PL"))
        assertEquals(Plate.Yellow, plate("719", "PL"))
        assertEquals(Plate.Green, plate("E 67", "PL"))
    }

    @Test
    fun theSameNumberElsewhere() {
        assertEquals(Plate.BlueHexagon, plate("A 9", "DE"))
        assertEquals(Plate.Yellow, plate("B 2", "DE"))
        assertEquals(Plate.Blue, plate("49", "CZ"))
        assertEquals(Plate.Red, plate("D1", "CZ"))
        assertEquals(Plate.Yellow, plate("D 906", "FR"))
        assertEquals(Plate.Blue, plate("A1(M)", "GB", "motorway"))
        assertEquals(Plate.GreenYellow, plate("A1", "GB", "trunk"))
        assertEquals(Plate.White, plate("A40", "GB"))
        assertEquals(Plate.White, plate("49", null))
        assertEquals(Plate.White, plate("E 67", "US"))
    }

    @Test
    fun aStreetIsNoNumber() {
        for (name in listOf("3 Maja", "Toruńska", "Via Baltica", "Aleja 29 Listopada", "")) assertNull(name, plate(name, "PL"))
        // Named first, it is shown by its name.
        assertNull(signOf(listOf("Krakowska", "677"), "PL", "secondary"))
    }

    @Test
    fun oneSignForARoadOfSeveralNumbers() {
        fun shown(country: String, vararg names: String) = signOf(names.toList(), country, "motorway")?.number
        assertEquals("S8", shown("PL", "S8", "E 67", "Toruńska"))
        assertEquals("S8", shown("PL", "E 67", "S8"))
        assertEquals("E 6", shown("SE", "E 6"))
        // A road of its own there, not a European route.
        assertEquals("E903", shown("CY", "E903", "A1"))
    }

    @Test
    fun theCountryOfEachPieceOfARoute() {
        val answer = """{"shape":"_p~iF~ps|U_ulLnnqC_mqNvxq`@","admins":[{"country_code":"PL"},{"country_code":"CZ"}],"edges":[
            {"begin_shape_index":0,"end_shape_index":1,"road_class":"primary","names":["46"],"end_node":{"admin_index":0}},
            {"begin_shape_index":1,"end_shape_index":2,"road_class":"primary","names":["46"],"end_node":{"admin_index":1}}]}"""
        assertEquals(listOf(Plate.Red, Plate.Blue), parseRoads(answer).map { it.sign?.plate })
    }
}
