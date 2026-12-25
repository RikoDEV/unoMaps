package pl.unomaps

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val cells = (1..25).map { "c$it" }
    private val warsaw = Box(52.0, 20.8, 52.4, 21.3)
    private fun store() = OfflineStore(folder.root)
    private fun region() = Region("a", "Warsaw", warsaw, cells, saved = 1, bytes = 2)

    private fun camera(id: String) = """{"id":"$id","lat":52.2,"lon":21.0}"""
    private fun marker(id: String, expires: Long) = """{"id":"$id","kind":"police","lat":52.2,"lon":21.0,"expires":$expires}"""
    private fun JSONObject.ids(of: String) = getJSONArray(of).let { list -> List(list.length()) { list.getJSONObject(it).getString("id") } }

    @Test
    fun aRegionComesBackAsSaved() {
        store().save(region())
        assertEquals(listOf(region()), store().regions())
        store().delete("a")
        assertEquals(emptyList<Region>(), store().regions())
    }

    @Test
    fun camerasAreKeptWithoutTheReportsBesideThem() {
        store().save(region())
        store().keep("a", Kept.Cameras, 0, """{"markers":[${marker("m", 100)}],"cameras":[${camera("n1")}],"sections":[]}""")
        val told = JSONObject(store().around(listOf("c3"), now = 0))
        assertEquals(listOf("n1"), told.ids("cameras"))
        assertEquals(emptyList<String>(), told.ids("markers"))
    }

    @Test
    fun theLastAnswerKeepsReportsOnlyUntilTheyRunOut() {
        store().remember("""{"markers":[${marker("old", 100)},${marker("fresh", 300)}],"cameras":[${camera("n2")}]}""")
        val told = JSONObject(store().around(listOf("elsewhere"), now = 200))
        assertEquals(listOf("fresh"), told.ids("markers"))
        assertEquals(listOf("n2"), told.ids("cameras"))
    }

    @Test
    fun truckLimitsAreGivenOnlyWhenEveryCellIsCovered() {
        store().save(region())
        // The first of two questions: cells 1 to 19.
        store().keep("a", Kept.Limits, 0, "[]")
        assertEquals(listOf("[]"), store().limits(listOf("c1", "c19")))
        assertNull(store().limits(listOf("c1", "c20")))
        store().keep("a", Kept.Limits, 1, "[]")
        assertNotNull(store().limits(listOf("c1", "c20")))
        assertNull(store().limits(listOf("elsewhere")))
    }

    @Test
    fun aBrokenFileCountsAsMissing() {
        folder.newFolder("broken").resolve("region.json").writeText("{")
        folder.root.resolve("last.json").writeText("nonsense")
        assertEquals(emptyList<Region>(), store().regions())
        JSONObject(store().around(cells, now = 0))
    }

    @Test
    fun tilesGoOnlyWhenNoAreaNeedsThem() {
        val store = store()
        store.save(region().copy(tiles = listOf("2/000/001.gph", "2/000/002.gph")))
        store.save(region().copy(id = "b", tiles = listOf("2/000/002.gph")))
        for (name in listOf("2/000/001.gph", "2/000/002.gph")) store.file(Held.Tiles, name)!!.apply { parentFile!!.mkdirs() }.writeText("x")
        store.file(Held.Tiles, "2/000/003.gph")!!.writeText("x")
        store.delete("a", alsoNeeded = setOf("2/000/003.gph"))
        assertEquals(true, store.file(Held.Tiles, "2/000/003.gph")!!.exists())
        assertEquals(false, store.file(Held.Tiles, "2/000/001.gph")!!.exists())
        assertEquals(true, store.file(Held.Tiles, "2/000/002.gph")!!.exists())
    }

    @Test
    fun onlyNamesOfTilesLeadToAFile() {
        for (wrong in listOf("../x.gph", "2/../../x.gph", "/2/000.gph", "2/000", "3/000.gph", "2\\000.gph")) {
            assertNull(wrong, store().file(Held.Tiles, wrong))
        }
        assertNotNull(store().file(Held.Tiles, "2/000/818/724.gph"))
    }

    @Test
    fun aListOfPlacesGoesWithItsIndex() {
        val store = store()
        store.save(region().copy(places = listOf("284_402.tsv.gz")))
        val list = store.file(Held.Places, "284_402.tsv.gz")!!.apply { parentFile!!.mkdirs(); writeText("x") }
        indexFile(list).writeText("x")
        store.save(region().copy(id = "b"))
        store.delete("b")
        assertEquals(true, indexFile(list).exists())
        store.delete("a")
        assertEquals(false, list.exists() || indexFile(list).exists())
        assertNull(store.file(Held.Places, "../284_402.tsv.gz"))
    }

    @Test
    fun aPinIsKeptAndCleared() {
        assertNull(store().pin)
        store().pin = "https://x/{z}/{x}/{y}.pbf"
        assertEquals("https://x/{z}/{x}/{y}.pbf", store().pin)
        store().pin = null
        assertNull(store().pin)
    }

    @Test
    fun aPinnedStyleDrawsFromTheDatedTiles() {
        val style = """{"sources":{"omt":{"type":"vector","url":"https://x/planet"},"other":{"url":"https://x/o"}},"layers":[]}"""
        val sources = JSONObject(pinned(style, "https://x/planet/1/{z}/{x}/{y}.pbf")).getJSONObject("sources")
        val tiles = sources.getJSONObject("omt")
        assertEquals("https://x/planet/1/{z}/{x}/{y}.pbf", tiles.getJSONArray("tiles").getString(0))
        assertTrue(!tiles.has("url"))
        assertEquals("https://x/o", sources.getJSONObject("other").getString("url"))
    }

    @Test
    fun tilesAreCountedDownToStreets() {
        // One tile a zoom for a box smaller than a street tile.
        assertEquals(OFFLINE_ZOOM + 1L, tileCount(Box(52.2001, 21.0001, 52.2002, 21.0002)))
        assertTrue(tileCount(warsaw) in 500..2_000)
        assertTrue(tileCount(Box(49.0, 14.1, 54.9, 24.2)) > OFFLINE_TILES)
    }
}
