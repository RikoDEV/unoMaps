package pl.unomaps

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceTest {
    @Test
    fun `whatever floats has one ground, and each level is its own`() {
        for ((dark, black) in listOf(false to false, true to false, true to true)) {
            val colours = levels(if (dark) darkColorScheme() else lightColorScheme(), dark, black)
            val floating = setOf(colours.surfaceContainerLowest, colours.surfaceContainerLow, colours.surfaceContainer)
            assertEquals(1, floating.size)
            assertEquals(4, (floating + colours.surface + colours.surfaceContainerHigh + colours.surfaceContainerHighest).size)
            if (black) assertEquals(Color.Black, colours.surface)
        }
    }
}
