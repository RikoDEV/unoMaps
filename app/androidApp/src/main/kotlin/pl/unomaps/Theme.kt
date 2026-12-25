package pl.unomaps

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.Instant
import kotlinx.coroutines.delay

// New modes go at the end: the setting is stored by position.
enum class ThemeMode(val label: Int) {
    System(R.string.theme_system), Light(R.string.theme_light), Dark(R.string.theme_dark), Auto(R.string.theme_auto)
}

@Composable
fun ThemeMode.isDark(where: Point): Boolean = when (this) {
    ThemeMode.Auto -> {
        var night by remember { mutableStateOf(isNight(Instant.now(), where)) }
        LaunchedEffect(where) {
            while (true) {
                night = isNight(Instant.now(), where)
                delay(60_000)
            }
        }
        night
    }
    ThemeMode.System -> isSystemInDarkTheme()
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    // Our own teal rather than the wallpaper's colours, so the map controls look the same on every phone.
    val colors = if (dark) {
        darkColorScheme(
            primary = Color(0xFF5DDBC6), onPrimary = Color(0xFF00382F), primaryContainer = Color(0xFF005045),
            onPrimaryContainer = Color(0xFF7CF8E2), secondaryContainer = Color(0xFF334B46),
            onSecondaryContainer = Color(0xFFCCE8E1), surface = Color(0xFF101414), surfaceContainerLowest = Color(0xFF1F2423),
            surfaceContainer = Color(0xFF1D2120), surfaceContainerHigh = Color(0xFF272B2A), onSurface = Color(0xFFE0E3E1),
            // Without these, sheets and outlines fall back to the library's purple-tinted greys.
            surfaceContainerLow = Color(0xFF191D1C), surfaceContainerHighest = Color(0xFF323635),
            surfaceVariant = Color(0xFF3F4946), onSurfaceVariant = Color(0xFFBEC9C5), outline = Color(0xFF899390),
            outlineVariant = Color(0xFF3F4946),
        )
    } else {
        expressiveLightColorScheme().copy(
            primary = Color(0xFF006B5C), onPrimary = Color.White, primaryContainer = Color(0xFF9EF2DF),
            onPrimaryContainer = Color(0xFF00201B), secondaryContainer = Color(0xFFCCE8E1),
            onSecondaryContainer = Color(0xFF05201B), surface = Color.White, surfaceContainerLowest = Color.White,
            surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFF1F4F3), onSurface = Color(0xFF191C1B),
            surfaceTint = Color.White, surfaceVariant = Color(0xFFE3E8E6), onSurfaceVariant = Color(0xFF3F4946),
            surfaceContainerLow = Color(0xFFF7F9F8), surfaceContainerHighest = Color(0xFFE8ECEA),
            outline = Color(0xFF6F7976), outlineVariant = Color(0xFFCBD3D0),
        )
    }
    // Nothing grey on a motorcycle: black on white, or white on black.
    val ground = if (dark) Color.Black else Color.White
    val ink = if (dark) Color.White else Color.Black
    val shown = if (!Rider.on) colors else colors.copy(
        surface = ground, surfaceContainerLowest = ground, surfaceContainerLow = ground, surfaceContainer = ground,
        onSurface = ink, onSurfaceVariant = ink, outline = ink, primary = if (dark) Color(0xFF64FFDA) else Color(0xFF00463C),
    )
    // Status bar icons follow our theme, which may differ from the system's.
    // Again after every configuration change, which can put the bars back to what they were before it.
    val configuration = LocalConfiguration.current
    DisposableEffect(dark, configuration) {
        val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        (context as? ComponentActivity)?.enableEdgeToEdge(bars, bars)
        // The theme chosen here may not be the system's, which the window's first colour follows.
        (context as? ComponentActivity)?.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(if (dark) 0xFF17191D.toInt() else 0xFFF1F3F4.toInt()),
        )
        onDispose {}
    }
    MaterialExpressiveTheme(colorScheme = shown, motionScheme = MotionScheme.expressive(), content = content)
}
