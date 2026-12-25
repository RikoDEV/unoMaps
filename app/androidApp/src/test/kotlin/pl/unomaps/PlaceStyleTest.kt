package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceStyleTest {
    @Test
    fun `a tag gives its mark`() {
        assertEquals(PlaceLook.Fuel, lookOf("amenity=fuel"))
        assertEquals(PlaceLook.Shop, lookOf("shop=convenience"))
        assertEquals(PlaceLook.Workshop, lookOf("shop=car_repair"))
        assertEquals(PlaceLook.Town, lookOf("place=village"))
        assertEquals(PlaceLook.Spot, lookOf("street"))
        assertEquals(PlaceLook.Spot, lookOf(""))
    }

    @Test
    fun `the kind is read from each source and kept`() {
        val found = parsePhoton(
            """{"features":[{"geometry":{"coordinates":[21,52]},"properties":{"name":"A","osm_key":"amenity","osm_value":"cafe"}}]}""",
        ).single()
        assertEquals("amenity=cafe", found.kind)
        val tagged = parseOverpass("""{"elements":[{"lat":52,"lon":21,"tags":{"amenity":"fuel"}}]}""", "?", Point(52.0, 21.0))
        assertEquals("amenity=fuel", tagged.single().kind)
        assertEquals("amenity=cafe", placesFromJson(placesToJson(listOf(found))).single().kind)
        assertEquals("", placesFromJson("""[{"name":"Old","detail":"","lat":1,"lon":2}]""").single().kind)
    }

    @Test
    fun `only a text-only layer of places is taken over`() {
        val plain = """{"sources":{"omt":{"type":"vector","url":"u"}},"layers":[{"id":"poi","source":"omt","layout":{}}]}"""
        assertEquals("u", unmarkedSource(unnamed(plain))?.get("url").toString().trim('"'))
        val marked = plain.replace("\"layout\":{}", "\"layout\":{\"icon-image\":\"x\"}")
        assertNull(unmarkedSource(unnamed(marked)))
        assertNull(unmarkedSource("""{"sources":{},"layers":[]}"""))
    }
}
