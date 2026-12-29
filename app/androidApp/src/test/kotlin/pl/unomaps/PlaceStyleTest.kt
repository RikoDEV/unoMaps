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

    @Test
    fun `only the numbers of buildings change their size`() {
        for (theme in listOf("light", "dark")) {
            val style = java.io.File("src/main/assets/style-$theme.json").readText()
            fun sizes(text: String) = org.json.JSONObject(text).getJSONArray("layers").let { layers ->
                (0 until layers.length()).map(layers::getJSONObject)
                    .associate { it.getString("id") to it.optJSONObject("layout")?.opt("text-size")?.toString() }
            }
            val before = sizes(style)
            val after = sizes(numbered(style, 1.8))
            assertEquals(before - "house", after - "house")
            assertEquals(before.getValue("house")!!.toDouble() * 1.8, after.getValue("house")!!.toDouble(), 0.001)
        }
    }

    @Test
    fun `the black map is grey on black`() {
        fun style(ground: String, water: String, road: String, wide: String) =
            """{"layers":[{"id":"bg","type":"background","paint":{"background-color":"$ground"}},""" +
                """{"id":"sea","type":"fill","source-layer":"water","paint":{"fill-color":"$water"}},""" +
                """{"id":"road","type":"line","paint":{"line-color":["match",["get","class"],"motorway","$road","$ground"],"line-width":$wide}}]}"""
        assertEquals(style("#000000", "#1f1f1f", "#ffffff", "2"), blackened(style("#333333", "#0f2a40", "#fff", "2")))
    }

    @Test
    fun `a road darker than its ground is still seen, its edge is not`() {
        fun style(ground: String, road: String, edge: String) =
            """{"layers":[{"id":"bg","type":"background","paint":{"background-color":"$ground"}},""" +
                """{"id":"a","type":"line","source-layer":"transportation","paint":{"line-color":"$road"}},""" +
                """{"id":"a-casing","type":"line","source-layer":"transportation","paint":{"line-color":"$edge"}}]}"""
        assertEquals(style("#000000", "#383838", "#000000"), blackened(style("#45516e", "#3c4357", "#222222")))
    }

    @Test
    fun `colours are read as styles write them`() {
        assertEquals(1.0, brightness("#fff")!!.first, 0.001)
        assertEquals(0.2126, brightness("hsl(0, 100%, 50%)")!!.first, 0.001)
        assertEquals(0.7152, brightness("rgb(0,255,0)")!!.first, 0.001)
        assertEquals(0.5, brightness("rgba(0,0,0,0.5)")!!.second, 0.001)
        assertNull(brightness("motorway"))
    }
}
