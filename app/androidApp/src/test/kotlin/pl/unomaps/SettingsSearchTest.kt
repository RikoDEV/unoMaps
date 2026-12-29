package pl.unomaps

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private val names = listOf("Motyw", "Głośność ostrzeżeń", "Dźwięk", "Budynki 3D")
    private val also = listOf("Ciemny Jasny", "", "Głosy, głośność i wibracje", "")

    private fun find(typed: String) = findSettings(typed, names, also)

    @Test
    fun namedBeforeOnlyMentioned() = assertEquals(listOf(1, 2), find("glosn"))

    @Test
    fun byAnyWordAndWithoutMarks() {
        assertEquals(listOf(0), find("ciemny"))
        assertEquals(listOf(2), find("DZWIEK"))
        assertEquals(listOf(1), find("ostrz głoś"))
        assertEquals(emptyList<Int>(), find("budynki głośność"))
    }

    @Test
    fun anotherEndingIfNothingElse() {
        assertEquals(listOf(2), find("dźwięki"))
        assertEquals(listOf(3), find("budynków"))
        assertEquals(emptyList<Int>(), find("zzzz"))
    }

    @Test
    fun nothingTypedFindsNothing() = assertEquals(emptyList<Int>(), find(" . "))

    @Test
    fun namesWithFigures() {
        assertEquals("Głośność ostrzeżeń", bare("Głośność ostrzeżeń: %1\$d%%"))
        assertTrue(likeness("Głośność ostrzeżeń: %1\$d%%").matches("Głośność ostrzeżeń: 80%"))
        assertFalse(likeness("Hasło").matches("Hasło ustawione"))
        assertTrue(likeness("Wysokość (m)").matches("Wysokość (m)"))
    }

    /** A setting nobody listed could not be found. */
    @Test
    fun everyRowCanBeFound() {
        val dir = File("src/main/kotlin/pl/unomaps")
        val row = Regex("""\b(?:SwitchRow|ChoiceRow|ButtonsRow|SliderRow|ActionRow|NumberRow|Field)\(\s*\w+,\s*(?:stringResource\()?R\.string\.(\w+)""")
        val rows = listOf("SettingsSheet", "TruckPage", "BackupPage", "ServersUi", "About")
            .flatMap { file -> row.findAll(File(dir, "$file.kt").readText()).map { it.groupValues[1] } }.toSet()
        assertTrue(rows.size > 40)
        val index = Regex("""R\.string\.(\w+)""").findAll(File(dir, "SettingsSearch.kt").readText()).map { it.groupValues[1] }.toSet()
        // Pages, found by their own names; one truck of several; and what is there only when a page could not be loaded.
        assertEquals(emptySet<String>(), rows - index - setOf("servers_find", "servers_retry", "truck_number", "privacy_title", "licences"))
    }
}
