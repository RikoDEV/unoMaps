package pl.unomaps

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils

/** The choice is saved by ordinal, so new ones go at the end; [shown] is the order they are offered in. */
enum class ThemeMode(val label: Int, val short: Int, val icon: Int) {
    System(R.string.theme_system, R.string.theme_short_system, R.drawable.ic_s_auto),
    Light(R.string.theme_light, R.string.theme_short_light, R.drawable.ic_s_sun),
    Dark(R.string.theme_dark, R.string.theme_short_dark, R.drawable.ic_s_moon),
    Auto(R.string.theme_auto, R.string.theme_short_auto, R.drawable.ic_s_sunrise),
    /** Dark, with the pixels of an OLED screen turned off wherever there is nothing to show. */
    Black(R.string.theme_black, R.string.theme_short_black, R.drawable.ic_theme),
    ;

    companion object {
        val shown = listOf(System, Light, Dark, Black, Auto)
    }
}

/** What the colours are made of: the phone's own, or one `hue` of Material's colour wheel. Saved by ordinal too. */
enum class Accent(val label: Int, val hue: Float) {
    System(R.string.accent_system, 0f),
    Teal(R.string.accent_teal, 180f),
    Blue(R.string.colour_blue, 262f),
    Purple(R.string.accent_purple, 305f),
    Pink(R.string.accent_pink, 355f),
    Orange(R.string.accent_orange, 50f),
    Amber(R.string.accent_amber, 85f),
    Green(R.string.accent_green, 140f),
    ;

    /** The colour itself, as shown to choose it by. */
    val spot get() = tone(hue, 48f, 40)

    companion object {
        /** Before Android 12 a phone has no colours of its own. */
        val shown = entries.filter { it != System || Build.VERSION.SDK_INT >= 31 }
    }
}

/** How large the map writes the numbers of buildings, against its style. Saved by ordinal too. */
enum class NumberSize(val label: Int, val times: Double) {
    Small(R.string.size_small, 0.8),
    Normal(R.string.size_normal, 1.0),
    Large(R.string.size_large, 1.4),
    Largest(R.string.size_largest, 1.8),
}

/** Theme and accent, glass or not, and the size of building numbers. Held here, as the bubble and the car's screen are coloured by them too. */
object Appearance {
    var mode by mutableStateOf(ThemeMode.System)
        private set
    private var wanted by mutableStateOf(Accent.System)
    var numbers by mutableStateOf(NumberSize.Normal)
        private set
    /** Whether what lies on the map lets it through, blurred. */
    var glass by mutableStateOf(true)
        private set

    val accent get() = if (wanted in Accent.shown) wanted else Accent.Teal
    val black get() = mode == ThemeMode.Black

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(context: Context) {
        val saved = prefs(context)
        mode = ThemeMode.entries.getOrElse(saved.getInt("theme", 0)) { ThemeMode.System }
        wanted = Accent.entries.getOrElse(saved.getInt("accent", 0)) { Accent.System }
        numbers = NumberSize.entries.getOrElse(saved.getInt("numbers", NumberSize.Normal.ordinal)) { NumberSize.Normal }
        // Copying and blurring the map all the time is much to ask of the weakest phones.
        glass = saved.getBoolean("glass", !context.getSystemService(ActivityManager::class.java).isLowRamDevice)
    }

    fun choose(context: Context, glass: Boolean) {
        this.glass = glass
        prefs(context).edit().putBoolean("glass", glass).apply()
    }

    fun choose(context: Context, numbers: NumberSize) {
        this.numbers = numbers
        prefs(context).edit().putInt("numbers", numbers.ordinal).apply()
    }

    fun choose(context: Context, mode: ThemeMode = this.mode, accent: Accent = this.wanted) {
        this.mode = mode
        wanted = accent
        prefs(context).edit().putInt("theme", mode.ordinal).putInt("accent", accent.ordinal).apply()
    }
}

/** A colour by Material's hue, chroma and tone; tones forty apart can always be read one on the other. */
private fun tone(hue: Float, chroma: Float, tone: Int) = Color(ColorUtils.M3HCTToColor(hue, chroma, tone.toFloat()))

/** The roles Material makes of one hue, as Android does of a wallpaper, only fuller in the accent itself. */
private fun made(hue: Float, dark: Boolean): ColorScheme {
    fun main(t: Int) = tone(hue, 48f, t)
    fun soft(t: Int) = tone(hue, 16f, t)
    fun third(t: Int) = tone((hue + 60) % 360, 24f, t)
    fun grey(t: Int) = tone(hue, 6f, t)
    fun tinted(t: Int) = tone(hue, 8f, t)
    return if (dark) darkColorScheme(
        primary = main(80), onPrimary = main(20), primaryContainer = main(30), onPrimaryContainer = main(90),
        inversePrimary = main(40), secondary = soft(80), onSecondary = soft(20), secondaryContainer = soft(30),
        onSecondaryContainer = soft(90), tertiary = third(80), onTertiary = third(20), tertiaryContainer = third(30),
        onTertiaryContainer = third(90), background = grey(6), onBackground = grey(90), surface = grey(6),
        onSurface = grey(90), surfaceVariant = tinted(30), onSurfaceVariant = tinted(80), surfaceTint = main(80),
        inverseSurface = grey(90), inverseOnSurface = grey(20), outline = tinted(60), outlineVariant = tinted(30),
        surfaceDim = grey(6), surfaceBright = grey(24), surfaceContainerLowest = grey(4), surfaceContainerLow = grey(10),
        surfaceContainer = grey(12), surfaceContainerHigh = grey(17), surfaceContainerHighest = grey(22),
    ) else lightColorScheme(
        primary = main(40), onPrimary = main(100), primaryContainer = main(90), onPrimaryContainer = main(10),
        inversePrimary = main(80), secondary = soft(40), onSecondary = soft(100), secondaryContainer = soft(90),
        onSecondaryContainer = soft(10), tertiary = third(40), onTertiary = third(100), tertiaryContainer = third(90),
        onTertiaryContainer = third(10), background = grey(98), onBackground = grey(10), surface = grey(98),
        onSurface = grey(10), surfaceVariant = tinted(90), onSurfaceVariant = tinted(30), surfaceTint = main(40),
        inverseSurface = grey(20), inverseOnSurface = grey(95), outline = tinted(50), outlineVariant = tinted(80),
        surfaceDim = grey(87), surfaceBright = grey(98), surfaceContainerLowest = grey(100), surfaceContainerLow = grey(96),
        surfaceContainer = grey(94), surfaceContainerHigh = grey(92), surfaceContainerHighest = grey(90),
    )
}

/** The colours chosen, for a dark screen or a light one. */
fun appColours(context: Context, dark: Boolean): ColorScheme {
    // A motorcycle's contrast is not left to a wallpaper, and nothing on it is grey: black on white, or white on black.
    if (Rider.on) {
        val ground = if (dark) Color.Black else Color.White
        val ink = if (dark) Color.White else Color.Black
        return made(Accent.Teal.hue, dark).copy(
            surface = ground, surfaceContainerLowest = ground, surfaceContainerLow = ground, surfaceContainer = ground,
            onSurface = ink, onSurfaceVariant = ink, outline = ink, primary = if (dark) Color(0xFF64FFDA) else Color(0xFF00463C),
        )
    }
    val accent = Appearance.accent
    val colours = when {
        accent != Accent.System || Build.VERSION.SDK_INT < 31 -> made(accent.hue, dark)
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
    return levels(colours, dark, Appearance.black)
}

/**
 * Four grounds and no more, whichever of its own a part of Material asks for: the page (surface), what floats over a page
 * or the map (the three lower containers), a card or a menu on either (High), and what is set into a card (Highest).
 */
internal fun levels(colours: ColorScheme, dark: Boolean, black: Boolean): ColorScheme {
    // In the dark the lowest one is darker than the map itself: what floats over it would sink into it.
    val floating = if (!dark) colours.surfaceContainerLowest
    else if (black) colours.surfaceContainerLow else colours.surfaceContainer
    val page = if (dark && black) Color.Black else colours.surface
    return colours.copy(
        background = page, surface = page, surfaceDim = if (dark && black) page else colours.surfaceDim,
        surfaceContainerLowest = floating, surfaceContainerLow = floating, surfaceContainer = floating,
    )
}
