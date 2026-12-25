package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginDataTest {
    private val hashed: (String) -> String = { "#$it" }

    @Test
    fun aPluginsThingsAreMarkedAsItsOwn() {
        val area = pluginArea(
            "a.b",
            """{"markers":[{"id":"1:2","kind":"police","lat":52,"lon":21,"road":"A2","bearing":-90,"end":[52.1,21]}],
               "cameras":[{"id":"n5","lat":52,"lon":21,"limit":50}],
               "sections":[{"id":"s","length":100,"limit":9999,"shape":[[52,21],[52.1,21]]}]}""",
            hashed,
        )!!
        assertEquals(listOf("p:a.b:1:2", "p:a.b:n5"), area.spots.map { it.id })
        assertEquals("#A2", area.spots[0].road)
        assertEquals(270.0, area.spots[0].bearing)
        assertEquals(50u, area.spots[1].limit)
        assertEquals("p:a.b:s", area.sections.single().id)
        assertNull(area.sections.single().limit)
        assertEquals(setOf("p:a.b:1:2"), area.ends.keys)
        assertEquals("a.b", pluginOf("p:a.b:1:2"))
        assertEquals("1:2", idAtPlugin("p:a.b:1:2"))
        assertNull(pluginOf("n5"))
    }

    @Test
    fun whatCannotBeShownIsLeftOut() {
        val area = pluginArea(
            "a.b",
            """{"markers":[{"id":"","kind":"police","lat":52,"lon":21},{"id":"far","kind":"police","lat":520,"lon":21}],
               "sections":[{"id":"short","length":100,"shape":[[52,21]]}]}""",
            hashed,
        )!!
        assertEquals(0, area.spots.size + area.sections.size)
        assertNull(pluginArea("a.b", "not json", hashed))
        assertNull(pluginArea("a.b", """{"markers":[{"id":"1"}]}""", hashed))
        assertNull(pluginArea("a.b", "{}" + " ".repeat(300_000), hashed))
    }

    @Test
    fun aDescriptionNeedsAVersion() {
        assertEquals(PluginSays(true, false, null), pluginSays("""{"version":1,"reports":true,"settings":null}"""))
        assertNull(pluginSays("""{"reports":true}"""))
    }
}
