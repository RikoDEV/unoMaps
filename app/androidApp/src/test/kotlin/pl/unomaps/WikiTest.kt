package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WikiTest {
    @Test
    fun `a summary gives the words, the page and the picture`() {
        val json = """{"extract":" A castle. ","content_urls":{"mobile":{"page":"https://pl.m.wikipedia.org/wiki/Zamek"}},
            "thumbnail":{"source":"https://upload.wikimedia.org/wikipedia/commons/a.jpg"}}"""
        assertEquals(
            Triple("A castle.", "https://pl.m.wikipedia.org/wiki/Zamek", "https://upload.wikimedia.org/wikipedia/commons/a.jpg"),
            parseArticle(json),
        )
        assertNull(parseArticle("""{"title":"Not found."}"""))
    }

    @Test
    fun `only photos on Commons are asked for, the place's own before its item's`() {
        assertEquals(
            listOf("File:Zamek w Malborku.jpg", "File:Brama+most.jpg", "Q42"),
            photosOf(mapOf(
                "wikidata" to "Q42", "wikimedia_commons" to "File:Zamek_w_Malborku.jpg",
                "image" to "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Brama+most.jpg/640px-Brama+most.jpg",
            )),
        )
        assertEquals(listOf("File:Pałac.jpg"), photosOf(mapOf("image" to "https://commons.wikimedia.org/wiki/File:Pa%C5%82ac.jpg")))
        assertEquals(
            emptyList<String>(),
            photosOf(mapOf("image" to "https://example.org/a.jpg", "wikimedia_commons" to "Category:Castles", "wikidata" to "42")),
        )
    }

    @Test
    fun `a photo is credited, and not shown without a licence`() {
        val json = """{"url":"https://a/b.jpg","page":"https://c/d","author":"Ann","licence":"CC BY 4.0"}"""
        assertEquals(Triple("https://a/b.jpg", "Ann · CC BY 4.0", "https://c/d"), parsePhoto(json))
        assertEquals("CC0", parsePhoto("""{"url":"https://a","page":"https://c","author":null,"licence":"CC0"}""")?.second)
        assertNull(parsePhoto("""{"url":"https://a","page":"https://c","author":"Ann"}"""))
    }
}
