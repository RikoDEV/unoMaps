package pl.unomaps

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {
    private val home = Place("Home", "", Point(52.0, 21.0), extras = mapOf("list" to "Home"))
    private val newHome = Place("New home", "", Point(50.0, 19.9), extras = mapOf("list" to "Home"))
    private val cafe = Place("Cafe", "", Point(51.0, 20.0), extras = mapOf("list" to "Starred"))
    private val van = Truck(2.5, 2.0, 6.0, 3.5, 2.0, 2, false, 120, true)
    private val lorry = van.copy(height = 4.0, weight = 40.0)

    private fun trip(start: Long) = JSONObject().put("start_ms", start).put("end_ms", start + 1000).put("metres", 900.0)
        .put("top_kmh", 50.0).put("known_metres", 1.0).put("brakes", 0).put("accelerations", 0).put("corners", 0)
        .put("speeding_points", 0).put("braking_points", 0).put("acceleration_points", 0).put("cornering_points", 0).put("score", 100)

    private fun trucks(vararg all: Truck) = JSONArray(all.map { it.toJson() }).toString()

    private fun again(stores: Map<String, Map<String, Any>>, trips: List<JSONObject> = emptyList()) =
        readBackup(backupText(backupBody(backedUp(stores), trips), 5, "1"))

    @Test
    fun comesBackAsItWas() {
        val stores = mapOf(
            "settings" to mapOf("theme" to 2, "share" to false, "sound" to "Muted", "saved" to placesToJson(listOf(home, cafe))),
            "community" to mapOf("nodes" to "https://a.example/ohttp"), "trucks" to mapOf("all" to trucks(van), "selected" to 0),
            "trips" to mapOf("events" to "12 police 1"), "reviews" to mapOf("reported" to setOf("x", "y")),
        )
        val read = again(stores, listOf(trip(1)))
        assertEquals(stores, read.stores)
        assertEquals(listOf(5L, 1L, 1L, 1L), listOf(read.made, read.trucks.toLong(), read.trips.size.toLong(), read.trips[0].getLong("start_ms")))
        assertEquals(2, read.places)
        assertTrue(read.servers)
    }

    @Test
    fun tokensAndReviewKeysStayBehind() {
        val kept = backedUp(mapOf("community" to mapOf("wallet" to "secret", "nodes" to "a"), "reviews" to mapOf("own" to "[]")))
        assertEquals(mapOf("nodes" to "a"), kept["community"])
        assertEquals(emptyMap<String, Any>(), kept["reviews"])
    }

    @Test
    fun whatTheAppCouldNotReadIsLeftOut() {
        val settings = JSONObject().put("theme", "dark").put("share", 1).put("speed", "not json").put("wallet", "x").put("saved", "[{}]")
        val body = JSONObject().put("settings", JSONObject().put("settings", settings).put("trips", JSONObject().put("events", "a b\n1 police 1")))
            .put("trips", JSONArray().put(JSONObject()).put(trip(3)))
        val read = readBackup(backupText(body, 1, "1"))
        assertEquals(mapOf("saved" to "[]"), read.stores["settings"])
        assertEquals("1 police 1", read.stores["trips"]!!["events"])
        assertEquals(1, read.trips.size)
    }

    @Test
    fun otherFilesAreRefused() {
        for (text in listOf("", "not json", "{}", """{"app":"unoMaps","format":1}""")) {
            assertThrows(NotABackup::class.java) { readBackup(text) }
        }
        assertThrows(NewerBackup::class.java) { readBackup("""{"app":"unoMaps","format":2,"settings":{}}""") }
    }

    @Test
    fun settingsAreReplacedAndWhatWasCollectedIsAddedTo() {
        val backup = again(
            mapOf(
                "settings" to mapOf("theme" to 1, "saved" to placesToJson(listOf(home)), "queries" to "old\nboth"),
                "trucks" to mapOf("all" to trucks(van), "selected" to 0),
            ),
        ).stores
        val now = backedUp(
            mapOf(
                "settings" to mapOf("theme" to 3, "share" to false, "saved" to placesToJson(listOf(newHome, cafe)), "queries" to "new\nboth"),
                "trucks" to mapOf("all" to trucks(lorry, van), "selected" to 0), "trips" to mapOf("events" to "9 police 1"),
            ),
        )
        val after = restored(backup, now)
        assertEquals(1, after["settings"]!!["theme"])
        assertFalse("share" in after["settings"]!!)
        // There is one home: the backup's.
        assertEquals(listOf(home, cafe), placesFromJson(after["settings"]!!["saved"] as String))
        assertEquals("new\nboth\nold", after["settings"]!!["queries"])
        assertEquals(trucks(van, lorry), after["trucks"]!!["all"])
        assertEquals("9 police 1", after["trips"]!!["events"])
    }

    @Test
    fun tripsOfBothOnceEachNewestFirst() {
        assertEquals(listOf(3L, 2L, 1L), allTrips(listOf(trip(3), trip(1)), listOf(trip(2), trip(1))).map { it.getLong("start_ms") })
    }

    @Test
    fun aPasswordOpensWhatItLocked() {
        val plain = backupText(backupBody(emptyMap(), listOf(trip(1))), 5, "1")
        val key = backupKey("zażółć gęślą", rounds = 1000)
        val file = lockBackup(plain, key)
        assertFalse("start_ms" in file)
        // The same words never give the same file.
        assertFalse(file == lockBackup(plain, key))
        val locked = LockedBackup.of(file)!!
        assertTrue(locked.madeWith(key))
        // Typed on a keyboard that writes accents apart.
        val typed = java.text.Normalizer.normalize("zażółć gęślą", java.text.Normalizer.Form.NFD)
        assertEquals(plain, locked.open(backupKey(typed, locked.salt, locked.rounds)))
        assertThrows(WrongPassword::class.java) { locked.open(backupKey("zazolc gesla", locked.salt, locked.rounds)) }
        assertFalse(locked.madeWith(backupKey("zażółć gęślą", rounds = 1000)))
    }

    @Test
    fun lockedFilesThatMakeNoSense() {
        assertEquals(null, LockedBackup.of("not json"))
        assertEquals(null, LockedBackup.of(backupText(backupBody(emptyMap(), emptyList()), 5, "1")))
        fun file(format: Int, rounds: Int, iv: String) =
            """{"app":"unoMaps","format":$format,"locked":{"salt":"AAAA","rounds":$rounds,"iv":"$iv","data":"AAAA"}}"""
        assertThrows(NewerBackup::class.java) { LockedBackup.of(file(2, 1000, "AAAA")) }
        assertThrows(NotABackup::class.java) { LockedBackup.of(file(1, 2_000_000_000, "AAAA")) }
        assertThrows(NotABackup::class.java) { LockedBackup.of(file(1, 1000, "?")) }
        assertThrows(WrongPassword::class.java) { LockedBackup.of(file(1, 1000, "AAAA"))!!.open(backupKey("x", rounds = 1)) }
    }

    @Test
    fun automaticCopiesWhenDue() {
        val hour = 3_600_000L
        assertFalse(backupDue(0, 0, 1000 * hour))
        assertTrue(backupDue(1, 0, 1000 * hour))
        assertFalse(backupDue(1, 990 * hour, 1000 * hour))
        assertTrue(backupDue(1, 979 * hour, 1000 * hour))
        assertFalse(backupDue(7, 900 * hour, 1000 * hour))
        // The clock was put back.
        assertTrue(backupDue(7, 2000 * hour, 1000 * hour))
    }

    /** A setting nobody thought of would be lost without a word. */
    @Test
    fun everySettingIsBackedUpOrLeftOutOnPurpose() {
        val put = Regex("""put(?:Int|String|Boolean|Long|Float|StringSet)\("([^"]+)"""")
        val names = File("src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { put.findAll(it.readText()) }.map { it.groupValues[1] }.toSet()
        assertTrue(names.size > 30)
        assertEquals(emptySet<String>(), names - BACKED_UP_NAMES - NOT_BACKED_UP)
    }
}
