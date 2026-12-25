package pl.unomaps

import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CacheTest {
    private val folder = Files.createTempDirectory("cache").toFile()
    private var time = 1_000_000_000_000L
    private var asked = 0

    private fun cache() = AnswerCache(folder, now = { time })

    private fun AnswerCache.ask(answer: String?, keep: Boolean = true) = runBlocking {
        get("search", "q=sushi", fresh = 1000, keep = { keep }) {
            asked++
            answer?.toByteArray() ?: throw IOException("nobody there")
        }.decodeToString()
    }

    @Test
    fun aFreshAnswerIsNotAskedForAgainEvenByTheNextLaunch() {
        assertEquals("one", cache().ask("one"))
        time += 999
        assertEquals("one", cache().ask("two"))
        assertEquals(1, asked)
        time += 2
        assertEquals("two", cache().ask("two"))
    }

    @Test
    fun anOldAnswerStandsInWhereNobodyAnswers() {
        val cache = cache()
        cache.ask("one")
        time += 60_000
        assertEquals("one", cache.ask(null))
        time += 8L * 24 * 60 * 60_000
        assertThrows(IOException::class.java) { cache.ask(null) }
    }

    @Test
    fun whatIsNotWholeOrIsForgottenIsAskedForAgain() {
        val cache = cache()
        cache.ask("part", keep = false)
        assertEquals("whole", cache.ask("whole"))
        cache.forget("search")
        assertEquals("anew", cache.ask("anew"))
        assertEquals(3, asked)
    }
}
