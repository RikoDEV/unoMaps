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
}
